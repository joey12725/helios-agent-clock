# Architecture

Helios Agent keeps upstream Helios intact as far as possible: upstream classes stay in `pl.mateusz.helios` with small,
marked changes ([MODIFICATIONS.md](../MODIFICATIONS.md)), and the new code lives in
`app/src/main/java/io/github/joey12725/helios/agent/`. Java 8, no AndroidX, no Kotlin, like upstream.

```
MainActivity (upstream, lightly patched)
  └─ AgentShell (pl.mateusz.helios; owns the screen tree and the glue)
       Root ─┬─ AgentHomeView   clock, date, alarm line, media pill, 1-6 buttons, volume chip
             ├─ DashboardView   upstream tile pages (left swipe from home; back on a right swipe or after 2 min)
             └─ AgentCallScreen over everything during a call or an Assist session; owns the AvatarView
       WakeWordDetector ── onWake(pre-roll) ─▶ AgentCallClient.start("wake", pre-roll)
       AgentCallClient ─── state / pose / output level ─▶ AgentCallScreen + AvatarView
                     └──── fallback ─▶ upstream Assist (MainActivity.startVoice), also drawn on the call screen
       AgentNight ──────── light sensor hysteresis OR night entity OR upstream screensaver asleep
HaDashboardClient (one HA WebSocket): lovelace/config → result.helios (DashboardSpec) + result.agent (AgentHomeConfig)
```

| Package | Classes | Job |
| --- | --- | --- |
| `agent.home` | `AgentHomeConfig`, `AgentAction`, `ActionRunner`, `AgentHomeView`, `AgentCallScreen`, `AgentAlarmSheet`, `AgentTheme`, buttons and views | The `agent:` document, the home and call screens, the palette (day, night and the blend) |
| `agent.call` | `AgentCallEngine`, `AgentCallClient`, `AgentCallConfig`, `AndroidCallAudio` | The [call protocol](call-protocol.md) state machine (pure Java, JVM-tested) and its Android audio |
| `agent.avatar` | `PosePack`, `AvatarView`, `PoseQueue`, `TalkGate`, `BlinkClock`, `NightTone` | [Pose packs](pose-packs.md), lipsync, blinking, crossfades |
| `agent.wake` | `WakeWordDetector`, `PrerollRing` | microWakeWord with a 2 s pre-roll and microphone hand-over to the call |
| `agent` | `AgentGlue`, `AgentNight`, `VolumeRouter`, `AgentCallProvisioning`, `AgentProvisionActivity`, `TalkFlap` | State mapping, night decision, volume keys, `agent-call.json` import |

Notable behaviour:

- **Configuration.** A broken `agent:` section keeps the last good one; the accepted one is cached in preferences so
  the buttons survive a restart without HA.
- **Microphone.** Only one owner at a time: the wake detector, a call, or Assist. A call takes the detector's audio
  over (`MicArbiter`), and the detector restarts about 300 ms after the call ends.
- **Calls hold the panel awake**; leaving the app hangs up.
- **Volume keys.** In the main screen and in upstream's dialogs, keys go through `VolumeRouter`: to the first
  `volume_routes` player that is playing, else to the clock. During a call they stay local.
- **Assist fallback.** Assist's listening/processing/responding drive the same call screen and avatar. Lipsync uses an
  `android.media.audiofx.Visualizer` on Assist's player; where that is unavailable, `TalkFlap` animates the mouth.
- **Self-update** is compiled out (`BuildConfig.SELF_UPDATE=false`): nothing is fetched from upstream's releases.

## Tests

`./gradlew testDebugUnitTest` runs about 400 JVM tests: upstream's, plus the call engine against a fake socket and
clock, the `agent:` parser and the example dashboard, pose packs (including the bundled one), the pose queue,
lipsync and blink timing, the hold gesture, the night decision, volume routing, the theme's contrast rules and the
wake-word manifest. The bridge has its own tests: `uv run --with pytest --with websockets --with httpx pytest bridge -q`.
