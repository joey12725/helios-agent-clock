# /// script
# requires-python = ">=3.10"
# dependencies = ["websockets>=13", "httpx>=0.27"]
# ///
"""Reference call bridge: the clock's Agent Call protocol on one side, a Hermes agent on the other.

    clock --wss--> this bridge --> STT  (any OpenAI-compatible /v1/audio/transcriptions)
                               --> Hermes Agent API server (/v1/chat/completions)
                               --> TTS  (any OpenAI-compatible /v1/audio/speech, PCM 24 kHz)

It is deliberately small and turn-based: energy-based end of speech, one reply per turn, no barge-in (the microphone
is ignored while the reply plays). It is a starting point for your own bridge, not a product. The wire protocol is in
docs/call-protocol.md.

Run it (see docs/hermes.md for the full setup):

    BRIDGE_TOKEN=change-me HERMES_KEY=... STT_URL=http://127.0.0.1:8000/v1 TTS_URL=http://127.0.0.1:8000/v1 \\
        uv run bridge/hermes_bridge.py --host 0.0.0.0 --port 8765 --certfile cert.pem --keyfile key.pem

The clock only dials wss://, so either pass --certfile/--keyfile or put a TLS reverse proxy in front.
"""
from __future__ import annotations

import argparse
import array
import asyncio
import io
import json
import logging
import math
import os
import re
import ssl
import uuid
import wave
from dataclasses import dataclass, field

import httpx
from websockets.asyncio.server import ServerConnection, serve
from websockets.exceptions import ConnectionClosed

log = logging.getLogger("hermes_bridge")

MIC_RATE = 16000
SPK_RATE = 24000
FRAME_MS = 20
SPK_FRAME_BYTES = SPK_RATE * 2 * FRAME_MS // 1000  # 960

POSE_TAG = re.compile(r"\[pose:([a-z0-9_-]{1,40})\]", re.IGNORECASE)


@dataclass
class Settings:
    tokens: dict[str, str]  # token -> device name ("*" = any device)
    hermes_url: str = "http://127.0.0.1:8642/v1"
    hermes_key: str = ""
    hermes_model: str = "hermes-agent"
    stt_url: str = "http://127.0.0.1:8000/v1"
    stt_key: str = ""
    stt_model: str = "Systran/faster-whisper-small"
    tts_url: str = "http://127.0.0.1:8000/v1"
    tts_key: str = ""
    tts_model: str = "tts-1"
    tts_voice: str = "alloy"
    poses: list[str] = field(default_factory=list)
    system_prompt: str = (
        "You are a voice assistant speaking through a small smart clock. Answer in one to three short spoken "
        "sentences, with no markdown, lists or emoji."
    )
    goodnight_prompt: str = "I'm heading to bed. Say goodnight and ask if there is anything I want set for tomorrow."
    # end-of-turn detection on 16 kHz PCM16
    speech_rms: float = 600.0
    silence_ms: int = 800
    min_speech_ms: int = 300
    max_turn_ms: int = 15000
    idle_hangup_s: float = 45.0

    @staticmethod
    def from_env() -> "Settings":
        tokens: dict[str, str] = {}
        for part in filter(None, (os.environ.get("BRIDGE_TOKENS") or "").split(",")):
            device, _, token = part.partition("=")
            if token:
                tokens[token.strip()] = device.strip()
        if os.environ.get("BRIDGE_TOKEN"):
            tokens[os.environ["BRIDGE_TOKEN"]] = "*"
        s = Settings(tokens=tokens)
        for name in ("hermes_url", "hermes_key", "hermes_model", "stt_url", "stt_key", "stt_model",
                     "tts_url", "tts_key", "tts_model", "tts_voice", "system_prompt", "goodnight_prompt"):
            v = os.environ.get(name.upper())
            if v:
                setattr(s, name, v)
        if os.environ.get("POSES"):
            s.poses = [p.strip() for p in os.environ["POSES"].split(",") if p.strip()]
        if os.environ.get("SPEECH_RMS"):
            s.speech_rms = float(os.environ["SPEECH_RMS"])
        return s


def rms(pcm: bytes) -> float:
    samples = array.array("h")
    samples.frombytes(pcm[: len(pcm) - len(pcm) % 2])
    if not samples:
        return 0.0
    return math.sqrt(sum(x * x for x in samples) / len(samples))


def wav_bytes(pcm: bytes, rate: int = MIC_RATE) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(pcm)
    return buf.getvalue()


class TurnDetector:
    """Collects uplink frames; returns one utterance once speech is followed by silence_ms of quiet."""

    def __init__(self, s: Settings):
        self.s = s
        self.reset()

    def reset(self) -> None:
        self.buf = bytearray()
        self.speech_ms = 0
        self.quiet_ms = 0
        self.total_ms = 0
        self.started = False

    def feed(self, pcm: bytes) -> bytes | None:
        ms = len(pcm) * 1000 // (MIC_RATE * 2)
        loud = rms(pcm) >= self.s.speech_rms
        if not self.started:
            self.buf += pcm
            del self.buf[: max(0, len(self.buf) - MIC_RATE * 2 // 2)]  # keep 500 ms of lead-in
            if loud:
                self.speech_ms += ms
                if self.speech_ms >= 60:
                    self.started = True
            else:
                self.speech_ms = 0
            return None
        self.buf += pcm
        self.total_ms += ms
        if loud:
            self.speech_ms += ms
            self.quiet_ms = 0
        else:
            self.quiet_ms += ms
        if (self.quiet_ms >= self.s.silence_ms and self.speech_ms >= self.s.min_speech_ms) or self.total_ms >= self.s.max_turn_ms:
            out = bytes(self.buf)
            self.reset()
            return out
        if self.quiet_ms >= self.s.silence_ms:  # a click, not speech
            self.reset()
        return None


class Backends:
    """STT, Hermes and TTS calls. Tests replace these methods."""

    def __init__(self, s: Settings):
        self.s = s
        self.http = httpx.AsyncClient(timeout=60)

    @staticmethod
    def _auth(key: str) -> dict[str, str]:
        return {"Authorization": f"Bearer {key}"} if key else {}

    async def transcribe(self, pcm16k: bytes) -> str:
        r = await self.http.post(
            f"{self.s.stt_url.rstrip('/')}/audio/transcriptions",
            headers=self._auth(self.s.stt_key),
            files={"file": ("turn.wav", wav_bytes(pcm16k), "audio/wav")},
            data={"model": self.s.stt_model, "response_format": "json"},
        )
        r.raise_for_status()
        return (r.json().get("text") or "").strip()

    async def reply(self, messages: list[dict], device: str) -> str:
        r = await self.http.post(
            f"{self.s.hermes_url.rstrip('/')}/chat/completions",
            headers={**self._auth(self.s.hermes_key), "X-Hermes-Session-Key": f"clock-{device}"},
            json={"model": self.s.hermes_model, "messages": messages, "stream": False},
            timeout=180,
        )
        r.raise_for_status()
        return (r.json()["choices"][0]["message"].get("content") or "").strip()

    async def speak(self, text: str) -> bytes:
        r = await self.http.post(
            f"{self.s.tts_url.rstrip('/')}/audio/speech",
            headers=self._auth(self.s.tts_key),
            json={"model": self.s.tts_model, "voice": self.s.tts_voice, "input": text, "response_format": "pcm"},
        )
        r.raise_for_status()
        return r.content  # OpenAI "pcm" = 24 kHz mono signed 16-bit little-endian, what the clock plays


def split_poses(text: str, allowed: list[str]) -> tuple[str, list[str]]:
    poses = [p.lower() for p in POSE_TAG.findall(text)]
    clean = re.sub(r"\s{2,}", " ", POSE_TAG.sub("", text)).strip()
    if allowed:
        poses = [p for p in poses if p in allowed]
    return clean, poses


class Call:
    def __init__(self, ws: ServerConnection, s: Settings, backends: Backends, device: str, caps: set[str] | None = None):
        self.ws, self.s, self.b, self.device = ws, s, backends, device
        self.caps = caps or set()
        self.id = uuid.uuid4().hex[:12]
        self.turns = TurnDetector(s)
        self.speaking = False
        self.messages: list[dict] = [{"role": "system", "content": self._system()}]
        self.last_activity = asyncio.get_running_loop().time()
        self.worker: asyncio.Task | None = None
        self.drained = asyncio.Event()  # the clock sends {"type":"drained"} once it has played everything

    def _system(self) -> str:
        prompt = self.s.system_prompt
        if self.s.poses:
            prompt += (" You may start a sentence with one tag [pose:<id>] to change your on-screen pose; ids: "
                       + ", ".join(self.s.poses) + ".")
        return prompt

    async def send(self, **msg) -> None:
        await self.ws.send(json.dumps(msg))

    async def state(self, value: str) -> None:
        await self.send(type="state", value=value)

    async def start(self, msg: dict) -> None:
        await self.send(type="accepted")
        await self.send(type="ready")
        await self.send(type="call", id=self.id, resumed=bool(msg.get("resume")))
        await self.state("listening")
        if msg.get("opening") == "goodnight":
            self.worker = asyncio.create_task(self.turn_text(self.s.goodnight_prompt))

    def audio(self, pcm: bytes) -> None:
        if self.speaking or (self.worker and not self.worker.done()):
            return  # half-duplex: no barge-in in this reference bridge
        utterance = self.turns.feed(pcm)
        if utterance:
            self.last_activity = asyncio.get_running_loop().time()
            self.worker = asyncio.create_task(self.turn_audio(utterance))

    async def turn_audio(self, pcm: bytes) -> None:
        await self.state("thinking")
        try:
            text = await self.b.transcribe(pcm)
        except Exception as e:  # noqa: BLE001
            log.warning("stt failed: %s", e)
            await self.state("listening")
            return
        if not text:
            await self.state("listening")
            return
        await self.turn_text(text)

    async def turn_text(self, text: str) -> None:
        await self.state("thinking")
        if "transcript" in self.caps:
            await self.send(type="transcript", role="user", text=text, final=True)
        self.messages.append({"role": "user", "content": text})
        try:
            answer = await self.b.reply(self.messages, self.device)
        except Exception as e:  # noqa: BLE001
            log.warning("hermes failed: %s", e)
            answer = "Sorry, I can't reach my brain right now."
        self.messages.append({"role": "assistant", "content": answer})
        spoken, poses = split_poses(answer, self.s.poses)
        for p in poses[:1] if "pose" in self.caps else []:
            await self.send(type="pose", id=p, block=spoken[:200])
        if "transcript" in self.caps:
            await self.send(type="transcript", role="agent", text=spoken, final=True)
        try:
            pcm = await self.b.speak(spoken) if spoken else b""
        except Exception as e:  # noqa: BLE001
            log.warning("tts failed: %s", e)
            pcm = b""
        self.speaking = True
        self.drained.clear()
        try:
            await self.state("speaking")
            for i in range(0, len(pcm) - len(pcm) % 2, SPK_FRAME_BYTES):
                await self.ws.send(pcm[i : i + SPK_FRAME_BYTES])
                if i // SPK_FRAME_BYTES % 25 == 24:
                    await asyncio.sleep(0.4)  # stay well ahead of playback without flooding the clock's 15 s buffer
            if pcm:  # listen again once the clock has played it all (or a little after it should have)
                try:
                    await asyncio.wait_for(self.drained.wait(), len(pcm) / (SPK_RATE * 2) + 5)
                except asyncio.TimeoutError:
                    pass
        finally:
            self.speaking = False
            self.turns.reset()
            self.last_activity = asyncio.get_running_loop().time()
        await self.state("listening")


async def handle(ws: ServerConnection, s: Settings, backends: Backends) -> None:
    auth = ws.request.headers.get("Authorization", "")
    token = auth[7:] if auth.startswith("Bearer ") else ""
    device_header = ws.request.headers.get("X-Agent-Device", "")
    allowed = s.tokens.get(token)
    if not token or allowed is None or (allowed != "*" and allowed != device_header):
        log.warning("refused %s: bad token", ws.remote_address)
        await ws.close(4401, "unauthorized")
        return
    call: Call | None = None
    caps: set[str] = set()
    try:
        async for raw in ws:
            if isinstance(raw, bytes):
                if call:
                    call.audio(raw)
                continue
            try:
                msg = json.loads(raw)
            except ValueError:
                continue
            kind = msg.get("type")
            if kind == "hello":
                caps = {str(c) for c in msg.get("caps") or []}
                await ws.send(json.dumps({"type": "hello", "caps": ["pose", "opening", "transcript"]}))
            elif kind == "call_start":
                call = Call(ws, s, backends, device_header or "clock", caps)
                log.info("call %s from %s trigger=%s", call.id, call.device, msg.get("trigger"))
                await call.start(msg)
                asyncio.create_task(idle_watch(call))
            elif kind == "drained":
                if call:
                    call.drained.set()
            elif kind == "ping":
                await ws.send(json.dumps({"type": "pong"}))
            elif kind == "hangup":
                log.info("clock hung up: %s", msg.get("reason"))
                break
    except ConnectionClosed:
        pass
    finally:
        if call and call.worker:
            call.worker.cancel()


async def idle_watch(call: Call) -> None:
    loop = asyncio.get_running_loop()
    while True:
        await asyncio.sleep(1)
        if call.ws.state.name != "OPEN":
            return
        busy = call.speaking or (call.worker and not call.worker.done())
        if not busy and loop.time() - call.last_activity > call.s.idle_hangup_s:
            await call.send(type="hangup", reason="idle")
            return


async def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--certfile")
    ap.add_argument("--keyfile")
    args = ap.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    s = Settings.from_env()
    if not s.tokens:
        raise SystemExit("Set BRIDGE_TOKEN (any device) or BRIDGE_TOKENS=device=token,... first.")
    tls = None
    if args.certfile:
        tls = ssl.create_default_context(ssl.Purpose.CLIENT_AUTH)
        tls.load_cert_chain(args.certfile, args.keyfile)
    backends = Backends(s)
    async with serve(lambda ws: handle(ws, s, backends), args.host, args.port, ssl=tls, max_size=2**20):
        log.info("listening on %s://%s:%d", "wss" if tls else "ws", args.host, args.port)
        await asyncio.Future()


if __name__ == "__main__":
    asyncio.run(main())
