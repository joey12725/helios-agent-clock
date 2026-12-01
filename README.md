<img src="assets/icon.svg" width="64" height="64" alt="">

# Helios Agent

A bedside home for your voice agent on the **Lenovo Smart Clock 2**. It is a fork of
[Helios](https://github.com/SychPL/helios), the Home Assistant face for this clock, and adds a calm agent home screen,
an on-device wake word, voice calls to a self-hosted agent such as [Hermes](https://github.com/NousResearch/hermes-agent)
with an animated avatar you can replace, and Home Assistant buttons, media and alarm controls. Everything personal
lives in Home Assistant or in files you push to the clock.

<p>
  <img src="docs/images/home.png" width="400" alt="The home screen: clock, date and five Home Assistant buttons">
  <img src="docs/images/call.png" width="400" alt="A call: the placeholder avatar speaking, with mute and hang-up">
  <img src="docs/images/music.png" width="400" alt="Music playing: now-playing pill, alarm line, TV volume chip and a button that just succeeded">
  <img src="docs/images/night.png" width="400" alt="The night skin">
</p>

The images are 800 x 480 mockups built from the app's own theme tokens, fonts and the bundled placeholder avatar
([docs/mockups/screens.html](docs/mockups/screens.html)), with made-up data.

> **Status: early.** The upstream Helios features are mature. The agent features (home screen, calls, avatar, wake
> word hand-off) are new, covered by unit tests, and have had limited time on real clocks. Reports welcome.

## Hardware

| | |
| --- | --- |
| Clock | Lenovo Smart Clock 2 (Android 10, MediaTek MT8167, 800 x 480 touch screen, light sensor). It must be set up through the Google Home app first. |
| Home Assistant | Any recent install on your LAN, with the [ha-helios](https://github.com/SychPL/ha-helios) integration for pairing. |
| Build machine | JDK 17 and the Android SDK (platform 35, build-tools 36.0.0), plus `adb`. |
| Agent (optional) | A [Hermes Agent](https://github.com/NousResearch/hermes-agent) with its API server on, and an OpenAI-compatible speech server, on any machine the clock can reach over `wss://`. |

## Quickstart (about 10 minutes)

**1. Build** (JDK 17, Android SDK):

```sh
git clone https://github.com/joey12725/helios-agent-clock && cd helios-agent-clock
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleDebug
```

**2. Install over ADB.** Turn on ADB with [smartclock2tool](https://github.com/SychPL/smartclock2tool) (`ROOT + ADB`;
no cable route: [docs/install.md](docs/install.md)), then:

```sh
adb connect <clock-ip>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant io.github.joey12725.helios.agent android.permission.RECORD_AUDIO
adb shell am start -n io.github.joey12725.helios.agent/pl.mateusz.helios.MainActivity
```

**3. Pair with Home Assistant.** Install [ha-helios](https://github.com/SychPL/ha-helios), add the **Helios**
integration, and type its six-digit code on the clock.

**4. Give it a home screen.** Copy [examples/home-assistant/packages/agent_clock.yaml](examples/home-assistant/packages/agent_clock.yaml)
into your HA `packages/`, restart, create a dashboard, paste
[examples/home-assistant/dashboard.yaml](examples/home-assistant/dashboard.yaml) into its raw configuration editor, and
pick that dashboard for the clock in the sidebar's **Helios** panel. Say "Okay Nabu" and Assist answers on the clock.

**5. Optional: call your agent.** Run the [reference bridge](bridge/hermes_bridge.py) next to Hermes and import an
`agent-call.json`: [docs/hermes.md](docs/hermes.md).

## Features

| Area | What you get | Needs |
| --- | --- | --- |
| **Home screen** | A large clock and date, 1-6 glass buttons that run Home Assistant actions (tap and hold, with a ring that shows HA's answer), configured from a dashboard and reloaded on save | Home Assistant + ha-helios |
| **Calls** | Wake word or button starts a full-duplex call; pre-roll so a command spoken with the wake word isn't lost; mute, hang-up, timer; resumes a dropped link; "goodnight" opening from a hold action | A call bridge ([reference Hermes bridge](docs/hermes.md) included) |
| **Assist fallback** | Without a bridge, or when it is down, the same wake word and button go to your HA Assist pipeline, drawn on the same call screen | Home Assistant Assist |
| **Avatar** | An animated character on the call screen: lipsync, blinking, pose changes the agent can pick. Bring your own pack (`manifest.json` + frames); a CC0 placeholder ships | Nothing |
| **Wake word** | On-device microWakeWord; Okay Nabu bundled, or push any microWakeWord v2 model | Nothing |
| **Music** | The clock as a Music Assistant (Sendspin) player with output-delay sync, and a now-playing pill with pause and next for any HA media player | Music Assistant |
| **Volume keys** | While a chosen TV or speaker plays, the clock's volume keys control it | Home Assistant |
| **Alarm line** | The next alarm under the date and a sheet of up to four pills (weekdays, weekend, gentle, skip next in the example); times live in HA helpers | Home Assistant |
| **Night skin** | Near-black with a dim rose clock, from the light sensor, an HA entity or the screensaver; the first touch only wakes the screen | Nothing |
| **Helios pages** | All of upstream Helios's tile dashboard, screensaver, Assist and settings, one swipe away | Home Assistant + ha-helios |

Your assistant's name, buttons, entities, avatar, wake word and agent endpoint are all configuration:
[docs/configuration.md](docs/configuration.md).

## How it fits together

```
                 Lenovo Smart Clock 2 (Helios Agent)
  wake word ──▶ ┌───────────────────────────────────┐
  (on device)   │ home screen · call screen · avatar │
                └──┬──────────────┬───────────────┬──┘
     HA WebSocket  │              │ wss:// call   │ Sendspin
  (dashboard,      ▼              ▼               ▼
   states, Assist) Home Assistant  call bridge ──▶ Hermes Agent API
                   + ha-helios     (bridge/)   ──▶ STT / TTS server
                                                  Music Assistant
```

The call bridge is optional: without it the clock uses Home Assistant Assist. The bridge protocol is small and
documented, so any voice agent can sit behind it: [docs/call-protocol.md](docs/call-protocol.md).

## Documentation

- [Install](docs/install.md): build, ADB, pairing, the hidden menu, troubleshooting.
- [Home Assistant setup](docs/home-assistant.md): the example package and dashboard, Music Assistant, a compatibility note for ha-helios.
- [Configuration](docs/configuration.md): the `agent:` section, files on the clock, build properties.
- [Connect a Hermes agent](docs/hermes.md): through Assist, or with the reference call bridge.
- [Pose packs](docs/pose-packs.md): bring your own avatar.
- [Wake word](docs/wake-word.md): use your own model; how [wakeword-lab](https://github.com/joey12725/wakeword-lab) fits.
- [Call protocol](docs/call-protocol.md) and [architecture](docs/architecture.md).
- Upstream Helios: [README](docs/upstream/README.md), [install](docs/INSTALL.md), [dashboard schema](docs/ha-dashboard.md) and the specs in `docs/`.

## Development

```sh
./gradlew testDebugUnitTest assembleDebug                               # app: ~400 JVM tests, debug APK
uv run --with pytest --with websockets --with httpx pytest bridge -q   # reference bridge
uv run tools/check_examples.py                                          # example HA files vs the app's test copy
uv run tools/make_placeholder_poses.py                                  # regenerate the placeholder avatar
tools/render_screenshots.sh                                             # regenerate docs/images (headless Chromium)
```

CI runs the first three on every push: [.github/workflows/ci.yml](.github/workflows/ci.yml). New code lives in
`app/src/main/java/io/github/joey12725/helios/agent/`; upstream files changed for it are listed in
[MODIFICATIONS.md](MODIFICATIONS.md).

## License and credits

Apache License 2.0 ([LICENSE](LICENSE)), the same as upstream; see [NOTICE](NOTICE).

- [Helios](https://github.com/SychPL/helios) by Mateusz Sych is the base of this project, with contributions adapted
  from Mark Graham's fork. Its full history is kept in this repository.
- [ha-helios](https://github.com/SychPL/ha-helios) (MIT) and [smartclock2tool](https://github.com/SychPL/smartclock2tool)
  by Mateusz Sych do the Home Assistant pairing and the clock's ADB.
- The wake-word engine and the Okay Nabu model come from the [Home Assistant Android app](https://github.com/home-assistant/android)
  and [microWakeWord](https://github.com/kahrendt/microWakeWord) (Apache-2.0).
- Fonts: Geist and Geist Mono (SIL OFL 1.1). Icons: Material Design Icons (Apache-2.0).
- The placeholder avatar is CC0.

Not affiliated with Lenovo, Google, Nous Research or the Home Assistant project.
