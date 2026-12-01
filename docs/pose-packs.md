# Pose packs: bring your own avatar

The call screen shows an animated character while a call or an Assist session runs. The character is a **pose pack**:
a `manifest.json` plus a few image frames per pose. The APK ships a small placeholder (a plain orb robot, CC0) in
`app/src/main/assets/poses/`; to use your own art, push a pack to the clock. No rebuild needed.

![The placeholder pack](images/call.png)

## Install a pack

```sh
adb push my-pack/. /sdcard/Android/data/io.github.joey12725.helios.agent/files/poses/
adb shell am force-stop io.github.joey12725.helios.agent
adb shell am start -n io.github.joey12725.helios.agent/pl.mateusz.helios.MainActivity
```

The folder must hold `manifest.json` directly. If it fails to parse, the app falls back to the bundled pack and logs
`agent_avatar_error`. The hidden menu's **Call and avatar setup** shows how many poses were loaded. To go back to the
placeholder, delete the folder.

## Layout

```
poses/
  manifest.json
  neutral/a.webp   neutral/t.webp   neutral/b.webp   neutral/tb.webp
  listening/a.webp ...
```

## manifest.json

```json
{
  "version": 1,
  "frame": {"w": 320, "h": 480},
  "defaults": {
    "idle": "neutral", "listening": "listening", "thinking": "thinking", "speaking": "neutral",
    "sleeping": "sleeping", "error": "error", "call_connecting": "calling", "ended": "wave"
  },
  "poses": {
    "neutral": {
      "category": "core",
      "desc": "standing still, friendly smile",
      "use_when": "idle and default speaking",
      "scale": 1.0,
      "frames": {"a": "neutral/a.webp", "t": "neutral/t.webp", "b": "neutral/b.webp", "tb": "neutral/tb.webp"}
    }
  }
}
```

| Key | Required | Meaning |
| --- | --- | --- |
| `version` | yes | `1` |
| `frame.w`, `frame.h` | no | Nominal frame size; informational |
| `defaults.<state>` | no | Pose for each state; unmapped states use `defaults.idle`, else any pose |
| `poses.<id>.frames.a` | yes | Mouth closed, eyes open. A pose without `a` is dropped |
| `poses.<id>.frames.t` | no | Mouth open (talking) |
| `poses.<id>.frames.b` | no | Eyes closed (blink) |
| `poses.<id>.frames.tb` | no | Talking and blinking |
| `poses.<id>.scale` | no | 0 < scale <= 2, bottom-anchored; evens out poses drawn at different framings |
| `category`, `desc`, `use_when` | no | Free text. The reference bridge can list pose ids to the agent so it picks one per reply |

States: `idle`, `listening`, `thinking`, `speaking`, `sleeping`, `error`, `call_connecting`, `ended`.

Missing frames fall back: `tb` → `t` → `b` → `a`, `t` → `a`, `b` → `a`. Frame paths are relative to the pack folder
and may not contain `..`, a leading `/`, `\` or `:`.

## Images

- Any format Android decodes; WebP with alpha keeps packs small. PNG works.
- Portrait frames, character standing at the bottom, transparent background. The avatar area is 480 x 480 on the
  800 x 480 screen; frames are decoded at the screen's short side (480 px) with `inSampleSize`, so 320 x 480 or
  640 x 960 sources are both fine.
- Keep each pose's four frames identical except for the mouth and eyes; the app swaps them for lipsync and blinking.
- Memory: the app caches 5 decoded poses and prefetches the call states, so a pack of a hundred poses is fine.

## How the avatar moves

- Talking: the mouth opens above an output level of 0.08 and closes below 0.045 after a 60 ms hold.
- Blinking: 120 ms every 2.5-6 s, never while sleeping.
- Pose changes: a 180 ms crossfade with a small squash and bounce; idle breathing is a 1.3% scale.
- Poses sent by the bridge stay at least 1.2 s; at most two wait in line.
- At night the avatar is tinted down (saturation 0.35, brightness 0.5, warm).

## Make the placeholder again

```sh
uv run tools/make_placeholder_poses.py              # rewrites app/src/main/assets/poses
uv run tools/make_placeholder_poses.py --out my-pack  # a starting point for your own pack
```

`PosePackTest.shippedManifestIsValid` checks that every default and every referenced frame of the bundled pack exists.
Only ship art you have the rights to.
