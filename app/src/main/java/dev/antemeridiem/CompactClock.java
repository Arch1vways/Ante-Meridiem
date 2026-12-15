package dev.antemeridiem;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.View;
import android.view.ViewParent;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;

/**
 * Minimalist single-line Compact lock screen clock: {@code 9:41   Tue 9 Jan} centered cleanly
 * beneath the status bar / camera cutout. Kept free of Xposed imports so {@link MainActivity},
 * {@link FontStore}, and {@link FontsProvider} can use it directly in the app UI process.
 */
final class CompactClock {
    static final String KEY_ENABLED = "compact_clock";
    static final String KEY_SCALE = "compact_clock_scale";
    static final int MIN_SCALE = 50, MAX_SCALE = 150, DEFAULT_SCALE = 100;

    /** Base font size as a share of screen short side at 100% scale (~20sp on a 350dp phone). */
    private static final float BASE_TEXT_SHARE = 0.056f;
    private static final float DATE_ALPHA = 0.94f;
    private static final float GAP_EM = 0.95f;

    static volatile boolean enabled;
    static volatile int scale = DEFAULT_SCALE;

    private static volatile Typeface timeTf;
    private static volatile Typeface dateTf;

    private CompactClock() { }

    static int clampScale(int percent) {
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, percent));
    }

    static Typeface timeTypeface() {
        Typeface tf = timeTf;
        if (tf != null) return tf;
        try {
            tf = Typeface.create("sans-serif", Typeface.BOLD);
        } catch (RuntimeException ignored) {
            tf = Typeface.DEFAULT_BOLD;
        }
        timeTf = tf;
        return tf;
    }

    static Typeface dateTypeface() {
        Typeface tf = dateTf;
        if (tf != null) return tf;
        try {
            tf = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        } catch (RuntimeException ignored) {
            tf = Typeface.SANS_SERIF;
        }
        dateTf = tf;
        return tf;
    }

    /** Formats e.g. {@code "Tue 9 Jan"} in the device's current locale (without trailing dots). */
    static String currentDateText() {
        return formatDate(Calendar.getInstance(), Locale.getDefault());
    }

    static String previewDateText() {
        return "Tue 9 Jan";
    }

    static String formatDate(Calendar cal, Locale locale) {
        Locale loc = locale != null ? locale : Locale.ENGLISH;
        String wd = stripTrailingDot(new SimpleDateFormat("EEE", loc).format(cal.getTime()));
        String day = String.valueOf(cal.get(Calendar.DAY_OF_MONTH));
        String mon = stripTrailingDot(new SimpleDateFormat("MMM", loc).format(cal.getTime()));
        return capitalize(wd, loc) + " " + day + " " + mon;
    }

    static String formatTime(int hour, int minute) {
        int h = Math.max(0, hour % 100);
        int m = Math.max(0, minute % 60);
        return h + ":" + String.format(Locale.ROOT, "%02d", m);
    }

    private static String capitalize(String s, Locale loc) {
        if (TextUtils.isEmpty(s)) return "";
        if (s.length() == 1) return s.toUpperCase(loc);
        return s.substring(0, 1).toUpperCase(loc) + s.substring(1);
    }

    private static String stripTrailingDot(String s) {
        if (s == null) return "";
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '.') end--;
        return s.substring(0, end);
    }

    /** Target content width inside the lock screen host (94% of host width for safe centering). */
    static int boxWidth(TextView view) {
        DisplayMetrics dm = view.getResources().getDisplayMetrics();
        int screenW = Math.min(dm.widthPixels, dm.heightPixels);
        View host = findKeyguardHost(view);
        int hostW = host != null && host.getWidth() > 0 ? host.getWidth() : screenW;
        return Math.max(1, Math.round(hostW * 0.94f));
    }

    /** Vertical top anchor inside the lock screen host: right beneath the status bar / camera cutout. */
    static float targetTopInHost(int hostH) {
        return hostH * 0.082f;
    }

    private static View findKeyguardHost(View view) {
        for (ViewParent p = view.getParent(); p instanceof View; p = p.getParent()) {
            View v = (View) p;
            String name = v.getClass().getSimpleName();
            if ("KeyguardOsView".equals(name) || "KeyguardPreviewContainer".equals(name)) return v;
        }
        return null;
    }

    static final class Metrics {
        final int width;
        final int height;
        final int padX;
        final int padTop;
        final int padBottom;
        final float textSize;
        final float ascent; // positive distance from top of ink to baseline

        Metrics(int width, int height, int padX, int padTop, int padBottom, float textSize, float ascent) {
            this.width = Math.max(1, width);
            this.height = Math.max(1, height);
            this.padX = Math.max(0, padX);
            this.padTop = Math.max(0, padTop);
            this.padBottom = Math.max(0, padBottom);
            this.textSize = textSize;
            this.ascent = ascent;
        }
    }

    static Metrics measure(int boxW, int scalePercent, boolean showDate, String dateText) {
        return measure(boxW, scalePercent, showDate, dateText, null);
    }

    static Metrics measure(int boxW, int scalePercent, boolean showDate, String dateText, Paint source) {
        float totalW = Math.max(16f, boxW);
        int padX = Math.max(4, Math.round(totalW * 0.02f));
        float availW = Math.max(12f, totalW - 2f * padX);
        float textSize = Math.max(6f, totalW * BASE_TEXT_SHARE * (clampScale(scalePercent) / 100f));

        Paint tp = configuredTimePaint(source, textSize);
        boolean hasDate = showDate && !TextUtils.isEmpty(dateText);
        Paint dp = hasDate ? configuredDatePaint(source, textSize, dateText) : null;
        String sampleTime = "23:59";
        float needW = tp.measureText(sampleTime)
                + (hasDate && dp != null ? textSize * GAP_EM + dp.measureText(dateText) : 0f);
        if (needW > availW && needW > 1f) {
            textSize = Math.max(6f, textSize * (availW / needW));
            tp.setTextSize(textSize);
            if (dp != null) dp.setTextSize(textSize);
        }

        Rect r = new Rect();
        tp.getTextBounds("0123456789:", 0, 11, r);
        float top = r.top;
        float bottom = r.bottom;
        if (hasDate && dp != null) {
            Rect dr = new Rect();
            dp.getTextBounds("Agjpqy" + dateText, 0, 6 + dateText.length(), dr);
            top = Math.min(top, dr.top);
            bottom = Math.max(bottom, dr.bottom);
        }
        float inkH = Math.max(textSize * 0.85f, bottom - top);
        float ascent = top < 0f ? -top : textSize * 0.78f;
        int padTop = Math.max(3, (int) Math.ceil(textSize * 0.14f));
        int padBottom = Math.max(4, (int) Math.ceil(textSize * 0.18f));
        int totalH = (int) Math.ceil(inkH) + padTop + padBottom;
        return new Metrics(Math.round(totalW), totalH, padX, padTop, padBottom, textSize, ascent);
    }

    static void draw(Canvas canvas, Paint source, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, String dateText) {
        draw(canvas, null, source, m, left, top, hour, minute, showDate, dateText);
    }

    static void draw(Canvas canvas, RectF ink, Paint source, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, String dateText) {
        int baseAlpha = source != null ? source.getAlpha() : 255;
        Paint tp = configuredTimePaint(source, m.textSize);
        tp.setAlpha(baseAlpha);

        String hStr = String.valueOf(Math.max(0, hour % 100));
        String mStr = String.format(Locale.ROOT, "%02d", Math.max(0, minute % 60));
        float hW = tp.measureText(hStr);
        float colonW = tp.measureText(":");
        float mW = tp.measureText(mStr);
        float timeW = hW + colonW + mW;

        boolean hasDate = showDate && !TextUtils.isEmpty(dateText);
        Paint dp = null;
        float dateW = 0f;
        float gap = 0f;
        if (hasDate) {
            dp = configuredDatePaint(source, m.textSize, dateText);
            dp.setAlpha(Math.round(baseAlpha * DATE_ALPHA));
            dateW = dp.measureText(dateText);
            gap = m.textSize * GAP_EM;
        }

        float contentW = timeW + (hasDate ? gap + dateW : 0f);
        float innerW = m.width - 2f * m.padX;
        float startX = left + m.padX + Math.max(0f, (innerW - contentW) / 2f);
        float baseline = top + m.padTop + m.ascent;

        // Draw hours, optically centered colon, and minutes
        ClockGlyphs.text(canvas, ink, hStr, startX, baseline, tp);
        Rect dRect = new Rect(), cRect = new Rect();
        tp.getTextBounds("8", 0, 1, dRect);
        tp.getTextBounds(":", 0, 1, cRect);
        float colonShiftY = (!dRect.isEmpty() && !cRect.isEmpty())
                ? (dRect.exactCenterY() - cRect.exactCenterY()) : 0f;
        ClockGlyphs.text(canvas, ink, ":", startX + hW, baseline + colonShiftY, tp);
        ClockGlyphs.text(canvas, ink, mStr, startX + hW + colonW, baseline, tp);

        if (hasDate && dp != null) {
            ClockGlyphs.text(canvas, ink, dateText, startX + timeW + gap, baseline, dp);
        }
    }

    private static Paint configuredTimePaint(Paint source, float textSize) {
        Typeface tf = (source != null && source.getTypeface() != null)
                ? source.getTypeface() : timeTypeface();
        return configuredPaint(source, tf, textSize);
    }

    private static Paint configuredDatePaint(Paint source, float textSize, String dateText) {
        if (source != null && source.getTypeface() != null) {
            Paint candidate = configuredPaint(source, source.getTypeface(), textSize);
            if (canRenderAll(candidate, dateText)) return candidate;
        }
        return configuredPaint(source, dateTypeface(), textSize);
    }

    private static boolean canRenderAll(Paint paint, String s) {
        if (TextUtils.isEmpty(s)) return true;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int len = Character.charCount(cp);
            if (!Character.isWhitespace(cp) && !paint.hasGlyph(s.substring(i, i + len))) return false;
            i += len;
        }
        return true;
    }

    private static Paint configuredPaint(Paint source, Typeface tf, float textSize) {
        Paint p = source != null ? new Paint(source) : new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.clearShadowLayer();
        p.setAntiAlias(true);
        p.setSubpixelText(true);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(tf);
        p.setTextSize(textSize);
        p.setTextScaleX(1f);
        p.setLetterSpacing(-0.01f);
        p.setFakeBoldText(false);
        p.setUnderlineText(false);
        p.setStrikeThruText(false);
        p.setFontFeatureSettings("tnum");
        return p;
    }
}
