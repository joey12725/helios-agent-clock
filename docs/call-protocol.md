# Agent Call protocol

How the clock talks to a call bridge. The client is `AgentCallEngine` (pure Java, unit-tested in
`AgentCallEngineTest`); a working server is [bridge/hermes_bridge.py](../bridge/hermes_bridge.py). Implement this
to put any voice agent behind the clock.

## Connection

One WebSocket per call, opened when the call starts and closed when it ends.

- URL: the `url` from `agent-call.json`. The clock only dials `wss://`.
- Headers: `Authorization: Bearer <token>`, `X-Agent-Device: <device>`, `X-Agent-Firmware: helios-agent/<version>`.
- Text frames are JSON objects with a `type`. Binary frames are raw audio.
- Unknown message types must be ignored by both sides.

| Direction | Audio |
| --- | --- |
| Clock → bridge | PCM signed 16-bit little-endian, mono, **16 kHz**, 20 ms frames (640 bytes) |
| Bridge → clock | PCM signed 16-bit little-endian, mono, **24 kHz**, any even frame length (20 ms = 960 bytes is a good size) |

## Sequence

```
clock                                   bridge
  ── hello {device, fw, caps, mic_rate, spk_rate} ──▶
  ── call_start {trigger, preroll_ms, wake_word?, opening?, resume?} ──▶
  ── binary: pre-roll, then live microphone ──▶
                                         ◀── hello {caps}            (optional)
                                         ◀── accepted                (wake checked; optional)
                                         ◀── ready                   (required within 1.5 s of call_start/accepted)
                                         ◀── call {id, resumed}
                                         ◀── state {value: listening | thinking | speaking}
                                         ◀── pose {id, block?}        (if the clock sent cap "pose")
                                         ◀── binary: reply audio
  ── drained ──▶                         (the clock has played everything it was sent)
  ── ping ──▶ (every 20 s)               ◀── pong (optional)
  ── hangup {reason} ──▶  or             ◀── hangup {reason}
```

## Clock → bridge

| Message | Fields |
| --- | --- |
| `hello` | `device`, `fw`, `caps` (`agent`, `resume`, `session`, `pose`, `opening`), `mic_rate` 16000, `spk_rate` 24000 |
| `call_start` | `trigger`: `wake` or `button`; `preroll_ms`: how much buffered audio follows first; `wake_word`: model id (wake only); `opening`: `goodnight` when the call came from a "goodnight" action; `resume`: call id (or `true`) when reconnecting |
| `drained` | Playback caught up with everything received |
| `ping` | Keep-alive, every 20 s |
| `hangup` | `reason`: `button`, `mute`, `alarm`, `timer` or `error` |

A wake call sends up to 2 s of audio from before the detection (`preroll_ms`), so the bridge can verify the wake word
and hear a command spoken in the same breath. Audio recorded before the socket opened is queued (at most 10 s).

## Bridge → clock

| Message | Effect on the clock |
| --- | --- |
| `hello` `{caps}` | Remembered. If the clock asked for an `opening` and caps lacks `opening`, it shows a notice |
| `accepted` | The bridge commits to the call (wake check passed); the `ready` timer restarts and the clock takes audio focus |
| `ready` | Call screen shows "Listening". Without it within 1.5 s the clock hangs up and falls back to HA Assist |
| `call` `{id, resumed}` | Call id, used for `resume` after a dropped link |
| `state` `{value}` | `listening`, `thinking`, `speaking`: caption, avatar state, aura |
| `session` `{state: rotating or rotated}` | Shown as thinking / listening |
| `agent` `{state, tool?}` | Logged (e.g. a tool call in progress) |
| `pose` `{id, block?}` | Avatar switches to pose `id` from the pack (unknown ids show the default pose) |
| `transcript` `{role, text, final}` | Accepted; the clock does not display captions yet and does not ask for them |
| `clear` | Drops queued reply audio (barge-in) |
| `hangup` `{reason}` | See below |

Hang-up reasons from the bridge:

- `wake_rejected` before `ready`: a false wake. The clock returns to its home screen silently.
- Any other reason before `ready`: the clock falls back to HA Assist for this request.
- `error`, `busy`, `unavailable` after `ready`: the link is treated as broken; the clock reconnects with `resume`
  for up to 2 minutes (backoff 0.25, 1, 2, 4, 8 s).
- `error` after `ready` but before any reply audio: falls back to HA Assist.
- Anything else after `ready`: the clock plays out what it has, shows "Call ended" and closes.

## Timeouts and limits

| | |
| --- | --- |
| Socket open | 3 s (`connect_timeout_ms`), then HA Assist fallback |
| `ready` | 1.5 s after `call_start` or `accepted` (`ready_timeout_ms`) |
| Resume window | 120 s (`resume_window_ms`) |
| Reply buffer | 15 s of audio; beyond it the oldest audio is dropped |
| Playback start | after 4 frames or 80 ms, whichever comes first |

The timeouts are tunable in `agent-call.json` ([hermes.md](hermes.md#provision-the-clock)).
