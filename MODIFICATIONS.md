# Modifications to Helios

Helios Agent is built on [Helios](https://github.com/SychPL/helios) by Mateusz Sych (Apache License 2.0). The git
history keeps every upstream commit; the Helios Agent changes are the commits after upstream `7033db6`.

As section 4(b) of the license asks, every upstream file changed here starts with a `Modified by Helios Agent` line.
This is the list:

| File | Change |
| --- | --- |
| `app/build.gradle` | `applicationId io.github.joey12725.helios.agent`, version 0.21.50 (4750), `SELF_UPDATE=false`, optional stable debug keystore |
| `app/src/main/AndroidManifest.xml` | Label "Helios Agent", `ApkProvider` authority from the applicationId, `MODIFY_AUDIO_SETTINGS` for calls |
| `AdaptiveDecimator.java` | Public, so the wake-word detector and call audio reuse it |
| `ApkProvider.java` | Authority follows the applicationId |
| `AssistClient.java` | Reports reply loudness (Visualizer) for the avatar's lipsync |
| `DashboardView.java` | A right swipe on the first tile page returns to the agent home screen |
| `HaDashboardClient.java` | Reads the `agent` section next to `helios`, subscribes its entities, runs its service calls |
| `HeliosService.java` | Caches the accepted `agent` section; self-update returns without network; Sendspin output delay persisted |
| `MainActivity.java` | Hosts `AgentShell`: home screen, call screen, avatar, wake word, night skin, volume keys |
| `MusicLibraryDialog.java`, `NavigationMenu.java`, `ToolsMenu.java` | Volume keys routed through the home screen; menu entries for calls, setup and the tile pages; self-update entries hidden |
| `SendspinClient.java` (+ its test) | Music Assistant `set_output_delay` / static delay, reported back in `client/state` |
| `README.md`, `README.pl.md` | Moved unchanged (apart from link paths and a one-line note) to `docs/upstream/` |

Everything else under `app/src/main/java/pl/mateusz/helios/` is upstream as published, except the new
`AgentShell.java`.
