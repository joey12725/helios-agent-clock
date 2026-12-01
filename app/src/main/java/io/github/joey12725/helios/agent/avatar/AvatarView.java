package io.github.joey12725.helios.agent.avatar;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Animated assistant avatar: draws the current pose of a {@link PosePack} with
 * <ul>
 *   <li>a ~180 ms crossfade and a small squash-and-bounce whenever the pose changes,</li>
 *   <li>a slow sine "breathing" (1-2% scale and lift, anchored at the bottom edge),</li>
 *   <li>lipsync: the t/tb frame while {@link #setTalkLevel} stays above a threshold (with hysteresis),</li>
 *   <li>its own jittered blink (b/tb frame for 120 ms every 2.5-6 s),</li>
 *   <li>night mode: dimmed, desaturated and warmed (animated in).</li>
 * </ul>
 * Pose changes go through {@link PoseQueue} (min dwell 1.2 s, max 2 waiting). Frames are decoded off the UI thread,
 * downsampled to the screen height, and only the shown pose and the incoming one stay cached. It redraws at
 * ~30 fps (20 fps when only breathing) with Choreographer and stops whenever the view is hidden or detached.
 *
 * <p>All public methods may be called from any thread.
 */
public class AvatarView extends View {
    private static final String TAG = "AgentAvatar";

    static final long FADE_MS = 180L;
    static final long BOUNCE_MS = 650L;
    static final long NIGHT_FADE_MS = 900L;
    static final float HEADROOM = 0.93f;
    private static final long FRAME_MS_BUSY = 33L;
    private static final long FRAME_MS_CALM = 50L;
    static final int CACHE_POSES = 5;

    /** Decoded frames of one pose, indexed like {@link PosePack#FRAME_KEYS}; only "a" is guaranteed. */
    private static final class Frames {
        final String id;
        final Bitmap[] bitmaps;
        final float framingScale;

        Frames(String id, Bitmap[] bitmaps, float framingScale) {
            this.id = id;
            this.bitmaps = bitmaps;
            this.framingScale = framingScale;
        }

        Bitmap pick(boolean talking, boolean blinking) {
            for (int i : PosePack.fallbackChain(PosePack.frameFor(talking, blinking))) {
                if (bitmaps[i] != null) return bitmaps[i];
            }
            return bitmaps[0];
        }
    }

    private final PosePack pack;
    private final PoseQueue queue = new PoseQueue();
    private final TalkGate talk = new TalkGate();
    private final BlinkClock blink;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final int decodeTargetPx;
    private final LinkedHashMap<String, Frames> cache = new LinkedHashMap<>(8, 0.75f, true);
    private final Set<String> loading = new HashSet<>();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final RectF dst = new RectF();
    private final RectF oldDst = new RectF();
    private final long phaseSeed;

    private HandlerThread decodeThread;
    private Handler decoder;
    private String wanted;
    private Frames shown;
    private Frames fadingFrom;
    private float fadingFromStartAlpha = 1f;
    private long fadeStart;
    private long bounceStart = Long.MIN_VALUE / 4;
    private String voiceState = "idle";

    private boolean nightTarget;
    private float nightFrom;
    private float night;
    private long nightStart;
    private ColorMatrixColorFilter nightFilter;
    private float nightFilterAmount = -1f;

    private boolean running;
    private boolean visibleAggregated = true;
    private boolean released;
    private long lastFrameMs;

    private final Choreographer.FrameCallback tick = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!running) return;
            long ms = frameTimeNanos / 1000000L;
            long interval = isBusy(SystemClock.uptimeMillis()) ? FRAME_MS_BUSY : FRAME_MS_CALM;
            if (ms - lastFrameMs >= interval - 4) {
                lastFrameMs = ms;
                invalidate();
            }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    public AvatarView(Context context, PosePack pack) {
        super(context);
        if (pack == null) throw new IllegalArgumentException("pack");
        this.pack = pack;
        long seed = System.nanoTime() ^ System.identityHashCode(this);
        this.blink = new BlinkClock(seed);
        this.phaseSeed = seed;
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int shortSide = Math.min(dm.widthPixels, dm.heightPixels);
        decodeTargetPx = Math.max(240, Math.min(1080, shortSide > 0 ? shortSide : 480));
        setContentDescription("Assistant avatar");
        setWillNotDraw(false);
        String first = queue.onState("idle", pack.poseForState("idle"), SystemClock.uptimeMillis());
        display(first);
    }

    // ---------------------------------------------------------------- public API (any thread)

    /** Shows a pose by id (crossfade); unknown ids show the pack default. Subject to the 1.2 s dwell queue. */
    public void setPose(final String id) {
        onUi(new Runnable() {
            @Override
            public void run() {
                display(queue.onPose(pack.resolve(id), SystemClock.uptimeMillis()));
            }
        });
    }

    /** idle|listening|thinking|speaking|sleeping|error|call_connecting|ended -> that state's manifest default. */
    public void setState(final String state) {
        onUi(new Runnable() {
            @Override
            public void run() {
                String s = state == null ? "idle" : state;
                boolean wasSleeping = "sleeping".equals(voiceState);
                voiceState = s;
                if (!"speaking".equals(s)) talk.reset();
                if (wasSleeping != "sleeping".equals(s)) blink.reset();
                display(queue.onState(s, pack.poseForState(s), SystemClock.uptimeMillis()));
            }
        });
    }

    /** The assistant's output loudness 0..1 (~every 20 ms while it talks). Cheap, allocation-free. */
    public void setTalkLevel(float level) {
        talk.update(level, SystemClock.uptimeMillis());
    }

    /** Optional: the level above which the mouth opens (default {@value TalkGate#DEFAULT_OPEN}). */
    public void setTalkThreshold(float threshold) {
        talk.setThreshold(threshold);
    }

    public void setNight(final boolean on) {
        onUi(new Runnable() {
            @Override
            public void run() {
                if (on == nightTarget) return;
                nightFrom = night;
                nightTarget = on;
                nightStart = SystemClock.uptimeMillis();
                invalidate();
            }
        });
    }

    public PosePack getPack() {
        return pack;
    }

    /** The pose the queue currently shows (or is loading), for debugging. */
    public String getPoseId() {
        return queue.current();
    }

    /** Prefetches the core call-turn poses off the UI thread so turns don't stall decoding WebPs. */
    public void prefetchCallPoses() {
        prefetchStates("listening", "thinking", "speaking", "ended", "call_connecting");
    }

    /** Queues background decodes for the manifest default poses of the given voice states. */
    public void prefetchStates(final String... states) {
        if (states == null || states.length == 0) return;
        final Set<String> ids = new LinkedHashSet<>();
        for (String s : states) {
            String id = pack.poseForState(s);
            if (id != null) ids.add(id);
        }
        onUi(new Runnable() {
            @Override
            public void run() {
                if (released) return;
                for (String id : ids) {
                    if (!cache.containsKey(id)) requestDecode(id);
                }
            }
        });
    }

    /** Stops the decoder thread and drops cached bitmaps. The view draws nothing afterwards. */
    public void release() {
        onUi(new Runnable() {
            @Override
            public void run() {
                released = true;
                updateRunning();
                if (decodeThread != null) {
                    decodeThread.quitSafely();
                    decodeThread = null;
                    decoder = null;
                }
                cache.clear();
                shown = null;
                fadingFrom = null;
                invalidate();
            }
        });
    }

    // ---------------------------------------------------------------- pose switching (UI thread)

    private void display(String id) {
        if (id == null || released) return;
        wanted = id;
        Frames f = cache.get(id);
        if (f != null) {
            startTransition(f);
        } else {
            requestDecode(id);
        }
    }

    private void startTransition(Frames f) {
        if (shown == f) return;
        long now = SystemClock.uptimeMillis();
        if (fadingFrom != null && now - fadeStart < FADE_MS) {
            float prevFade = Math.max(0f, Math.min(1f, (now - fadeStart) / (float) FADE_MS));
            if (f == fadingFrom) {
                // Reversing mid-fade: resume seamlessly from the matching progress instead of popping.
                Frames prevShown = shown;
                shown = f;
                fadingFrom = prevShown;
                fadingFromStartAlpha = ease(Math.min(1f, prevFade / 0.7f));
                fadeStart = now - Math.round((1f - prevFade) * FADE_MS);
            } else if (prevFade < 0.5f) {
                // Outgoing pose still dominates; keep fading from its current alpha instead of popping the half-visible pose to 100%.
                fadingFromStartAlpha = fadingFromStartAlpha * (1f - ease(Math.max(0f, (prevFade - 0.3f) / 0.7f)));
                shown = f;
                fadeStart = now;
            } else {
                fadingFromStartAlpha = ease(Math.min(1f, prevFade / 0.7f));
                fadingFrom = shown;
                shown = f;
                fadeStart = now;
            }
        } else {
            fadingFrom = shown; // null on the very first pose: it just fades in
            fadingFromStartAlpha = 1f;
            shown = f;
            fadeStart = now;
        }
        bounceStart = fadingFrom != null ? now : Long.MIN_VALUE / 4;
        trimCache();
        updateRunning();
        invalidate();
    }

    private void trimCache() {
        Iterator<Map.Entry<String, Frames>> it = cache.entrySet().iterator(); // eldest first
        while (cache.size() > CACHE_POSES && it.hasNext()) {
            Frames f = it.next().getValue();
            if (f == shown || f == fadingFrom || f.id.equals(wanted)) continue;
            it.remove(); // no recycle(): a RenderThread display list may still reference it; GC frees it
        }
    }

    private void requestDecode(final String id) {
        if (!loading.add(id)) return;
        if (decoder == null) {
            decodeThread = new HandlerThread("agent-avatar-decode", Process.THREAD_PRIORITY_BACKGROUND);
            decodeThread.start();
            decoder = new Handler(decodeThread.getLooper());
        }
        final int target = decodeTargetPx;
        decoder.post(new Runnable() {
            @Override
            public void run() {
                final Frames f = decodePose(id, target);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        loading.remove(id);
                        if (released) return;
                        if (f == null) {
                            String fallback = pack.defaultPoseId();
                            if (id.equals(wanted) && !id.equals(fallback)) display(fallback);
                            return;
                        }
                        cache.put(id, f);
                        if (id.equals(wanted)) startTransition(f);
                        else trimCache();
                    }
                });
            }
        });
    }

    /** Background thread. Returns null when even the "a" frame fails. */
    private Frames decodePose(String id, int targetPx) {
        PosePack.Pose pose = pack.pose(id);
        if (pose == null) return null;
        Bitmap[] bitmaps = new Bitmap[PosePack.FRAME_KEYS.length];
        for (int i = 0; i < bitmaps.length; i++) {
            String path = pose.declaredFrame(PosePack.FRAME_KEYS[i]);
            if (path == null) continue;
            bitmaps[i] = decode(path, targetPx);
            if (i == 0 && bitmaps[0] == null) return null;
        }
        return new Frames(id, bitmaps, pose.scale);
    }

    private Bitmap decode(String path, int targetPx) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            InputStream in = pack.open(path);
            try {
                BitmapFactory.decodeStream(in, null, bounds);
            } finally {
                in.close();
            }
            int sample = PosePack.sampleSize(bounds.outHeight, targetPx);
            for (int attempt = 0; attempt < 3; attempt++, sample *= 2) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = sample;
                o.inPreferredConfig = Bitmap.Config.ARGB_8888; // alpha needed; RGB_565 has none
                o.inScaled = false;
                in = pack.open(path);
                try {
                    Bitmap b = BitmapFactory.decodeStream(in, null, o);
                    if (b != null) {
                        b.prepareToDraw();
                        return b;
                    }
                    return null;
                } catch (OutOfMemoryError oom) {
                    Log.w(TAG, "OOM decoding " + path + " at 1/" + sample + ", retrying smaller");
                } finally {
                    in.close();
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "cannot decode " + path + ": " + e);
        }
        return null;
    }

    // ---------------------------------------------------------------- animation loop

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateRunning();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        updateRunning();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visibleAggregated = isVisible;
        updateRunning();
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateRunning();
    }

    private void updateRunning() {
        boolean want = !released && visibleAggregated && isShown() && isAttachedToWindow()
                && getWindowVisibility() == VISIBLE && shown != null;
        if (want == running) return;
        running = want;
        Choreographer c = Choreographer.getInstance();
        c.removeFrameCallback(tick);
        if (want) {
            lastFrameMs = 0;
            c.postFrameCallback(tick);
        }
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateRunning();
    }

    private boolean isBusy(long now) {
        return fadingFrom != null || now - bounceStart < BOUNCE_MS || talk.isOpen(now) || talk.level(now) > 0f
                || night != (nightTarget ? 1f : 0f) || queue.nextDueAt() <= now + FRAME_MS_BUSY
                || now >= blink.nextBlinkAt() - FRAME_MS_CALM;
    }

    // ---------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas canvas) {
        if (released) return;
        long now = SystemClock.uptimeMillis();
        String next = queue.poll(now);
        if (next != null) display(next);
        updateNight(now);
        Frames cur = shown;
        if (cur == null) return;

        float fade = Math.min(1f, (now - fadeStart) / (float) FADE_MS);
        if (fade >= 1f && fadingFrom != null) {
            fadingFrom = null;
            trimCache();
        }

        boolean sleeping = "sleeping".equals(voiceState);
        boolean talking = talk.isOpen(now);
        boolean blinking = !sleeping && blink.isBlinking(now);
        Bitmap bmp = cur.pick(talking, blinking);
        if (bmp == null || bmp.isRecycled()) return;

        // Fit inside the padded box, centred horizontally, feet (bottom edge) anchored.
        int left = getPaddingLeft(), top = getPaddingTop();
        float boxW = getWidth() - left - getPaddingRight();
        float boxH = getHeight() - top - getPaddingBottom();
        if (boxW <= 0 || boxH <= 0) return;
        float cx = left + boxW / 2f, bottom = top + boxH;
        // Headroom (0.93f) + per-pose framing scale so breathing, bounce and clock poses stay consistent and never clip.
        computeDst(dst, bmp, cur.framingScale, cx, bottom, boxW, boxH);
        float h = dst.height();

        // Breathing: slow sine, slower and deeper while asleep; a little talk bob on top.
        double period = sleeping ? 5200.0 : 3800.0;
        double phase = ((now + (phaseSeed & 0xfff)) % (long) period) / period * 2.0 * Math.PI;
        float breath = (float) (0.5 - 0.5 * Math.cos(phase)); // 0..1
        float amp = sleeping ? 1.4f : 1f;
        float sx = 1f + 0.006f * amp * breath;
        float sy = 1f + 0.013f * amp * breath;
        float lift = -0.007f * amp * h * breath;
        float bob = talk.level(now);
        sy += 0.006f * bob;

        // Bounce on pose change: damped spring with a little squash and stretch.
        long bt = now - bounceStart;
        if (bt >= 0 && bt < BOUNCE_MS) {
            float t = bt / 1000f;
            float spring = (float) (Math.exp(-t * 7.5) * Math.sin(t * 2.0 * Math.PI * 3.0));
            lift -= 0.03f * h * spring;
            sy += 0.025f * spring;
            sx -= 0.015f * spring;
        }
        // Clamp upward lift so the top of the character never clips past the top edge.
        float minLift = top - (bottom - h * sy);
        if (lift < minLift) lift = minLift;

        paint.setColorFilter(night > 0.001f ? nightFilter(night) : null);
        int save = canvas.save();
        canvas.translate(0f, lift);
        canvas.scale(sx, sy, cx, bottom);
        Frames old = fadingFrom;
        if (old != null && old != cur) {
            // Overlapping eased fades (new comes in early, old leaves late) avoid the see-through dip at 50/50.
            float inA = ease(Math.min(1f, fade / 0.7f));
            float outA = fadingFromStartAlpha * (1f - ease(Math.max(0f, (fade - 0.3f) / 0.7f)));
            Bitmap ob = old.pick(false, blinking);
            if (ob != null && !ob.isRecycled()) {
                computeDst(oldDst, ob, old.framingScale, cx, bottom, boxW, boxH);
                paint.setAlpha(Math.round(255 * outA));
                canvas.drawBitmap(ob, null, oldDst, paint);
            }
            paint.setAlpha(Math.round(255 * inA));
        } else {
            paint.setAlpha(Math.round(255 * ease(fade)));
        }
        canvas.drawBitmap(bmp, null, dst, paint);
        canvas.restoreToCount(save);
    }

    private static void computeDst(RectF out, Bitmap bmp, float poseScale, float cx, float bottom, float boxW, float boxH) {
        float baseScale = Math.min(boxW / bmp.getWidth(), boxH * HEADROOM / bmp.getHeight());
        float scale = baseScale * poseScale;
        float w = bmp.getWidth() * scale, h = bmp.getHeight() * scale;
        out.set(cx - w / 2f, bottom - h, cx + w / 2f, bottom);
    }

    private void updateNight(long now) {
        float target = nightTarget ? 1f : 0f;
        if (night == target) return;
        float t = Math.min(1f, (now - nightStart) / (float) NIGHT_FADE_MS);
        night = nightFrom + (target - nightFrom) * ease(t);
        if (t >= 1f) night = target;
    }

    private ColorMatrixColorFilter nightFilter(float amount) {
        float q = Math.round(amount * 50f) / 50f; // 2% steps: no new filter object on every frame
        if (nightFilter == null || q != nightFilterAmount) {
            nightFilter = new ColorMatrixColorFilter(NightTone.matrix(q));
            nightFilterAmount = q;
        }
        return nightFilter;
    }

    private static float ease(float t) {
        return t * t * (3f - 2f * t); // smoothstep
    }

    private void onUi(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else ui.post(r);
    }
}
