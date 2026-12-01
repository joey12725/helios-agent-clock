# /// script
# requires-python = ">=3.10"
# dependencies = ["websockets>=13", "httpx>=0.27", "pytest>=8"]
# ///
"""End-to-end test of the reference bridge with stub STT/Hermes/TTS: uv run --with pytest pytest bridge -q"""
import asyncio
import json
import math
import struct

import pytest
from websockets.asyncio.client import connect
from websockets.asyncio.server import serve

import hermes_bridge as hb


class StubBackends:
    def __init__(self):
        self.heard = []
        self.asked = []

    async def transcribe(self, pcm):
        self.heard.append(len(pcm))
        return "what time is it"

    async def reply(self, messages, device):
        self.asked.append((device, [m["role"] for m in messages]))
        return "[pose:wave] It is half past nine."

    async def speak(self, text):
        return b"\x01\x00" * (hb.SPK_RATE // 10)  # 100 ms


def tone(ms, amp):
    n = hb.MIC_RATE * ms // 1000
    return b"".join(struct.pack("<h", int(amp * math.sin(i / 5))) for i in range(n))


async def run_call(settings, backends, headers):
    events, audio = [], 0
    async with serve(lambda ws: hb.handle(ws, settings, backends), "127.0.0.1", 0) as server:
        port = server.sockets[0].getsockname()[1]
        async with connect(f"ws://127.0.0.1:{port}", additional_headers=headers) as ws:
            await ws.send(json.dumps({"type": "hello", "device": "test-clock", "caps": ["pose", "opening"]}))
            await ws.send(json.dumps({"type": "call_start", "trigger": "button", "preroll_ms": 0}))
            speech, quiet = tone(600, 4000), tone(1000, 0)
            for chunk in (speech, quiet):
                for i in range(0, len(chunk), 640):
                    await ws.send(chunk[i:i + 640])
            deadline = asyncio.get_running_loop().time() + 10
            while asyncio.get_running_loop().time() < deadline:
                msg = await asyncio.wait_for(ws.recv(), 10)
                if isinstance(msg, bytes):
                    audio += len(msg)
                    if audio == hb.SPK_RATE // 10 * 2:
                        await ws.send(json.dumps({"type": "drained"}))
                    continue
                m = json.loads(msg)
                events.append(m["type"] + ":" + str(m.get("value", m.get("id", ""))))
                if events[-1] == "state:listening" and audio:
                    break
            await ws.send(json.dumps({"type": "hangup", "reason": "button"}))
    return events, audio


def test_turn_end_to_end():
    s = hb.Settings(tokens={"secret": "test-clock"}, poses=["wave"])
    b = StubBackends()
    events, audio = asyncio.run(run_call(s, b, {"Authorization": "Bearer secret", "X-Agent-Device": "test-clock"}))
    assert events[:2] == ["hello:", "accepted:"]
    assert "ready:" in events and "state:thinking" in events and "pose:wave" in events and "state:speaking" in events
    assert events[-1] == "state:listening"
    assert audio == hb.SPK_RATE // 10 * 2
    assert b.asked and b.asked[0][0] == "test-clock" and b.asked[0][1] == ["system", "user"]
    assert not any(e.startswith("transcript") for e in events)  # the clock did not ask for transcripts


def test_wrong_token_is_refused():
    s = hb.Settings(tokens={"secret": "test-clock"})
    with pytest.raises(Exception):
        asyncio.run(run_call(s, StubBackends(), {"Authorization": "Bearer nope", "X-Agent-Device": "test-clock"}))


def test_pose_tags_are_stripped_and_filtered():
    assert hb.split_poses("[pose:Wave] Hi there [pose:dance]", ["wave"]) == ("Hi there", ["wave"])
    assert hb.split_poses("Plain answer.", []) == ("Plain answer.", [])
