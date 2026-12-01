# Home Assistant setup

The clock gets everything from Home Assistant through the upstream [ha-helios](https://github.com/SychPL/ha-helios)
integration: pairing, its own HA user and token, the Assist pipeline, Music Assistant, and the Lovelace dashboard that
holds its configuration. Helios Agent adds one section to that dashboard, `agent:`, next to upstream's `helios:`.

## 1. Install ha-helios and pair

See [install.md](install.md#4-pair-with-home-assistant). Assign the clock to an area so Assist knows which room it is in.

## 2. Add the example package

[examples/home-assistant/packages/agent_clock.yaml](../examples/home-assistant/packages/agent_clock.yaml) defines what
the example buttons call:

| Entity | Does |
| --- | --- |
| `script.agent_clock_lights_off` | `light.turn_off` on `all` (change to an area or your own list) |
| `script.agent_clock_warm_white`, `script.agent_clock_colorful` | Turn `light.bedroom` warm white or purple (change me) |
| `script.agent_clock_play_music` | Shuffles the URI in `input_text.agent_clock_music` on a Music Assistant player |
| `sensor.agent_clock_next_alarm` | Next alarm (timestamp) from the helpers below; attributes `line`, `week`, `weekend`, `mode`, `weekdays_on`, `weekend_on`, `skip_next` |
| `input_datetime.agent_clock_alarm_weekday` / `_weekend` | Alarm times, set in the HA UI |
| `input_boolean.agent_clock_alarm_weekdays_on` / `_weekend_on` | Which days ring |
| `input_select.agent_clock_alarm_mode` | `Standard` or `Gentle`, for your alarm automation to read |
| `script.agent_clock_alarm_toggle_weekdays` / `_weekend`, `script.agent_clock_alarm_skip_next` | The alarm sheet's pills |
| `automation.agent_clock_alarm` | Fires at the alarm time; replace its action with what should wake you |

Copy it to `<config>/packages/`, enable packages in `configuration.yaml` if you haven't:

```yaml
homeassistant:
  packages: !include_dir_named packages
```

then restart Home Assistant and set the alarm helpers in Settings → Devices & services → Helpers. Every entity marked
`CHANGE ME` is a placeholder for one of yours.

## 3. Create the clock's dashboard

1. Settings → Dashboards → Add dashboard → New dashboard from scratch. Any URL, e.g. `clock-bedroom`.
2. Open it → Edit → three dots → Raw configuration editor. Paste
   [examples/home-assistant/dashboard.yaml](../examples/home-assistant/dashboard.yaml) and save.
3. Point the clock at it: the **Helios** panel in the sidebar (from ha-helios) lists your clocks and their dashboards.

Saving the dashboard reloads the clock. The `agent:` schema is in [configuration.md](configuration.md); the `helios:`
tile pages are upstream's ([ha-dashboard.md](ha-dashboard.md)).

## 4. Music Assistant

ha-helios hands Music Assistant's address to the clock at pairing; the clock then shows up in Music Assistant as a
Sendspin player and plays music itself. List that player (and your TVs or speakers) under `agent.media_players` to get
the now-playing pill, and under `local_players` if it is in the same room. Music Assistant's per-player
"Static playback delay" setting reaches the clock as an output delay, to line it up with grouped speakers.

## ha-helios compatibility note

ha-helios 0.21.1 calls `frontend.async_panel_exists`, which older Home Assistant cores (for example 2026.2.x) do not
have; the integration then fails after its platforms load and pairing answers `503 not_ready`. If you hit that, this
one-line change in `custom_components/helios/panel.py` (`async_register_panel`) makes it work there:

```python
# before
if frontend.async_panel_exists(hass, PANEL_URL_PATH):
# after: DATA_PANELS is what async_register_built_in_panel writes to
if PANEL_URL_PATH in hass.data.get(frontend.DATA_PANELS, {}):
```

This is a suggestion for upstream, not shipped here; ha-helios is SychPL's project (MIT) and should be installed from
its own repository.
