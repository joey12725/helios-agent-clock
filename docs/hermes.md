# Connect a Hermes agent

[Hermes Agent](https://github.com/NousResearch/hermes-agent) is a self-hosted assistant with memory, tools and a
Home Assistant plugin. There are two ways to talk to it from the clock. Start with the first; add the second when you
want real calls.

| | Through HA Assist | Through the call bridge |
| --- | --- | --- |
| What you get | Wake word or call button → Assist pipeline → your agent; avatar shows listening, thinking, speaking | A voice call: several turns without the wake word, poses picked by the agent, goodnight opening, resume after a dropped link |
| Runs where | Home Assistant | `bridge/hermes_bridge.py` on any machine the clock can reach |
| Needs | A conversation agent in HA backed by Hermes, plus STT and TTS in your Assist pipeline | Hermes API server, an OpenAI-compatible STT and TTS server, a TLS certificate |

## Option 1: Hermes as your Assist conversation agent

The clock always falls back to Home Assistant Assist, and uses the pipeline that ha-helios hands it at pairing (your
**preferred** pipeline). So anything that makes Hermes answer in Assist also answers on the clock.

1. Turn on Hermes's [API server](https://hermes-agent.nousresearch.com/docs/user-guide/features/api-server): in
   `~/.hermes/.env` set `API_SERVER_ENABLED=true` and `API_SERVER_KEY=<a long random string>`, then run
   `hermes gateway`. It serves an OpenAI-compatible API on port 8642 (`http://<host>:8642/v1`, model `hermes-agent`).
   It listens on 127.0.0.1 by default; see the Hermes docs to expose it to Home Assistant's host.
2. In Home Assistant, add a conversation integration that can talk to an OpenAI-compatible endpoint with a custom base
   URL (for example a community "OpenAI-compatible conversation" integration from HACS), pointing at that URL and key.
3. Settings → Voice assistants: create a pipeline with that conversation agent, an STT and a TTS engine, and make it
   the preferred pipeline. Re-pair the clock (menu → *Paruj z HA*) if it was paired before the change.

Now the wake word (or the call button, while no bridge is set up) opens Assist on the clock, with the avatar.

## Option 2: the reference call bridge

`bridge/hermes_bridge.py` speaks the clock's [call protocol](call-protocol.md) and turns each spoken turn into:
speech-to-text → Hermes `/v1/chat/completions` → text-to-speech. It is a small, readable starting point: turn-based,
energy-based end of speech, no barge-in. Requirements:

- [uv](https://docs.astral.sh/uv/) (or Python 3.10+ with `websockets` and `httpx`)
- Hermes with the API server on (step 1 above)
- An OpenAI-compatible speech server for `/v1/audio/transcriptions` and `/v1/audio/speech` with `response_format: pcm`
  (24 kHz). A local [Speaches](https://github.com/speaches-ai/speaches) server does both; the OpenAI API works too.
- A certificate the clock trusts for the bridge's host name (the clock only dials `wss://`). A reverse proxy such as
  Caddy in front of a plain `ws://127.0.0.1:8765` bridge works as well as `--certfile/--keyfile`.

### Run the bridge

```sh
export BRIDGE_TOKEN=$(openssl rand -hex 32)          # the clock's secret; keep it
export HERMES_URL=http://127.0.0.1:8642/v1 HERMES_KEY=<API_SERVER_KEY>
export STT_URL=http://127.0.0.1:8000/v1 TTS_URL=http://127.0.0.1:8000/v1
export TTS_MODEL=<your tts model> TTS_VOICE=<a voice>
export POSES=neutral,listening,thinking,wave,cheer      # optional: pose ids the agent may pick
uv run bridge/hermes_bridge.py --host 0.0.0.0 --port 8765 --certfile fullchain.pem --keyfile privkey.pem
```

| Variable | Default | Meaning |
| --- | --- | --- |
| `BRIDGE_TOKEN` | | Token accepted from any device |
| `BRIDGE_TOKENS` | | `device=token,device2=token2`: a token per clock, checked against `X-Agent-Device` |
| `HERMES_URL`, `HERMES_KEY`, `HERMES_MODEL` | `http://127.0.0.1:8642/v1`, empty, `hermes-agent` | Hermes API server |
| `STT_URL`, `STT_KEY`, `STT_MODEL` | `http://127.0.0.1:8000/v1`, empty, `Systran/faster-whisper-small` | Speech to text |
| `TTS_URL`, `TTS_KEY`, `TTS_MODEL`, `TTS_VOICE` | `http://127.0.0.1:8000/v1`, empty, `tts-1`, `alloy` | Text to speech |
| `POSES` | empty | Pose ids offered to the agent as `[pose:<id>]` tags; the bridge strips them and sends `pose` |
| `SYSTEM_PROMPT`, `GOODNIGHT_PROMPT` | short defaults | Style for spoken replies; what the agent is told for a goodnight call |
| `SPEECH_RMS` | 600 | Loudness that counts as speech; raise it in a noisy room |

Each turn is sent to Hermes with the header `X-Hermes-Session-Key: clock-<device>`, and the bridge keeps the call's
messages so the agent sees the whole conversation. The bridge hangs up after 45 s of silence.

Test it without a clock: `uv run --with pytest --with websockets --with httpx pytest bridge -q`.

### Provision the clock

Write `agent-call.json` on your computer (keep it out of git; mode 600):

```json
{
  "url": "wss://bridge.example.com:8765/",
  "token": "<BRIDGE_TOKEN>",
  "device": "bedroom-clock"
}
```

Push it and import it. The import deletes the file on the clock whether it succeeds or not; the token is never shown
on screen or put on a command line.

```sh
adb push agent-call.json /sdcard/Android/data/io.github.joey12725.helios.agent/files/agent-call.json
# debug builds: import from adb (the activity needs android.permission.DUMP, which only the adb shell has)
adb shell am start -n io.github.joey12725.helios.agent/io.github.joey12725.helios.agent.AgentProvisionActivity
# or on the clock: long-press the clock -> Call and avatar setup -> Import agent-call.json
rm agent-call.json
```

Optional keys: `firmware`, `connect_timeout_ms` (3000), `ready_timeout_ms` (1500), `resume_window_ms` (120000),
`echo_guard_db` (0 = off; attenuates the microphone while the reply plays), `echo_guard_tail_ms` (250), `mic_source`
(`voice_recognition` or `voice_communication`), `playback_usage` (`voice_communication` or `media`),
`communication_mode` (true). Unknown keys are rejected, so a typo shows up as an error instead of being ignored.

**Call and avatar setup** then shows the bridge URL, the device and "Token: present". Tap **Test call**.

### What happens on a call

1. The wake word fires (or you tap the call button). The clock opens the socket and streams the pre-roll.
2. The bridge answers `accepted`, `ready`, and the call screen opens: "Listening".
3. You speak; after 0.8 s of quiet the bridge transcribes, asks Hermes, and speaks the reply. The avatar's mouth
   follows the audio, and a `[pose:wave]` tag in the reply switches the pose.
4. Keep talking for more turns; tap the red button to hang up, or stay quiet and the bridge ends the call.
5. If the bridge is down or does not answer within 1.5 s, the same request goes to HA Assist instead.
