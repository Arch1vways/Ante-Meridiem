package dev.antemeridiem;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;

/**
 * Hook-side integration for {@link CompactClock}: runs only inside hooked processes (System UI / Themes)
 * where LSPosed provides {@code libxposed-api}.
 */
final class CompactClockHook {
    private static volatile Handler main;

    private CompactClockHook() { }

    private static Handler main() {
        Handler h = main;
        if (h == null) main = h = new Handler(Looper.getMainLooper());
        return h;
    }

    static void update(boolean on, int percent) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main().post(() -> update(on, percent));
            return;
        }
        int clampedScale = CompactClock.clampScale(percent);
        boolean changed = on != CompactClock.enabled || (on && clampedScale != CompactClock.scale);
        CompactClock.enabled = on;
        CompactClock.scale = clampedScale;
        if (changed) {
            AnalogClock.reapplyAll();
            ClockLayout.applyNow();
        }
    }

    /** Replacement span drawn inside OriginOS's clock {@link android.widget.TextView}. */
    static final class CompactClockSpan extends AnalogClock.OwnSpan {
        final int boxWidth;
        final int percent;
        final int hour, minute;
        final boolean aod;
        final boolean showDate;
        final Typeface typeface;
        final String variationSettings;
        final int width;
        final int height;
        final int padX;
        final int padTop;
        final int padBottom;
        private final String dateText;
        private final CompactClock.Metrics metrics;
        private RectF ink;
        private boolean logged;

        CompactClockSpan(CharSequence original, int boxWidth, int hour, int minute, boolean aod,
                int percent, boolean showDate, Paint sourcePaint) {
            super(original);
            this.boxWidth = Math.max(1, boxWidth);
            this.percent = CompactClock.clampScale(percent);
            this.hour = hour;
            this.minute = minute;
            this.aod = aod;
            this.showDate = showDate;
            this.typeface = sourcePaint != null ? sourcePaint.getTypeface() : null;
            this.variationSettings = sourcePaint != null ? sourcePaint.getFontVariationSettings() : null;
            this.dateText = showDate ? CompactClock.currentDateText() : null;
            this.metrics = CompactClock.measure(this.boxWidth, this.percent, this.showDate, this.dateText, sourcePaint);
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
                CompactClock.draw(null, ink, paint, metrics, 0f, 0f, hour, minute, showDate, dateText);
            }
            out.set(ink);
        }

        @Override public void draw(Canvas canvas, CharSequence text, int start, int end, float x,
                int top, int y, int bottom, Paint paint) {
            try {
                float boxTop = y - (height - padBottom);
                CompactClock.draw(canvas, paint, metrics, x, boxTop, hour, minute, showDate, dateText);
            } catch (Throwable t) {
                if (!logged) {
                    logged = true;
                    HookEntry.log("CompactClock draw", t);
                }
            }
        }
    }
}
