# Wake word

The wake word runs entirely on the clock. Audio never leaves the device until the word is heard. The detector is the
Home Assistant companion app's [microWakeWord](https://github.com/kahrendt/microWakeWord) engine
(`libmicrowakeword.so`, bundled by upstream Helios), fed 16 kHz audio from the clock's microphones.

On a detection the clock keeps the last 2 seconds of audio plus what follows, and then:

- with a call bridge set up ([hermes.md](hermes.md)): starts a call and sends that audio first, so "Okay Nabu, what's
  on tomorrow?" arrives as one sentence; the bridge may re-check the wake word in it and reject a false wake;
- without one: hands over to Home Assistant Assist, with the call screen and avatar showing Assist's progress.

## The bundled model

`assets/wakeword/default.json` points at Home Assistant's **Okay Nabu** model (Apache-2.0, see
`assets/wakeword/MODELS-LICENSE` and `provenance.json`), with cutoff 0.85.

## Use your own model

The engine runs **microWakeWord v2** models: a `.tflite` file plus an ESPHome-style JSON manifest. Any model from
[esphome/micro-wake-word-models](https://github.com/esphome/micro-wake-word-models) works ("Hey Jarvis", "Alexa",
"Hey Mycroft", ...), as does one you train with microWakeWord's own training notebook.

```json
{
  "type": "micro",
  "wake_word": "Hey Jarvis",
  "model": "hey_jarvis.tflite",
  "micro": {"probability_cutoff": 0.97, "sliding_window_size": 5, "feature_step_size": 10},
  "helios_agent": {"probability_cutoff": 0.9}
}
```

The numbers above are illustrative: copy the model's own published manifest. Save it as `wakeword.json` next to the
`.tflite` and push both:

```sh
adb push wakeword.json hey_jarvis.tflite /sdcard/Android/data/io.github.joey12725.helios.agent/files/wakeword/
adb shell am force-stop io.github.joey12725.helios.agent
adb shell am start -n io.github.joey12725.helios.agent/pl.mateusz.helios.MainActivity
```

| Key | Meaning |
| --- | --- |
| `wake_word` | What you say; shown in **Call and avatar setup** |
| `model` | File name in the same folder (`[A-Za-z0-9_.-]+.tflite`); its name without `.tflite` is sent to the bridge as `call_start.wake_word` |
| `micro.probability_cutoff` | 0..1; higher means fewer false wakes and more misses |
| `micro.sliding_window_size`, `micro.feature_step_size` | From the model's manifest; keep them as published |
| `helios_agent` | Optional overrides for this clock only (same keys) |

Lower the cutoff only when your bridge re-verifies the wake word with the audio it receives; otherwise keep the
model's published value. A manifest that fails to load, or names a missing file, falls back to Okay Nabu.

## Training a custom phrase

[wakeword-lab](https://github.com/joey12725/wakeword-lab) trains a custom phrase from synthetic Piper voices, weights
hard negatives (phrases that sound close to yours) and reports false accepts per hour. It exports an
**openWakeWord** ONNX model, which this engine does **not** load. Two ways to use it:

1. Use its phrase list, confusables and synthetic clips as the dataset for a microWakeWord training run, and push the
   resulting `.tflite` as above.
2. Run the openWakeWord model on your call bridge as the second-stage check: let the clock wake on a permissive
   microWakeWord model (or a lower cutoff) and have the bridge reject the call (`{"type":"hangup","reason":"wake_rejected"}`)
   when your openWakeWord model doesn't score the pre-roll. A rejected wake returns the clock to its home screen
   silently. See [call-protocol.md](call-protocol.md).

## Notes

- The detector only runs on ARM (`armeabi-v7a`); emulators on x86 show "Wake word unavailable".
- It stops while a call or Assist owns the microphone and restarts shortly after.
- It needs the microphone permission: `adb shell pm grant io.github.joey12725.helios.agent android.permission.RECORD_AUDIO`.
