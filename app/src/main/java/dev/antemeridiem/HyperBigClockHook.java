package dev.antemeridiem;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hook-side integration for {@link HyperBigClock}: runs only inside hooked processes (System UI / Themes)
 * where LSPosed provides {@code libxposed-api}. Kept separate from {@link HyperBigClock} so the module's
 * own app process ({@link MainActivity}, {@link FontStore}, {@link FontsProvider}) never loads Xposed classes.
 */
final class HyperBigClockHook {
    private static volatile Handler main;
    private static final AtomicBoolean AOD_TICK_SCHEDULED = new AtomicBoolean();
    private static final Runnable AOD_TICK_RUNNABLE = HyperBigClockHook::runAodTick;
    private static final Choreographer.FrameCallback AOD_FRAME_CALLBACK = frameTimeNanos -> runAodTick();

    private HyperBigClockHook() { }

    private static Handler main() {
        Handler h = main;
        if (h == null) main = h = new Handler(Looper.getMainLooper());
        return h;
    }

    static void update(boolean on, int newStyle, int percent) {
        update(on, newStyle, percent, false, HyperBigClock.clampStyle(newStyle) == HyperBigClock.STYLE_OUTLINE);
    }

    static void update(boolean on, int newStyle, int percent, boolean outlineH, boolean outlineM) {
        update(on, newStyle, percent, outlineH, outlineM, true);
    }

    static void update(boolean on, int newStyle, int percent, boolean outlineH, boolean outlineM, boolean dimM) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main().post(() -> update(on, newStyle, percent, outlineH, outlineM, dimM));
            return;
        }
        int clampedStyle = HyperBigClock.clampStyle(newStyle);
        int clampedScale = HyperBigClock.clampScale(percent);
        boolean changed = on != HyperBigClock.enabled
                || (clampedStyle != HyperBigClock.style || clampedScale != HyperBigClock.scale
                || outlineH != HyperBigClock.outlineHour || outlineM != HyperBigClock.outlineMinute
                || dimM != HyperBigClock.dimMinute);
        HyperBigClock.enabled = on;
        HyperBigClock.style = clampedStyle;
        HyperBigClock.scale = clampedScale;
        HyperBigClock.outlineHour = outlineH;
        HyperBigClock.outlineMinute = outlineM;
        HyperBigClock.dimMinute = dimM;
        if (changed) {
            AnalogClock.reapplyAll();
            ClockLayout.applyNow();
        }
    }

    static void updateFrontLayers(boolean frontH, boolean frontM) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main().post(() -> updateFrontLayers(frontH, frontM));
            return;
        }
        if (frontH == HyperBigClock.frontHour && frontM == HyperBigClock.frontMinute) return;
        HyperBigClock.frontHour = frontH;
        HyperBigClock.frontMinute = frontM;
        ClockLayout.applyNow();
        AnalogClock.invalidateTrackedClocks();
    }

    /** Triggers the smooth HyperOS 3 Lock Screen <-> AOD morph and pumps redraws until settled. */
    static void onAodChanged(boolean toAod) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main().post(() -> onAodChanged(toAod));
            return;
        }
        HyperBigClock.setAodTarget(toAod);
        ClockLayout.enforceLockIconsHidden();
        if (HyperBigClock.enabled) ClockLayout.updateBigClockAodPosition();
        AnalogClock.invalidateTrackedClocks();
        if (HyperBigClock.isAodAnimating()) kickAodAnimation();
    }

    static void kickAodAnimation() {
        if (!HyperBigClock.isAodAnimating()) return;
        if (!AOD_TICK_SCHEDULED.compareAndSet(false, true)) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                Choreographer.getInstance().postFrameCallback(AOD_FRAME_CALLBACK);
                return;
            } catch (Throwable ignored) { }
        }
        main().postDelayed(AOD_TICK_RUNNABLE, 16L);
    }

    private static void runAodTick() {
        AOD_TICK_SCHEDULED.set(false);
        HyperBigClock.currentAodProgress(false);
        ClockLayout.enforceLockIconsHidden();
        if (HyperBigClock.enabled) ClockLayout.updateBigClockAodPosition();
        AnalogClock.invalidateTrackedClocks();
        if (HyperBigClock.isAodAnimating()) {
            kickAodAnimation();
        } else if (HyperBigClock.enabled) {
            ClockLayout.schedule();
        }
    }

    /** Loads a HyperOS Big Clock font inside a hooked process (unpacked from the module APK, or assets in tests). */
    static Typeface loadFont(Context context, String fontId) {
        if (HookEntry.modulePath != null) {
            try {
                String path = FontResolver.realPath(fontId);
                if (path != null) {
                    Typeface tf = HyperBigClock.typefaceFromFile(fontId, new File(path));
                    if (tf != null) return tf;
                }
            } catch (RuntimeException e) {
                HookEntry.log("HyperBigClock font " + fontId, e);
            }
        }
        return HyperBigClock.typefaceFromAssets(context, fontId);
    }

    /**
     * Replacement span drawn inside OriginOS's clock {@link android.widget.TextView}.
     * Inherits color, alpha, depth-effect compositing, and animations from the host view's paint.
     */
    static final class BigClockSpan extends AnalogClock.OwnSpan {
        final int boxWidth;
        final int maxHeight;
        final int style;
        final int percent;
        final int hour, minute;
        final boolean aod;
        final boolean showDate;
        final boolean outlineHour;
        final boolean outlineMinute;
        final boolean dimMinute;
        final boolean useDateFont;
        final boolean dofLayer;
        final int width;
        final int height;
        final int padX;
        final int padTop;
        final int padBottom;
        private final WeakReference<Object> componentRef;
        private final HyperBigClock.Metrics metrics;
        private final Typeface neumatic;
        private final Typeface heading;
        private final Typeface dateFont;
        private final HyperBigClock.DateParts date;
        private RectF ink;
        private boolean logged;

        BigClockSpan(CharSequence original, int boxWidth, int maxHeight, int hour, int minute, boolean aod,
                int style, int percent, boolean showDate, boolean outlineHour, boolean outlineMinute, Context context) {
            this(original, boxWidth, maxHeight, hour, minute, aod, style, percent, showDate,
                    outlineHour, outlineMinute, HyperBigClock.dimMinute, false, null, context);
        }

        BigClockSpan(CharSequence original, int boxWidth, int maxHeight, int hour, int minute, boolean aod,
                int style, int percent, boolean showDate, boolean outlineHour, boolean outlineMinute,
                boolean dofLayer, Object component, Context context) {
            this(original, boxWidth, maxHeight, hour, minute, aod, style, percent, showDate,
                    outlineHour, outlineMinute, HyperBigClock.dimMinute, dofLayer, component, context);
        }

        BigClockSpan(CharSequence original, int boxWidth, int maxHeight, int hour, int minute, boolean aod,
                int style, int percent, boolean showDate, boolean outlineHour, boolean outlineMinute,
                boolean dimMinute, boolean dofLayer, Object component, Context context) {
            super(original);
            this.boxWidth = Math.max(1, boxWidth);
            this.maxHeight = Math.max(0, maxHeight);
            this.style = HyperBigClock.clampStyle(style);
            this.percent = HyperBigClock.clampScale(percent);
            this.hour = hour;
            this.minute = minute;
            this.aod = aod;
            this.showDate = showDate;
            this.outlineHour = outlineHour;
            this.outlineMinute = outlineMinute;
            this.dimMinute = dimMinute;
            this.useDateFont = ClockLayout.dateFont;
            this.dofLayer = dofLayer;
            this.componentRef = new WeakReference<>(component);
            this.neumatic = loadFont(context, HyperBigClock.FONT_NEUMATIC_ID);
            this.heading = loadFont(context, HyperBigClock.FONT_HEADING_ID);
            this.dateFont = this.useDateFont
                    ? (this.style == HyperBigClock.STYLE_TALL && this.heading != null ? this.heading : this.neumatic)
                    : null;
            this.date = showDate ? HyperBigClock.currentDate() : null;
            this.metrics = HyperBigClock.measure(this.style, this.boxWidth, this.maxHeight,
                    this.showDate, this.neumatic, this.heading);
            this.width = this.metrics.width;
            this.height = this.metrics.height;
            this.padX = this.metrics.padX;
            this.padTop = this.metrics.padTop;
            this.padBottom = this.metrics.padBottom;
        }

        @Override public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            if (fm != null) {
                int above = height - padBottom;
                fm.ascent = -above;
                fm.top = -above;
                fm.descent = padBottom;
                fm.bottom = padBottom;
                fm.leading = 0;
            }
            return width;
        }

        void inkBounds(Paint paint, RectF out) {
            if (ink == null) {
                ink = new RectF();
                HyperBigClock.drawStyle(null, ink, paint, style, metrics, 0f, 0f, hour, minute, showDate, date,
                        neumatic, heading, outlineHour, outlineMinute, dimMinute, true, true, showDate, dateFont);
            }
            out.set(ink);
        }

        @Override public void draw(Canvas canvas, CharSequence text, int start, int end, float x,
                int top, int y, int bottom, Paint paint) {
            try {
                float boxTop = y - (height - padBottom);
                boolean liveAod = aod || AdaptiveClock.inAod;
                Object comp = componentRef.get();
                float bgAlpha = ClockLayout.dofAodBgAlpha(comp);
                float aodProg = HyperBigClock.currentAodProgress(aod);
                if (!aod && !liveAod && !HyperBigClock.isAodAnimating() && bgAlpha > 0.01f && bgAlpha < 0.99f) {
                    aodProg = Math.max(aodProg, bgAlpha);
                }
                if (HyperBigClock.isAodAnimating()) kickAodAnimation();
                boolean split = !liveAod && (HyperBigClock.frontHour || HyperBigClock.frontMinute)
                        && ClockLayout.isDofFrontLayerReady(comp);
                if (!split) {
                    HyperBigClock.drawStyle(canvas, null, paint, style, metrics, x, boxTop, hour, minute, showDate, date,
                            neumatic, heading, outlineHour, outlineMinute, dimMinute, true, true, showDate,
                            dateFont, 1f, aodProg);
                    return;
                }
                if (!dofLayer) {
                    HyperBigClock.drawStyle(canvas, null, paint, style, metrics, x, boxTop, hour, minute, showDate, date,
                            neumatic, heading, outlineHour, outlineMinute, dimMinute,
                            !HyperBigClock.frontHour, !HyperBigClock.frontMinute, showDate, dateFont, 1f, aodProg);
                    return;
                }
                // Above wallpaper cutout (hourViewDof): draw selected front parts at full opacity immediately.
                HyperBigClock.drawStyle(canvas, null, paint, style, metrics, x, boxTop, hour, minute, showDate, date,
                        neumatic, heading, outlineHour, outlineMinute, dimMinute,
                        HyperBigClock.frontHour, HyperBigClock.frontMinute, false, dateFont, 1f, aodProg);
                // While aod_root_view_bg_top is still fading out on wake (1 -> 0), cross-fade the
                // behind-cutout parts at bgAlpha so there is neither a blackout flash nor a post-wake delay.
                if (bgAlpha > 0.01f && (!HyperBigClock.frontHour || !HyperBigClock.frontMinute || showDate)) {
                    int origAlpha = paint.getAlpha();
                    try {
                        paint.setAlpha(Math.max(0, Math.min(255, Math.round(origAlpha * bgAlpha))));
                        HyperBigClock.drawStyle(canvas, null, paint, style, metrics, x, boxTop, hour, minute, showDate, date,
                                neumatic, heading, outlineHour, outlineMinute, dimMinute,
                                !HyperBigClock.frontHour, !HyperBigClock.frontMinute, showDate,
                                dateFont, 1f, aodProg);
                    } finally {
                        paint.setAlpha(origAlpha);
                    }
                }
            } catch (Throwable t) {
                if (!logged) {
                    logged = true;
                    HookEntry.log("HyperBigClock draw", t);
                }
            }
        }
    }
}
