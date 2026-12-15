package dev.antemeridiem;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * HyperOS 3 "Big clock" lock screen layout system (4 authentic styles):
 * <ul>
 *   <li>{@link #STYLE_STACKED} (0): Stacked bold condensed HH / MM ({@code NeumaticCompressed})
 *       with vertical date and cutout weekday pill on top-right.</li>
 *   <li>{@link #STYLE_TALL} (1, default): Ultra-tall super-compressed side-by-side HH (solid) +
 *       MM (dimmed) ({@code HeadingNow-06Bold-mono}) with bottom-left date.</li>
 *   <li>{@link #STYLE_OUTLINE} (2): Condensed side-by-side HH (solid) + MM (hollow outline)
 *       ({@code NeumaticCompressed}) with bottom-left date.</li>
 *   <li>{@link #STYLE_POSTER} (3): Editorial 3-line stack: HH + dimmed MM / WEEKDAY / M/d
 *       ({@code NeumaticCompressed} with condensed sans fallback for non-Latin scripts).</li>
 * </ul>
 *
 * <p>Rendered via {@link BigClockSpan} (a subclass of {@link AnalogClock.OwnSpan}) directly inside
 * the plugin's own clock {@link TextView}, so OriginOS depth effect ({@code Dof} views), lock
 * screen colors, animations, and AOD all work natively.
 */
final class HyperBigClock {
    static final String KEY_ENABLED = "hyper_big_clock";
    static final String KEY_STYLE = "hyper_big_clock_style";
    static final String KEY_SCALE = "hyper_big_clock_scale";
    static final String KEY_OUTLINE_HOUR = "hyper_big_clock_outline_hour";
    static final String KEY_OUTLINE_MINUTE = "hyper_big_clock_outline_minute";
    static final String KEY_DIM_MINUTE = "hyper_big_clock_dim_minute";
    static final String KEY_FRONT_HOUR = "clock_front_hour";
    static final String KEY_FRONT_MINUTE = "clock_front_minute";

    static final String FONT_NEUMATIC_ID = "lf.hyperos_neumatic";
    static final String FONT_HEADING_ID = "lf.hyperos_heading_now";
    static final String ASSET_NEUMATIC = "fonts/hyperos_neumatic.otf";
    static final String ASSET_HEADING = "fonts/hyperos_heading_now.otf";

    static final int STYLE_STACKED = 0;
    static final int STYLE_TALL = 1;
    static final int STYLE_OUTLINE = 2;
    static final int STYLE_POSTER = 3;
    static final int STYLE_COUNT = 4;
    static final int DEFAULT_STYLE = STYLE_TALL;

    static final int MIN_SCALE = 50, MAX_SCALE = 150, DEFAULT_SCALE = 100;

    /** Base clock width as a share of screen short side at 100% scale (identical on lock screen and AOD). */
    static final float LOCK_WIDTH_SHARE = 0.94f;
    static final float AOD_WIDTH_SHARE = 0.94f;
    private static final float MAX_WIDTH_SHARE = 0.97f;
    /** Maximum share of screen height at 100% scale (spans from below status bar down under fingerprint ring like HyperOS 3). */
    private static final float BASE_MAX_HEIGHT_SHARE = 0.855f;
    private static final float MAX_HEIGHT_SHARE = 0.90f;
    private static final float DIM_ALPHA = 0.48f;
    private static final float OUTLINE_ALPHA = 0.90f;
    private static final float DATE_ALPHA = 0.92f;
    /** HyperOS 3 AOD transition timing & OLED-safe styling constants. */
    private static final long AOD_ENTER_DURATION_MS = 460L;
    private static final long AOD_EXIT_DURATION_MS = 380L;
    private static final float AOD_BRIGHT_ALPHA = 0.86f;
    private static final float AOD_DIM_ALPHA = 0.48f;
    private static final float AOD_DATE_ALPHA = 0.74f;
    private static final float AOD_POSTER_TEXT_ALPHA = 0.62f;
    private static final int AOD_MONO_WHITE = 0xFFEBEBEB;

    private static final Map<String, Typeface> TYPEFACES = new HashMap<>();
    /** Caches simplified single-contour glyph paths at local (0,0) so 120Hz AOD morphs do zero PathOps per frame. */
    private static final LruCache<String, Path> GLYPH_PATH_CACHE = new LruCache<>(32);

    /** Live settings pushed from FontsProvider (off until enabled in the app). */
    static volatile boolean enabled;
    static volatile int style = DEFAULT_STYLE;
    static volatile int scale = DEFAULT_SCALE;
    static volatile boolean outlineHour;
    static volatile boolean outlineMinute;
    /** Dim minutes in Tall & Poster styles (true by default; false draws minutes at full opacity). */
    static volatile boolean dimMinute = true;
    /** Bring hours and/or minutes in front of the lock screen wallpaper depth cutout. */
    static volatile boolean frontHour;
    static volatile boolean frontMinute;

    /** Smooth HyperOS 3 Keyguard <-> AOD transition progress (0 = Lock Screen, 1 = AOD). */
    private static volatile float aodProgress;
    private static volatile float aodTarget;
    private static volatile float aodAnimFrom;
    private static volatile long aodAnimStartMs;

    private HyperBigClock() { }

    static void setAodTarget(boolean toAod) {
        float want = toAod ? 1f : 0f;
        if (Math.abs(want - aodTarget) < 0.001f) return;
        aodAnimFrom = currentAodProgress(false);
        aodTarget = want;
        aodAnimStartMs = SystemClock.uptimeMillis();
    }

    static void setAodImmediate(boolean toAod) {
        float v = toAod ? 1f : 0f;
        aodProgress = v;
        aodTarget = v;
        aodAnimFrom = v;
        aodAnimStartMs = 0L;
    }

    /** Returns eased HyperOS 3 AOD morph progress in [0..1] (0 = Lock Screen, 1 = AOD). */
    static float currentAodProgress(boolean forceAod) {
        if (forceAod) return 1f;
        float target = aodTarget;
        float from = aodAnimFrom;
        if (Math.abs(target - from) < 0.001f) {
            aodProgress = target;
            return target;
        }
        long duration = target > from ? AOD_ENTER_DURATION_MS : AOD_EXIT_DURATION_MS;
        long elapsed = Math.max(0L, SystemClock.uptimeMillis() - aodAnimStartMs);
        float t = Math.min(1f, elapsed / (float) duration);
        // Silky quartic ease-out matching HyperOS 3 magazine lockscreen-to-AOD deceleration.
        float inv = 1f - t;
        float inv2 = inv * inv;
        float eased = 1f - inv2 * inv2;
        float cur = from + (target - from) * eased;
        if (t >= 1f) {
            cur = target;
            aodAnimFrom = target;
        }
        aodProgress = cur;
        return cur;
    }

    static boolean isAodAnimating() {
        return Math.abs(aodProgress - aodTarget) > 0.005f;
    }

    static int clampStyle(int s) {
        return s >= 0 && s < STYLE_COUNT ? s : DEFAULT_STYLE;
    }

    static int clampScale(int percent) {
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, percent));
    }

    /** Loads a bundled HyperOS Big Clock typeface directly from app APK assets (safe in app UI process). */
    static synchronized Typeface typefaceFromAssets(Context context, String fontId) {
        Typeface cached = TYPEFACES.get(fontId);
        if (cached != null) return cached;
        if (context == null) return null;
        String asset = FONT_HEADING_ID.equals(fontId) ? ASSET_HEADING : ASSET_NEUMATIC;
        try {
            Typeface loaded = Typeface.createFromAsset(context.getAssets(), asset);
            if (loaded != null) TYPEFACES.put(fontId, loaded);
            return loaded;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Loads a bundled HyperOS Big Clock typeface from an unpacked font file (used by hooked processes). */
    static synchronized Typeface typefaceFromFile(String fontId, File file) {
        Typeface cached = TYPEFACES.get(fontId);
        if (cached != null) return cached;
        if (file == null || !file.isFile()) return null;
        Typeface loaded = new Typeface.Builder(file).build();
        if (loaded != null) TYPEFACES.put(fontId, loaded);
        return loaded;
    }

    private static Typeface sansMedium() {
        Typeface cached;
        synchronized (TYPEFACES) {
            cached = TYPEFACES.get("sans-medium");
            if (cached != null) return cached;
        }
        Typeface tf;
        try {
            tf = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        } catch (RuntimeException e) {
            tf = Typeface.SANS_SERIF;
        }
        synchronized (TYPEFACES) { TYPEFACES.put("sans-medium", tf); }
        return tf;
    }

    private static Typeface sansCondensedBold() {
        Typeface cached;
        synchronized (TYPEFACES) {
            cached = TYPEFACES.get("sans-condensed-bold");
            if (cached != null) return cached;
        }
        Typeface tf;
        try {
            tf = Typeface.create("sans-serif-condensed", Typeface.BOLD);
        } catch (RuntimeException e) {
            tf = Typeface.DEFAULT_BOLD;
        }
        synchronized (TYPEFACES) { TYPEFACES.put("sans-condensed-bold", tf); }
        return tf;
    }

    /** Target content width for the Big Clock span inside {@code view}, sized edge-to-edge like HyperOS 3. */
    static int boxWidth(TextView view, boolean aod, int scalePercent) {
        return boxWidth(view, aod, style, scalePercent);
    }

    static int boxWidth(TextView view, boolean aod, int clockStyle, int scalePercent) {
        DisplayMetrics dm = view.getResources().getDisplayMetrics();
        int screenW = Math.min(dm.widthPixels, dm.heightPixels);
        // Prefer the KeyguardOsView host dimensions when available (handles scaled lockscreen editor previews too).
        View host = findKeyguardHost(view);
        int hostW = host != null && host.getWidth() > 0 ? host.getWidth() : screenW;
        int desired = boxWidth(hostW, aod, scalePercent);

        // Only clamp to ancestor width when there is no full-screen KeyguardOsView host (e.g. narrow unit-test containers).
        if (host == null) {
            int avail = availableWidth(view);
            if (avail > 0) desired = Math.min(desired, avail);
        }
        return desired;
    }

    static int boxWidth(int hostWidth, boolean aod, int scalePercent) {
        float share = (aod ? AOD_WIDTH_SHARE : LOCK_WIDTH_SHARE) * clampScale(scalePercent) / 100f;
        return Math.max(1, Math.round(hostWidth * Math.min(MAX_WIDTH_SHARE, share)));
    }

    /** Maximum pixel height allowed inside the lock screen host at the given scale percent. */
    static int maxBoxHeight(TextView view) {
        return maxBoxHeight(view, scale);
    }

    static int maxBoxHeight(TextView view, int scalePercent) {
        DisplayMetrics dm = view.getResources().getDisplayMetrics();
        int screenH = Math.max(dm.widthPixels, dm.heightPixels);
        View host = findKeyguardHost(view);
        int hostH = host != null && host.getHeight() > 0 ? host.getHeight() : screenH;
        return maxBoxHeight(hostH, scalePercent);
    }

    static int maxBoxHeight(int hostHeight, int scalePercent) {
        float scaleFrac = clampScale(scalePercent) / 100f;
        float share = Math.min(MAX_HEIGHT_SHARE, BASE_MAX_HEIGHT_SHARE * scaleFrac);
        return Math.max(1, Math.round(hostHeight * share));
    }

    private static View findKeyguardHost(View view) {
        for (ViewParent p = view.getParent(); p instanceof View; p = p.getParent()) {
            View v = (View) p;
            String name = v.getClass().getSimpleName();
            if ("KeyguardOsView".equals(name) || "KeyguardPreviewContainer".equals(name)) return v;
        }
        return null;
    }

    /**
     * Exact full-screen visible digit/date bounding box for the given screen size, style, and scale.
     * Matches the live lock screen and editor framing so OriginOS depth-effect cutout checks align
     * with the actual rendered Big Clock font anywhere on screen.
     */
    static RectF clockRectForScreen(int screenW, int screenH, int clockStyle, int scalePercent,
            boolean showDate, Typeface neumatic, Typeface heading) {
        int w = Math.max(1, Math.min(screenW, screenH));
        int h = Math.max(1, Math.max(screenW, screenH));
        int s = clampStyle(clockStyle);
        Metrics m = measure(s, boxWidth(w, false, scalePercent), maxBoxHeight(h, scalePercent),
                showDate, neumatic, heading);
        float visibleW = Math.max(1f, m.width - 2f * m.padX);
        float visibleH = Math.max(1f, m.height - m.padTop - m.padBottom);
        float left = (w - visibleW) / 2f;
        float top = targetTopInHost(s, h, Math.round(visibleH));
        float right = Math.min(w, left + visibleW);
        float bottom = Math.min(h, top + visibleH);
        return new RectF(left, top, right, bottom);
    }

    /** HyperOS 3 vertical top anchor on the lock screen. */
    static float targetTopInHost(int clockStyle, int hostH, int clockH) {
        int s = clampStyle(clockStyle);
        if (s == STYLE_STACKED) {
            // Centered across the full usable height (top ~7% right under status bar down to ~92.5% under fingerprint).
            float centered = (hostH - clockH) / 2f;
            return Math.max(hostH * 0.068f, Math.min(hostH * 0.22f, centered));
        }
        if (s == STYLE_TALL) {
            return hostH * 0.065f;
        }
        return hostH * 0.072f;
    }

    /** Vertical top anchor in AOD: dead-center of the screen regardless of lock screen placement. */
    static float aodCenterTopInHost(int hostH, int clockH) {
        float centered = (hostH - clockH) / 2f;
        return Math.max(hostH * 0.068f, centered);
    }

    private static int availableWidth(TextView view) {
        int inner = view.getCompoundPaddingLeft() + view.getCompoundPaddingRight();
        View cur = view;
        while (cur != null) {
            ViewGroup.LayoutParams lp = cur.getLayoutParams();
            if (cur.getWidth() > 0 && lp != null && lp.width != ViewGroup.LayoutParams.WRAP_CONTENT) {
                int padding = cur == view ? inner : cur.getPaddingLeft() + cur.getPaddingRight() + inner;
                return Math.max(1, cur.getWidth() - padding);
            }
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams m = (ViewGroup.MarginLayoutParams) lp;
                inner += m.leftMargin + m.rightMargin;
            }
            if (cur != view) inner += cur.getPaddingLeft() + cur.getPaddingRight();
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return -1;
    }

    // ------------------------------------------------------------------ date formatting

    static final class DateParts {
        final String month;
        final String day;
        final String slashDate;     // e.g. "4/6"
        final String weekdayFull;   // e.g. "Sunday" or "Воскресенье"
        final String weekdayUpper;  // e.g. "SUNDAY" or "ВОСКРЕСЕНЬЕ"
        final String weekdayShort;  // e.g. "SUN" or "ВС"

        DateParts(String month, String day, String weekdayFull, String weekdayShort) {
            this.month = month;
            this.day = day;
            this.slashDate = month + "/" + day;
            this.weekdayFull = capitalize(weekdayFull);
            this.weekdayUpper = weekdayFull.toUpperCase(Locale.ENGLISH);
            this.weekdayShort = stripTrailingDot(weekdayShort).toUpperCase(Locale.ENGLISH);
        }
    }

    static DateParts currentDate() {
        Calendar cal = Calendar.getInstance();
        String month = String.valueOf(cal.get(Calendar.MONTH) + 1);
        String day = String.valueOf(cal.get(Calendar.DAY_OF_MONTH));
        String full = new SimpleDateFormat("EEEE", Locale.ENGLISH).format(cal.getTime());
        String shortDay = new SimpleDateFormat("EEE", Locale.ENGLISH).format(cal.getTime());
        return new DateParts(month, day, full, shortDay);
    }

    static DateParts previewDate() {
        return new DateParts("4", "6", "Sunday", "SUN");
    }

    private static String capitalize(String s) {
        if (TextUtils.isEmpty(s)) return "";
        if (s.length() == 1) return s.toUpperCase(Locale.ENGLISH);
        return s.substring(0, 1).toUpperCase(Locale.ENGLISH) + s.substring(1);
    }

    private static String stripTrailingDot(String s) {
        if (s == null) return "";
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '.') end--;
        return s.substring(0, end);
    }

    // ------------------------------------------------------------------ measurement & rendering

    /** Precomputed layout metrics for a Big Clock style inside a given width, with safe bleed padding on all 4 sides. */
    static final class Metrics {
        final int width;
        final int height;
        final int padX;
        final int padTop;
        final int padBottom;
        final float contentWidth;
        final float contentHeight;
        final float digitSize;
        final float digitInkH;
        final float digitInkTop;    // negative offset from baseline to top of all-digits ink
        final float pairAdvance;    // advance width of "00"
        final float textScaleX;
        final float extraParam;     // style-specific cached dimension (rowGap, dateSize, lineGap)

        Metrics(int width, int height, int padX, int padTop, int padBottom,
                float contentWidth, float contentHeight, float digitSize, float digitInkH,
                float digitInkTop, float pairAdvance, float textScaleX, float extraParam) {
            this.width = Math.max(1, width);
            this.height = Math.max(1, height);
            this.padX = Math.max(0, padX);
            this.padTop = Math.max(0, padTop);
            this.padBottom = Math.max(0, padBottom);
            this.contentWidth = Math.max(1f, contentWidth);
            this.contentHeight = Math.max(1f, contentHeight);
            this.digitSize = digitSize;
            this.digitInkH = digitInkH;
            this.digitInkTop = digitInkTop;
            this.pairAdvance = pairAdvance;
            this.textScaleX = textScaleX;
            this.extraParam = extraParam;
        }
    }

    private static boolean canRenderAll(Paint paint, String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int len = Character.charCount(cp);
            if (!Character.isWhitespace(cp) && !paint.hasGlyph(s.substring(i, i + len))) return false;
            i += len;
        }
        return true;
    }

    /** Measures worst-case vertical ink bounds across all 10 digits so no digit overshoot clips. */
    private static void allDigitBounds(Paint p, Rect out) {
        p.getTextBounds("0123456789", 0, 10, out);
    }

    static Metrics measure(int clockStyle, int boxW, boolean showDate, Typeface neumatic, Typeface heading) {
        return measure(clockStyle, boxW, 0, showDate, neumatic, heading);
    }

    /** Measures the style to fit cleanly within {@code boxW} and optional {@code maxH} (if > 0) with zero edge clipping. */
    static Metrics measure(int clockStyle, int boxW, int maxH, boolean showDate, Typeface neumatic, Typeface heading) {
        int s = clampStyle(clockStyle);
        if (s == STYLE_STACKED && maxH > 0) {
            // In HyperOS 3 stacked Big Clock, HH/MM are dead-centered horizontally on the screen while the
            // vertical date & weekday pill sit tucked in the right margin. Size HH/MM directly from maxH
            // (capped so the centered digit column leaves room for the right-margin pill inside boxW).
            return measureStackedFullScreen(boxW, maxH, showDate, neumatic);
        }
        Metrics m = measureForWidth(clockStyle, boxW, showDate, neumatic, heading);
        if (maxH > 0 && m.height > maxH && m.height > 1) {
            int fittedW = Math.max(16, (int) Math.floor(boxW * (maxH / (float) m.height)));
            m = measureForWidth(clockStyle, fittedW, showDate, neumatic, heading);
            // Second pass in case discrete padding added 1-2px
            if (m.height > maxH && m.height > 1 && fittedW > 16) {
                fittedW = Math.max(16, (int) Math.floor(fittedW * (maxH / (float) m.height)));
                m = measureForWidth(clockStyle, fittedW, showDate, neumatic, heading);
            }
        }
        return m;
    }

    /**
     * Full-screen HyperOS 3 stacked layout: HH / MM dead-centered across {@code boxW} and filling {@code maxH}
     * (from below the status bar down under the fingerprint ring), with vertical date + weekday pill tucked
     * into the right margin.
     */
    private static Metrics measureStackedFullScreen(int boxW, int maxH, boolean showDate, Typeface neumatic) {
        float totalW = Math.max(16f, boxW);
        int padX = Math.max(4, (int) Math.ceil(totalW * 0.012f));
        float w = Math.max(12f, totalW - 2f * padX);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(neumatic != null ? neumatic : sansCondensedBold());
        Rect r = new Rect();

        // Maximum digit column width that still leaves room on BOTH sides for symmetry and the right-margin pill
        // (16% left margin, 68% centered digits, 16% right margin with date + pill — matching HyperOS 3 1:1).
        float maxColW = showDate ? w * 0.72f : w * 0.88f;

        // Also compute the digit column width needed to fill maxH vertically (2 rows + 4.5% gap + vertical bleed).
        float availContentH = Math.max(24f, maxH - Math.max(10f, maxH * 0.03f));
        float targetRowH = availContentH / 2.045f;
        p.setTextSize(100f);
        allDigitBounds(p, r);
        float sampleRowH = r.height() > 0 ? r.height() : 72f;
        float sizeFromH = 100f * (targetRowH / sampleRowH);
        float sizeFromW = fitTextSize(p, "88", maxColW, 1f, r);
        float size = Math.min(sizeFromH, sizeFromW);

        p.setTextSize(size);
        allDigitBounds(p, r);
        float rowH = r.height() > 0 ? r.height() : size * 0.72f;
        float rowGap = rowH * 0.042f;
        float contentH = rowH * 2f + rowGap;
        int padTop = Math.max(4, (int) Math.ceil(rowH * 0.02f));
        int padBottom = Math.max(6, (int) Math.ceil(rowH * 0.025f));
        float adv = p.measureText("88");
        return new Metrics(Math.round(totalW), (int) Math.ceil(contentH) + padTop + padBottom,
                padX, padTop, padBottom, w, contentH, size, rowH, r.top, adv, 1f, rowGap);
    }

    private static Metrics measureForWidth(int clockStyle, int boxW, boolean showDate,
            Typeface neumatic, Typeface heading) {
        int s = clampStyle(clockStyle);
        float totalW = Math.max(16f, boxW);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        Rect r = new Rect();
        p.setTextAlign(Paint.Align.LEFT);

        if (s == STYLE_STACKED) {
            int padX = Math.max(4, (int) Math.ceil(totalW * 0.015f));
            float w = Math.max(12f, totalW - 2f * padX);
            Typeface tf = neumatic != null ? neumatic : sansCondensedBold();
            p.setTypeface(tf);
            float colW = showDate ? w * 0.72f : w * 0.88f;
            float size = fitTextSize(p, "88", colW, 1f, r);
            p.setTextSize(size);
            allDigitBounds(p, r);
            float rowH = r.height() > 0 ? r.height() : size * 0.72f;
            float rowGap = rowH * 0.045f;
            float contentH = rowH * 2f + rowGap;
            int padTop = Math.max(4, (int) Math.ceil(rowH * 0.025f));
            int padBottom = Math.max(6, (int) Math.ceil(rowH * 0.03f));
            float adv = p.measureText("88");
            return new Metrics(Math.round(totalW), (int) Math.ceil(contentH) + padTop + padBottom,
                    padX, padTop, padBottom, w, contentH, size, rowH, r.top, adv, 1f, rowGap);
        }

        if (s == STYLE_TALL) {
            int padX = Math.max(6, (int) Math.ceil(totalW * 0.025f));
            float w = Math.max(12f, totalW - 2f * padX);
            Typeface tf = heading != null ? heading : (neumatic != null ? neumatic : sansCondensedBold());
            p.setTypeface(tf);
            float size = fitTextSize(p, "8888", w, 1f, r);
            p.setTextSize(size);
            allDigitBounds(p, r);
            float digitH = r.height() > 0 ? r.height() : size * 0.72f;
            float adv = p.measureText("88");
            float dateSize = w * 0.052f;
            float contentH = digitH;
            int padTop = Math.max(5, (int) Math.ceil(digitH * 0.024f));
            int padBottom = Math.max(6, (int) Math.ceil(digitH * 0.024f));
            if (showDate) {
                float dateGap = w * 0.022f;
                float dateH = measureDateHeight(dateSize);
                contentH = digitH + dateGap + dateH;
                padBottom = Math.max(6, (int) Math.ceil(dateSize * 0.30f));
            }
            return new Metrics(Math.round(totalW), (int) Math.ceil(contentH) + padTop + padBottom,
                    padX, padTop, padBottom, w, contentH, size, digitH, r.top, adv, 1f, dateSize);
        }

        if (s == STYLE_OUTLINE) {
            // Outline stroke extends outward by strokeW/2 on every side: reserve generous bleed padding.
            int padX = Math.max(6, (int) Math.ceil(totalW * 0.028f));
            float w = Math.max(12f, totalW - 2f * padX);
            Typeface tf = neumatic != null ? neumatic : sansCondensedBold();
            p.setTypeface(tf);
            float scaleX = 0.90f;
            float gap = w * 0.025f;
            float targetW = Math.max(8f, w - gap);
            float size = fitTextSize(p, "8888", targetW, scaleX, r);
            p.setTextScaleX(scaleX);
            p.setTextSize(size);
            allDigitBounds(p, r);
            float digitH = r.height() > 0 ? r.height() : size * 0.72f;
            float strokePad = Math.max(4f, digitH * 0.032f);
            float adv = p.measureText("88");
            float dateSize = w * 0.052f;
            float contentH = digitH;
            int padTop = (int) Math.ceil(strokePad);
            int padBottom = (int) Math.ceil(strokePad);
            if (showDate) {
                float dateGap = w * 0.022f;
                float dateH = measureDateHeight(dateSize);
                contentH = digitH + dateGap + dateH;
                padBottom = Math.max(padBottom, (int) Math.ceil(dateSize * 0.30f));
            }
            return new Metrics(Math.round(totalW), (int) Math.ceil(contentH) + padTop + padBottom,
                    padX, padTop, padBottom, w, contentH, size, digitH, r.top, adv, scaleX, dateSize);
        }

        // STYLE_POSTER: 3 stacked condensed lines ("05 36" / "SUNDAY" / "4/6")
        int padX = Math.max(6, (int) Math.ceil(totalW * 0.024f));
        float w = Math.max(12f, totalW - 2f * padX);
        Typeface tf = neumatic != null ? neumatic : sansCondensedBold();
        p.setTypeface(tf);
        float size = fitTextSize(p, showDate ? "SUNDAY" : "8888", w * 0.96f, 1f, r);
        p.setTextSize(size);
        allDigitBounds(p, r);
        float lineH = r.height() > 0 ? r.height() : size * 0.72f;
        float lineGap = lineH * 0.095f;
        float adv = p.measureText("88");
        float contentH = showDate ? lineH * 3f + lineGap * 2f : lineH;
        int padTop = Math.max(5, (int) Math.ceil(lineH * 0.035f));
        int padBottom = Math.max(6, (int) Math.ceil(lineH * 0.045f));
        return new Metrics(Math.round(totalW), (int) Math.ceil(contentH) + padTop + padBottom,
                padX, padTop, padBottom, w, contentH, size, lineH, r.top, adv, 1f, lineGap);
    }

    private static float measureDateHeight(float dateSize) {
        Paint dp = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        dp.setTypeface(sansMedium());
        dp.setTextSize(Math.max(5f, dateSize));
        Rect r = new Rect();
        dp.getTextBounds("12/3 Thursdaygjpy", 0, 17, r);
        return r.height() > 0 ? r.height() : dateSize * 1.25f;
    }

    private static float fitTextSize(Paint p, String sample, float targetWidth, float scaleX, Rect r) {
        p.setTextScaleX(scaleX);
        p.setTextSize(100f);
        float measured = p.measureText(sample);
        p.getTextBounds(sample, 0, sample.length(), r);
        float visual = Math.max(measured, r.width());
        if (visual <= 0.1f) return 100f;
        return 100f * (targetWidth / visual);
    }

    /** Exact sub-pixel vector ink bounds via glyph outlines (avoids quantized/zero LSB from getTextBounds on huge OTF fonts). */
    private static void vectorBounds(Paint p, String text, RectF out) {
        Paint.Style prev = p.getStyle();
        p.setStyle(Paint.Style.FILL);
        Path path = new Path();
        p.getTextPath(text, 0, text.length(), 0f, 0f, path);
        p.setStyle(prev);
        if (!path.isEmpty()) {
            path.computeBounds(out, true);
        } else {
            Rect r = new Rect();
            p.getTextBounds(text, 0, text.length(), r);
            out.set(r);
        }
    }

    /** Draws any of the 4 styles using each style's default outline configuration. */
    static void drawStyle(Canvas canvas, Paint source, int clockStyle, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, DateParts date, Typeface neumatic, Typeface heading) {
        drawStyle(canvas, source, clockStyle, m, left, top, hour, minute, showDate, date, neumatic, heading,
                false, clampStyle(clockStyle) == STYLE_OUTLINE);
    }

    /**
     * Draws any of the 4 HyperOS 3 Big Clock styles with outer bounding box top-left at {@code (left, top)},
     * supporting independent hollow outline toggles for hours ({@code outlineH}) and minutes ({@code outlineM}).
     * All ink stays strictly inside {@code [left + m.padX .. left + m.width - m.padX]} and
     * {@code [top + m.padTop .. top + m.height - m.padBottom]} so no edge ever clips.
     */
    static void drawStyle(Canvas canvas, Paint source, int clockStyle, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, DateParts date, Typeface neumatic, Typeface heading,
            boolean outlineH, boolean outlineM) {
        drawStyle(canvas, source, clockStyle, m, left, top, hour, minute, showDate, date, neumatic, heading,
                outlineH, outlineM, dimMinute, true, true, showDate);
    }

    static void drawStyle(Canvas canvas, Paint source, int clockStyle, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, DateParts date, Typeface neumatic, Typeface heading,
            boolean outlineH, boolean outlineM, boolean drawHours, boolean drawMinutes, boolean drawDate) {
        drawStyle(canvas, source, clockStyle, m, left, top, hour, minute, showDate, date, neumatic, heading,
                outlineH, outlineM, dimMinute, drawHours, drawMinutes, drawDate);
    }

    /**
     * Draws any of the 4 HyperOS 3 Big Clock styles with independent visibility masks for hours, minutes, and date.
     * Layout geometry is always computed from the full clock so split depth layers align to the exact sub-pixel.
     */
    static void drawStyle(Canvas canvas, Paint source, int clockStyle, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, DateParts date, Typeface neumatic, Typeface heading,
            boolean outlineH, boolean outlineM, boolean dimM, boolean drawHours, boolean drawMinutes, boolean drawDate) {
        drawStyle(canvas, null, source, clockStyle, m, left, top, hour, minute, showDate, date, neumatic,
                heading, outlineH, outlineM, dimM, drawHours, drawMinutes, drawDate);
    }

    static void drawStyle(Canvas canvas, RectF ink, Paint source, int clockStyle, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, DateParts date, Typeface neumatic, Typeface heading,
            boolean outlineH, boolean outlineM, boolean dimM, boolean drawHours, boolean drawMinutes, boolean drawDate) {
        drawStyle(canvas, ink, source, clockStyle, m, left, top, hour, minute, showDate, date, neumatic, heading,
                outlineH, outlineM, dimM, drawHours, drawMinutes, drawDate, null);
    }

    static void drawStyle(Canvas canvas, RectF ink, Paint source, int clockStyle, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, DateParts date, Typeface neumatic, Typeface heading,
            boolean outlineH, boolean outlineM, boolean dimM, boolean drawHours, boolean drawMinutes, boolean drawDate,
            Typeface dateFont) {
        drawStyle(canvas, ink, source, clockStyle, m, left, top, hour, minute, showDate, date, neumatic, heading,
                outlineH, outlineM, dimM, drawHours, drawMinutes, drawDate, dateFont, 1f);
    }

    static void drawStyle(Canvas canvas, RectF ink, Paint source, int clockStyle, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, DateParts date, Typeface neumatic, Typeface heading,
            boolean outlineH, boolean outlineM, boolean dimM, boolean drawHours, boolean drawMinutes, boolean drawDate,
            Typeface dateFont, float dateScaleY) {
        drawStyle(canvas, ink, source, clockStyle, m, left, top, hour, minute, showDate, date, neumatic, heading,
                outlineH, outlineM, dimM, drawHours, drawMinutes, drawDate, dateFont, dateScaleY, 0f);
    }

    /**
     * Draws any of the 4 HyperOS 3 Big Clock styles with smooth Lock Screen -> AOD morphing ({@code aodProgress} in
     * {@code 0..1}): solid digits smoothly hollow out into OLED-safe inner-aligned outlines, colors gently soften
     * toward monochrome AOD white, and the Stacked weekday capsule turns into a hollow outlined pill at constant 1:1 scale.
     */
    static void drawStyle(Canvas canvas, RectF ink, Paint source, int clockStyle, Metrics m, float left, float top,
            int hour, int minute, boolean showDate, DateParts date, Typeface neumatic, Typeface heading,
            boolean outlineH, boolean outlineM, boolean dimM, boolean drawHours, boolean drawMinutes, boolean drawDate,
            Typeface dateFont, float dateScaleY, float aodProgress) {
        if (!drawHours && !drawMinutes && !(drawDate && date != null)) return;
        float aod = Math.max(0f, Math.min(1f, aodProgress));
        int s = clampStyle(clockStyle);
        String hh = String.format(Locale.ROOT, "%02d", Math.max(0, hour % 100));
        String mm = String.format(Locale.ROOT, "%02d", Math.max(0, minute % 60));
        int baseAlpha = source.getAlpha();

        drawStyleInternal(canvas, ink, source, s, m, left, top, hh, mm, baseAlpha, date, neumatic, heading,
                outlineH, outlineM, dimM, drawHours, drawMinutes, drawDate, dateFont, dateScaleY, aod);
    }

    private static void drawStyleInternal(Canvas canvas, RectF ink, Paint source, int s, Metrics m, float left, float top,
            String hh, String mm, int baseAlpha, DateParts date, Typeface neumatic, Typeface heading,
            boolean outlineH, boolean outlineM, boolean dimM, boolean drawHours, boolean drawMinutes, boolean drawDate,
            Typeface dateFont, float dateScaleY, float aod) {
        float cLeft = left + m.padX;
        float cTop = top + m.padTop;
        float cW = m.contentWidth;

        Paint p = new Paint(source);
        p.clearShadowLayer();
        p.setAntiAlias(true);
        p.setSubpixelText(true);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextScaleX(m.textScaleX);
        p.setLetterSpacing(0f);
        p.setFakeBoldText(false);
        p.setUnderlineText(false);
        p.setStrikeThruText(false);
        p.setFontFeatureSettings(null);
        if (aod > 0.001f) {
            p.setColor(aodTintColor(source.getColor(), aod));
        }
        Rect r = new Rect();
        Rect r2 = new Rect();

        if (s == STYLE_STACKED) {
            Typeface tf = neumatic != null ? neumatic : sansCondensedBold();
            p.setTypeface(tf);
            p.setTextSize(m.digitSize);

            float rowH = m.digitInkH;
            float rowGap = m.extraParam;
            float strokeW = Math.max(1.25f, rowH * 0.015f);

            // Dead-center HH and MM horizontally across cW (matching HyperOS 3 where 17/33 align directly over
            // the centered fingerprint ring, while the date + weekday pill sit cleanly in the right margin).
            float centerX = cLeft + cW / 2f;
            p.getTextBounds(hh, 0, hh.length(), r);
            float base1 = cTop - m.digitInkTop;
            if (drawHours) {
                drawDigits(canvas, ink, p, hh, centerX - r.exactCenterX(), base1, baseAlpha, baseAlpha,
                        outlineH, strokeW, aod, AOD_BRIGHT_ALPHA);
            }

            p.getTextBounds(mm, 0, mm.length(), r2);
            float base2 = cTop + rowH + rowGap - m.digitInkTop;
            if (drawMinutes) {
                drawDigits(canvas, ink, p, mm, centerX - r2.exactCenterX(), base2, baseAlpha, baseAlpha,
                        outlineM, strokeW, aod, AOD_BRIGHT_ALPHA);
            }

            if (drawDate && date != null) {
                // Place vertical date + weekday pill tucked cleanly in the right margin next to the top of HH.
                float digitsRight = centerX + Math.max(m.pairAdvance, Math.max(r.width(), r2.width())) / 2f;
                float marginW = Math.max(6f, (cLeft + cW) - digitsRight);
                float sideW = Math.min(marginW * 0.88f, cW * 0.115f);
                sideW = Math.max(6f, sideW);
                float colCx = (cLeft + cW) - sideW * 0.55f;

                // Vertical upright date ("4", "/", "28") in crisp bold white at top-right
                Paint dp = new Paint(p);
                dp.setStyle(Paint.Style.FILL);
                dp.setTypeface(dateFont != null ? dateFont : sansCondensedBold());
                dp.setTextScaleX(1f);
                dp.setTextAlign(Paint.Align.CENTER);
                float dateAlphaMul = lerp(DATE_ALPHA, AOD_DATE_ALPHA, aod);
                dp.setAlpha(Math.round(baseAlpha * dateAlphaMul));
                float dSize = Math.max(6f, sideW * 0.56f);
                dp.setTextSize(dSize);
                String[] tokens = {date.month, "/", date.day};
                float cursorY = cTop + rowH * 0.005f;
                for (String tok : tokens) {
                    float tw = dp.measureText(tok);
                    float tokSize = tw > sideW && tw > 1f ? dSize * (sideW / tw) : dSize;
                    dp.setTextSize(tokSize);
                    dp.getTextBounds(tok, 0, tok.length(), r);
                    ClockGlyphs.text(canvas, ink, tok, colCx, cursorY - r.top, dp);
                    cursorY += (r.height() > 0 ? r.height() : tokSize * 0.72f) + dSize * 0.26f;
                }

                // Vertical capsule pill: solid with cutout weekday on lock screen -> hollow outlined pill with solid text in HyperOS 3 AOD.
                float pillW = sideW * 0.96f;
                float pillTop = cursorY + rowH * 0.025f;
                float pillH = Math.max(pillW * 1.75f, rowH * 0.19f);
                if (pillTop + pillH > cTop + rowH * 0.98f) {
                    pillH = Math.max(pillW * 1.3f, cTop + rowH * 0.98f - pillTop);
                }
                RectF pill = new RectF(colCx - pillW / 2f, pillTop, colCx + pillW / 2f, pillTop + pillH);
                if (canvas == null) {
                    ink.union(pill);
                    return;
                }
                String wd = date.weekdayShort;
                Typeface wdTf = dateFont != null && renderable(dateFont, wd) ? dateFont : sansCondensedBold();
                float wdSize = pillW * 0.58f;
                Paint wdMeasure = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
                wdMeasure.setTypeface(wdTf);
                wdMeasure.setTextAlign(Paint.Align.CENTER);
                wdMeasure.setTextSize(wdSize);
                float maxTextW = pillH - pillW * 0.45f;
                float measuredWd = wdMeasure.measureText(wd);
                if (measuredWd > maxTextW && maxTextW > 4f) {
                    wdSize *= (maxTextW / measuredWd);
                    wdMeasure.setTextSize(wdSize);
                }
                wdMeasure.getTextBounds(wd, 0, wd.length(), r);

                // Solid cutout pill (fades out cleanly as aod -> 1)
                if (aod < 0.98f) {
                    int solidAlpha = Math.round(baseAlpha * (1f - aod));
                    int saveLayer = canvas.saveLayer(pill.left - 2f, pill.top - 2f, pill.right + 2f, pill.bottom + 2f, null);
                    Paint pillPaint = new Paint(p);
                    pillPaint.setStyle(Paint.Style.FILL);
                    pillPaint.setAlpha(solidAlpha);
                    canvas.drawRoundRect(pill, pillW / 2f, pillW / 2f, pillPaint);

                    Paint cut = new Paint(wdMeasure);
                    cut.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
                    canvas.save();
                    canvas.rotate(90f, pill.centerX(), pill.centerY());
                    canvas.drawText(wd, pill.centerX(), pill.centerY() - r.exactCenterY(), cut);
                    canvas.restore();
                    canvas.restoreToCount(saveLayer);
                }

                // Hollow outlined AOD capsule + crisp rotated weekday text (fades in cleanly as aod -> 1)
                if (aod > 0.02f) {
                    int aodPillAlpha = Math.round(baseAlpha * AOD_DATE_ALPHA * aod);
                    Paint outlinePill = new Paint(p);
                    outlinePill.setStyle(Paint.Style.STROKE);
                    outlinePill.setStrokeWidth(Math.max(1.25f, pillW * 0.075f));
                    outlinePill.setAlpha(aodPillAlpha);
                    float inset = outlinePill.getStrokeWidth() / 2f;
                    RectF insetPill = new RectF(pill.left + inset, pill.top + inset,
                            pill.right - inset, pill.bottom - inset);
                    canvas.drawRoundRect(insetPill, insetPill.width() / 2f, insetPill.width() / 2f, outlinePill);

                    Paint aodWd = new Paint(wdMeasure);
                    aodWd.setColor(p.getColor());
                    aodWd.setAlpha(Math.round(baseAlpha * AOD_BRIGHT_ALPHA * aod));
                    canvas.save();
                    canvas.rotate(90f, pill.centerX(), pill.centerY());
                    canvas.drawText(wd, pill.centerX(), pill.centerY() - r.exactCenterY(), aodWd);
                    canvas.restore();
                }
            }
            return;
        }

        if (s == STYLE_TALL) {
            Typeface tf = heading != null ? heading : (neumatic != null ? neumatic : sansCondensedBold());
            p.setTypeface(tf);
            p.setTextSize(m.digitSize);

            // Use exact vector glyph bounds so large OTF sidebearings never shift digits or misalign the date.
            RectF vbH = new RectF(), vbM = new RectF();
            vectorBounds(p, hh, vbH);
            vectorBounds(p, mm, vbM);
            float hhAdv = p.measureText(hh);
            float actualInkW = (hhAdv + vbM.right) - vbH.left;
            if (actualInkW > cW && actualInkW > 1f) {
                p.setTextSize(m.digitSize * (cW / actualInkW));
                vectorBounds(p, hh, vbH);
                vectorBounds(p, mm, vbM);
                hhAdv = p.measureText(hh);
                actualInkW = (hhAdv + vbM.right) - vbH.left;
            }
            allDigitBounds(p, r2);
            float baseY = cTop - r2.top;
            float digitLeftEdge = cLeft + (cW - actualInkW) / 2f;
            float startX = digitLeftEdge - vbH.left;
            float strokeW = Math.max(1.25f, m.digitInkH * 0.0095f);

            // HH solid on lock screen -> crisp hollow outline in HyperOS 3 AOD
            if (drawHours) {
                drawDigits(canvas, ink, p, hh, startX, baseY, baseAlpha, baseAlpha, outlineH, strokeW,
                        aod, AOD_BRIGHT_ALPHA);
            }

            // MM dimmed fill on lock screen -> subtle dimmed hollow outline in HyperOS 3 AOD
            if (drawMinutes) {
                int mmAlpha = (outlineM || !dimM) ? baseAlpha : Math.round(baseAlpha * DIM_ALPHA);
                float mmAodMul = dimM ? AOD_DIM_ALPHA : AOD_BRIGHT_ALPHA;
                drawDigits(canvas, ink, p, mm, startX + hhAdv, baseY, mmAlpha, baseAlpha, outlineM, strokeW,
                        aod, mmAodMul);
            }

            if (drawDate && date != null) {
                float digitBottom = baseY + Math.max(vbH.bottom, vbM.bottom);
                drawBottomDate(canvas, ink, p, digitLeftEdge, digitBottom + cW * 0.022f * dateScaleY,
                        m.extraParam, date, baseAlpha, dateFont, dateScaleY, aod);
            }
            return;
        }

        if (s == STYLE_OUTLINE) {
            Typeface tf = neumatic != null ? neumatic : sansCondensedBold();
            p.setTypeface(tf);
            p.setTextSize(m.digitSize);

            float gap = cW * 0.025f;
            RectF vbH = new RectF(), vbM = new RectF();
            vectorBounds(p, hh, vbH);
            vectorBounds(p, mm, vbM);
            float hhAdv = p.measureText(hh);
            float actualInkW = (hhAdv + gap + vbM.right) - vbH.left;
            if (actualInkW > cW && actualInkW > 1f) {
                p.setTextSize(m.digitSize * ((cW - gap) / Math.max(1f, actualInkW - gap)));
                vectorBounds(p, hh, vbH);
                vectorBounds(p, mm, vbM);
                hhAdv = p.measureText(hh);
                actualInkW = (hhAdv + gap + vbM.right) - vbH.left;
            }
            allDigitBounds(p, r2);
            float baseY = cTop - r2.top;
            float digitLeftEdge = cLeft + (cW - actualInkW) / 2f;
            float startX = digitLeftEdge - vbH.left;
            float strokeW = Math.max(1.25f, m.digitInkH * 0.0155f);

            // HH hollows out in AOD to match MM (keeping HH slightly brighter than MM)
            if (drawHours) {
                drawDigits(canvas, ink, p, hh, startX, baseY, baseAlpha, baseAlpha, outlineH, strokeW,
                        aod, AOD_BRIGHT_ALPHA);
            }
            if (drawMinutes) {
                drawDigits(canvas, ink, p, mm, startX + hhAdv + gap, baseY, baseAlpha, baseAlpha, outlineM, strokeW,
                        aod, 0.62f);
            }

            if (drawDate && date != null) {
                float digitBottom = baseY + Math.max(vbH.bottom, vbM.bottom);
                drawBottomDate(canvas, ink, p, digitLeftEdge, digitBottom + cW * 0.022f,
                        m.extraParam, date, baseAlpha, dateFont, 1f, aod);
            }
            return;
        }

        // STYLE_POSTER: Line 1 "05 36" (HH solid + MM dimmed), Line 2 "THURSDAY", Line 3 "12/3"
        Typeface tf = neumatic != null ? neumatic : sansCondensedBold();
        p.setTypeface(tf);
        p.setTextSize(m.digitSize);
        float lineH = m.digitInkH;
        float lineGap = m.extraParam;
        float strokeW = Math.max(1.25f, lineH * 0.016f);

        // Line 1: HH + MM (both morph smoothly into OLED-safe outlines in HyperOS 3 AOD)
        p.getTextBounds(hh, 0, hh.length(), r);
        float base1 = cTop - m.digitInkTop;
        float x1 = cLeft - r.left;
        float hhAdv = p.measureText(hh);
        if (drawHours) {
            drawDigits(canvas, ink, p, hh, x1, base1, baseAlpha, baseAlpha, outlineH, strokeW,
                    aod, AOD_BRIGHT_ALPHA);
        }
        if (drawMinutes) {
            int mmAlpha = (outlineM || !dimM) ? baseAlpha : Math.round(baseAlpha * DIM_ALPHA);
            float mmAodMul = dimM ? AOD_DIM_ALPHA : AOD_BRIGHT_ALPHA;
            drawDigits(canvas, ink, p, mm, x1 + hhAdv + (outlineH || outlineM ? lineH * 0.04f : 0f), base1,
                    mmAlpha, baseAlpha, outlineM, strokeW, aod, mmAodMul);
        }
        p.setStyle(Paint.Style.FILL);

        if (drawDate && date != null) {
            // Line 2: WEEKDAY (NeumaticCompressed for Latin, sans-serif-condensed Bold fallback)
            String wd = date.weekdayUpper;
            Paint wp = new Paint(p);
            boolean useNeumatic = neumatic != null && canRenderAll(wp, wd);
            if (!useNeumatic) {
                wp.setTypeface(sansCondensedBold());
                wp.setTextScaleX(0.74f);
                wp.setTextSize(100f);
                wp.getTextBounds("A", 0, 1, r);
                float cap = r.height() > 0 ? r.height() : 72f;
                wp.setTextSize(100f * (lineH / cap));
            }
            wp.getTextBounds(wd, 0, wd.length(), r);
            float wdWidth = Math.max(wp.measureText(wd), r.width());
            if (wdWidth > cW && wdWidth > 1f) {
                float ratio = cW / wdWidth;
                if (ratio >= 0.72f) {
                    wp.setTextScaleX(wp.getTextScaleX() * ratio);
                } else {
                    wp.setTextScaleX(wp.getTextScaleX() * 0.72f);
                    wp.setTextSize(wp.getTextSize() * (ratio / 0.72f));
                }
            }
            wp.getTextBounds(wd, 0, wd.length(), r);
            float line2Top = cTop + lineH + lineGap;
            float base2 = line2Top + (lineH - r.height()) / 2f - r.top;
            drawDigits(canvas, ink, wp, wd, cLeft - r.left, base2, baseAlpha, baseAlpha,
                    false, strokeW, aod, AOD_POSTER_TEXT_ALPHA);

            // Line 3: M/d (always digits + '/', rendered in NeumaticCompressed!)
            String dStr = date.slashDate;
            p.getTextBounds(dStr, 0, dStr.length(), r);
            float base3 = cTop + 2f * (lineH + lineGap) - m.digitInkTop;
            drawDigits(canvas, ink, p, dStr, cLeft - r.left, base3, baseAlpha, baseAlpha,
                    false, strokeW, aod, AOD_POSTER_TEXT_ALPHA);
        }
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static int aodTintColor(int color, float aod) {
        float mix = 0.85f * aod;
        int r = Math.round(lerp(Color.red(color), Color.red(AOD_MONO_WHITE), mix));
        int g = Math.round(lerp(Color.green(color), Color.green(AOD_MONO_WHITE), mix));
        int b = Math.round(lerp(Color.blue(color), Color.blue(AOD_MONO_WHITE), mix));
        return Color.argb(Color.alpha(color), r, g, b);
    }

    private static void drawDigits(Canvas canvas, RectF ink, Paint p, String digits, float x, float baseline,
            int fillBaseAlpha, int fullAlpha, boolean outline, float strokeWidth, float aod, float aodAlphaMul) {
        if (canvas == null) {
            RectF glyphs = new RectF();
            vectorBounds(p, digits, glyphs);
            if (!glyphs.isEmpty()) {
                glyphs.offset(x, baseline);
                ink.union(glyphs);
            }
            return;
        }
        // Pure lock-screen solid fast path
        if (!outline && aod <= 0.001f) {
            p.setStyle(Paint.Style.FILL);
            p.setAlpha(fillBaseAlpha);
            canvas.drawText(digits, x, baseline, p);
            return;
        }
        // Cached simplified single-contour glyph path at local (0,0) for crisp, zero-jank 120Hz vector stroke.
        Path glyphPath = cachedGlyphPath(p, digits);
        // Solid-to-outline morph: fade solid fill out as aod -> 1 when digits were filled on lock screen.
        if (!outline && aod < 0.995f) {
            int fillAlpha = Math.round(fillBaseAlpha * (1f - aod));
            if (fillAlpha > 2) {
                p.setStyle(Paint.Style.FILL);
                p.setAlpha(fillAlpha);
                if (glyphPath != null && !glyphPath.isEmpty()) {
                    canvas.save();
                    canvas.translate(x, baseline);
                    canvas.drawPath(glyphPath, p);
                    canvas.restore();
                } else {
                    canvas.drawText(digits, x, baseline, p);
                }
            }
        }
        // Crisp inner-aligned stroke: full on lock screen when outlined, smoothly fades in on AOD otherwise.
        float targetStrokeAlpha = outline
                ? lerp(fillBaseAlpha * OUTLINE_ALPHA, fullAlpha * aodAlphaMul, aod)
                : fullAlpha * aodAlphaMul * aod;
        int strokeAlpha = Math.max(0, Math.min(255, Math.round(targetStrokeAlpha)));
        if (strokeAlpha <= 2) return;
        float effStroke = strokeWidth * lerp(1f, 0.85f, aod);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.MITER);
        p.setStrokeMiter(4f);
        p.setStrokeCap(Paint.Cap.SQUARE);
        p.setAlpha(strokeAlpha);
        if (glyphPath != null && !glyphPath.isEmpty()) {
            p.setStrokeWidth(effStroke * 2f);
            canvas.save();
            canvas.translate(x, baseline);
            canvas.clipPath(glyphPath);
            canvas.drawPath(glyphPath, p);
            canvas.restore();
        } else {
            p.setStrokeWidth(effStroke);
            canvas.drawText(digits, x, baseline, p);
        }
    }

    private static Path cachedGlyphPath(Paint p, String text) {
        Typeface tf = p.getTypeface();
        int tfId = System.identityHashCode(tf);
        int sizeQ = Math.round(p.getTextSize() * 4f);
        int scaleQ = Math.round(p.getTextScaleX() * 100f);
        String key = text + "|" + tfId + "|" + sizeQ + "|" + scaleQ;
        Path cached = GLYPH_PATH_CACHE.get(key);
        if (cached != null) return cached;

        p.setStyle(Paint.Style.FILL);
        Path glyphPath = new Path();
        p.getTextPath(text, 0, text.length(), 0f, 0f, glyphPath);
        if (!glyphPath.isEmpty()) {
            RectF bounds = new RectF();
            glyphPath.computeBounds(bounds, true);
            if (!bounds.isEmpty()) {
                Path frame = new Path();
                frame.addRect(bounds.left - 4f, bounds.top - 4f, bounds.right + 4f, bounds.bottom + 4f,
                        Path.Direction.CW);
                Path simplified = new Path();
                if (simplified.op(glyphPath, frame, Path.Op.INTERSECT) && !simplified.isEmpty()) {
                    glyphPath = simplified;
                }
            }
            GLYPH_PATH_CACHE.put(key, glyphPath);
        }
        return glyphPath;
    }

    private static boolean renderable(Typeface font, String text) {
        Paint p = new Paint();
        p.setTypeface(font);
        return canRenderAll(p, text);
    }

    private static void drawBottomDate(Canvas canvas, RectF ink, Paint source, float left, float top, float dateSize,
            DateParts date, int baseAlpha, Typeface dateFont, float scaleY, float aod) {
        Paint dp = new Paint(source);
        dp.clearShadowLayer();
        dp.setAntiAlias(true);
        dp.setSubpixelText(true);
        dp.setStyle(Paint.Style.FILL);
        dp.setTextAlign(Paint.Align.LEFT);
        dp.setTextScaleX(1f);
        dp.setLetterSpacing(0f);
        dp.setFakeBoldText(false);
        dp.setUnderlineText(false);
        dp.setStrikeThruText(false);
        dp.setFontFeatureSettings(null);

        dp.setTextSize(Math.max(5f, dateSize));
        dp.setAlpha(Math.round(baseAlpha * lerp(DATE_ALPHA, AOD_DATE_ALPHA, aod)));
        String line = date.slashDate + " " + date.weekdayFull;
        dp.setTypeface(dateFont != null && renderable(dateFont, line) ? dateFont : sansMedium());
        RectF vb = new RectF();
        vectorBounds(dp, line, vb);
        if (canvas != null) {
            int save = canvas.save();
            canvas.scale(1f, scaleY, left, top);
            canvas.drawText(line, left - vb.left, top - vb.top, dp);
            canvas.restoreToCount(save);
        } else if (!vb.isEmpty()) {
            ink.union(left, top, left + vb.width(), top + vb.height() * scaleY);
        }
    }
}
