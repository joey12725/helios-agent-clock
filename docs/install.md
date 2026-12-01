# Install on a Lenovo Smart Clock 2

The clock ships with no app store, no launcher and no ADB, so the first job is getting any APK onto it. Upstream
Helios documents both ways in detail in [INSTALL.md](INSTALL.md); this page follows the ADB route and covers what is
different for Helios Agent.

## 1. Build the APK

JDK 17 and the Android SDK (platform 35, build-tools 36.0.0):

```sh
git clone https://github.com/joey12725/helios-agent-clock
cd helios-agent-clock
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew testDebugUnitTest assembleDebug
# -> app/build/outputs/apk/debug/app-debug.apk
```

Every build that should update an installed copy in place must be signed with the same key. By default the build uses
`~/.config/helios-agent/debug.keystore` when it exists (or `-PagentKeystore=/path`, or `$AGENT_KEYSTORE`), otherwise
the stock Android debug key. Keep keystores out of the repository. To make a dedicated one:

```sh
mkdir -p ~/.config/helios-agent
keytool -genkeypair -keystore ~/.config/helios-agent/debug.keystore -alias androiddebugkey \
  -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 36500 -dname "CN=Android Debug"
```

## 2. Get ADB on the clock

Run [smartclock2tool](https://github.com/SychPL/smartclock2tool) and press `ROOT + ADB`. It is runtime only: a power
cycle returns the clock to stock. While ADB over Wi-Fi is on, anyone on your LAN can connect to the clock as `shell`,
so switch it off when you are done. No cable or root? Use the TalkBack route in [INSTALL.md](INSTALL.md#a-talkback-no-cable-no-root)
with this project's APK instead of upstream's.

## 3. Install and start

```sh
adb connect <clock-ip>:5555
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant io.github.joey12725.helios.agent android.permission.RECORD_AUDIO
adb shell am start -n io.github.joey12725.helios.agent/pl.mateusz.helios.MainActivity
```

The package is `io.github.joey12725.helios.agent`, so it installs next to upstream Helios (`pl.mateusz.helios`)
rather than replacing it. Run one of the two at a time: both want the microphone and the Music Assistant player.
Helios Agent registers as a home app; make it the default launcher if you want it to come back after a reboot.

## 4. Pair with Home Assistant

Pairing is upstream's: install the [ha-helios](https://github.com/SychPL/ha-helios) integration (HACS custom
repository, or copy `custom_components/helios`), restart Home Assistant, add the **Helios** integration to get a
six-digit code, and type it on the clock. The integration creates a dedicated non-admin user for the clock and hands
it the preferred Assist pipeline and, when installed, Music Assistant. Details and screenshots of the flow:
[INSTALL.md](INSTALL.md#pair-with-home-assistant). Helios Agent reports version 0.21.50, which ha-helios 0.21.x accepts.

Then give the clock its home screen: [home-assistant.md](home-assistant.md).

## 5. Optional pieces

All of these go into the app's own folder on the clock, `/sdcard/Android/data/io.github.joey12725.helios.agent/files/`.
Restart the app after pushing files (or use the hidden menu where it says so).

| What | Push | Doc |
| --- | --- | --- |
| Your avatar | `poses/manifest.json` + frames | [pose-packs.md](pose-packs.md) |
| Your wake word | `wakeword/wakeword.json` + `.tflite` | [wake-word.md](wake-word.md) |
| Voice calls to your agent | `agent-call.json`, then import it | [hermes.md](hermes.md) |

## Hidden menu

Long-press the clock or the date on the home screen. From there: **Start a call**, **Call and avatar setup** (shows
the bridge, token present or missing, the wake word, the avatar pack and the night state, and imports
`agent-call.json`), and **Helios tile pages** (the upstream dashboard; a left swipe on the home screen also gets you
there).

## Troubleshooting

- **The wake word never fires.** Check the microphone permission and the setup dialog's "Wake word" line. The
  detector needs the `armeabi-v7a` engine in the APK, so it only runs on the clock (or another ARM device).
- **`INSTALL_FAILED_UPDATE_INCOMPATIBLE`.** The installed copy was signed with a different key. Build with the same
  keystore, or uninstall first (that clears pairing and settings).
- **Buttons show an error ring.** The script or entity in your `agent:` section does not exist, or the clock's HA user
  cannot call it. The status line under the clock shows configuration errors.
- **smartclock2tool features.** The tools bridge checks the caller's package. It was written for `pl.mateusz.helios`
  and has not been tested with this package name.
