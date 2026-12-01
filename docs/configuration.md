# Configuration

Helios Agent has three places for settings. Nothing personal is compiled into the APK.

| Where | What | Changed by |
| --- | --- | --- |
| The `agent:` section of the clock's Lovelace dashboard | Assistant name, buttons, media players, volume keys, night skin, alarm line | Editing the dashboard in Home Assistant; the clock reloads on save |
| Files in `/sdcard/Android/data/io.github.joey12725.helios.agent/files/` | Avatar pack, wake-word model, call bridge | `adb push`, then restart the app (or import, for the bridge) |
| The `helios:` section of the same dashboard | Upstream tile pages | See upstream [ha-dashboard.md](ha-dashboard.md) |

## The `agent:` section

A full, working example is [examples/home-assistant/dashboard.yaml](../examples/home-assistant/dashboard.yaml).
Validation is all or nothing: an unknown key or a bad value rejects the whole section, the clock keeps the last good
one, and the error shows in its status line. Until HA has sent a section, the clock uses a built-in copy of the
example (without the alarm).

```yaml
agent:
  version: 1                       # required, must be 1
  name: Assistant                  # optional, 1-24 characters: "Calling Assistant…", "Assistant is speaking"
  buttons:                         # 1-6, in screen order
    - id: lights-off               # 1-32 of a-z 0-9 _ -, unique
      icon: mdi:lightbulb-group-off   # any icon in MDI 7.4.47
      accent: lavender             # optional: lavender | aqua | warm | holo | pink | cyan | magenta
      tap: {service: script.turn_on, entity_id: script.agent_clock_lights_off}
      hold:                        # optional; a list runs in order, each step waits for HA's answer
        - {service: script.turn_on, entity_id: script.agent_clock_lights_off}
        - {call: goodnight}
  media_players: [media_player.bedroom_tv, media_player.living_room_tv]   # pill: first playing, else first paused (15 min)
  local_players: [media_player.bedroom_tv]   # optional: no room label on the pill for these
  volume_routes:                   # optional: while when_playing plays, the volume keys run up/down instead
    - when_playing: media_player.bedroom_tv
      up:   {service: media_player.volume_up, entity_id: media_player.bedroom_tv}
      down: {service: media_player.volume_down, entity_id: media_player.bedroom_tv}
  night: {lux_below: 3, lux_above: 8, entity: binary_sensor.night_mode}  # optional; entity "on" forces the night skin
  alarm:                           # optional line under the date; tapping it opens a sheet
    entity: sensor.agent_clock_next_alarm
    actions:                       # 1-4 pills; no calls
      - id: gentle
        label: Gentle
        icon: mdi:feather
        tap: {service: input_select.select_next, entity_id: input_select.agent_clock_alarm_mode, data: {cycle: true}}
        active: {attribute: mode, value: Gentle}   # highlighted while the entity's attribute equals value
```

**Actions.** `{service: domain.service, entity_id?: id or [ids], data?: {...}}`, `{call: normal}` (start a call),
`{call: goodnight}` (start a call that asks the bridge for its goodnight opening), or a list of these (at most 16
steps). Volume routes and alarm pills cannot start calls. The button ring shows HA's answer: a green ring for success,
a red ring and a shake for an error.

**Alarm line.** The clock shows the entity's `line` attribute, else its state, and hides the line while the entity is
missing, `unknown` or `unavailable`. The sheet shows `line`, then the `week` and `weekend` attributes, then the pills.
The clock never computes alarm times itself; whatever HA reports is what it shows. The example package builds such a
sensor from helpers you set in the HA UI (weekday time, weekend time, on/off, gentle mode, skip next).

**Night skin.** Night is on when the clock's light sensor reads at or below `lux_below` (off again at `lux_above`),
when `night.entity` is `on`, or when the upstream screensaver puts the panel to sleep. At night the home screen turns
near-black with a dim rose clock, and the first touch only wakes the screen.

## Files on the clock

| Path under `files/` | Format | Without it |
| --- | --- | --- |
| `poses/manifest.json` and frames | [pose-packs.md](pose-packs.md) | The bundled placeholder avatar |
| `wakeword/wakeword.json` and its `.tflite` | [wake-word.md](wake-word.md) | The bundled "Okay Nabu" model |
| `agent-call.json` (imported, then deleted) | [hermes.md](hermes.md#provision-the-clock) | No calls; the wake word and the call button go to HA Assist |

## Build properties

| Property | Default | Notes |
| --- | --- | --- |
| `applicationId` | `io.github.joey12725.helios.agent` | Change it in `app/build.gradle` if you publish your own fork |
| `SELF_UPDATE` | `false` | The upstream updater would fetch SychPL/helios releases and replace this fork; leave it off |
| `-PagentKeystore` / `$AGENT_KEYSTORE` | `~/.config/helios-agent/debug.keystore` if present | Stable signing key so updates install in place |

## Events log

The app appends events to `/data/data/io.github.joey12725.helios.agent/files/assist-events.jsonl` (readable with
`adb shell run-as io.github.joey12725.helios.agent cat files/assist-events.jsonl` on a debug build). Useful prefixes:
`wake_*`, `agent_call_*`, `agent_config_*`, `agent_service_*`.
