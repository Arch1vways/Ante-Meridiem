package dev.antemeridiem;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.Layout;
import android.text.NoCopySpan;
import android.text.SpanWatcher;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.MetricAffectingSpan;
import android.util.Log;
import android.util.LruCache;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.TextView;
import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Drives smooth, jitter-free per-digit {@code HEGT} (1..1000) variation for One UI Adaptive clock fonts
 * ({@code samsung_adaptive_hozt} / {@code samsung_adaptive_vert}):
 * <ul>
 *   <li>Uses OriginOS's system cutout ({@code StaticWallpaperDOFView} / {@code LiveWallpaperDOFView}) when enabled;</li>
 *   <li>Otherwise segments the foreground subject directly from OriginOS's {@code TemplateWallpaperView} or
 *       {@link WallpaperManager} lock wallpaper (no Depth Effect toggle required);</li>
 *   <li>Smoothly returns digits to standard compact shape ({@code HEGT = 1}) on AOD transitions.</li>
 * </ul>
 */
final class AdaptiveClock {
    static final String KEY_HOZT = "samsung_adaptive_hozt";
    static final String KEY_VERT = "samsung_adaptive_vert";
    private static final String STYLE_ROOT = "com.vivo.systemuiplugin.keyguard.time.style.";
    private static final String[] STYLE_COMPONENTS = {
            "s1.S1TimeComponent",
            "s2.S2TimeComponent",
            "s3.S3TimeComponent",
            "s5.S5TimeComponent",
            "s6.S6TimeComponent",
            "s7.S7TimeComponent",
            "s8.S8TimeComponent",
            "s9.S9TimeComponent",
            "s10.S10TimeComponent",
            "s11.S11TimeComponent",
            "s12.S12TimeComponent",
    };
    private static final String STATIC_DOF_VIEW =
            "com.vivo.systemuiplugin.keyguard.wallpaper.template.StaticWallpaperDOFView";
    private static final String LIVE_DOF_VIEW =
            "com.vivo.systemuiplugin.keyguard.wallpaper.template.LiveWallpaperDOFView";
    private static final String TEMPLATE_WALLPAPER_VIEW =
            "com.vivo.systemuiplugin.keyguard.wallpaper.template.TemplateWallpaperView";
    private static final String AOD_REPO_IMPL =
            "com.vivo.systemuiplugin.keyguard.aod.data.KeyguardAodRepoImpl";
    private static final String TRANSITION_STATE =
            "com.vivo.systemuiplugin.keyguard.aod.data.TransitionState";
    private static final String AOD_INTERACTOR_IMPL =
            "com.vivo.systemuiplugin.keyguard.aod.interactor.IntegrationAodInteractorImpl";
    private static final String[] AOD_STATE_BINDERS = {
            "s1.S1StateViewBinder",
            "s2.S2StateViewBinder",
            "s3.S3StateViewBinder",
            "s5.S5StateViewBinder",
            "s6.S6StateViewBinder",
            "s7.S7StateViewBinder",
            "s8.S8StateViewBinder",
            "s9.S9StateViewBinder",
            "s10.S10StateViewBinder",
            "s11.S11StateViewBinder",
            "s12.S12StateViewBinder",
    };
    private static final String[] STATE_ANIMATORS = {
            "s1.S1StateAnimator",
            "s2.S2StateAnimator",
            "s3.S3StateAnimator",
            "s5.S5StateAnimator",
            "s6.S6StateAnimator",
            "s7.S7StateAnimator",
            "s8.S8StateAnimator",
            "s9.S9StateAnimator",
            "s10.S10StateAnimator",
            "s11.S11StateAnimator",
            "s12.S12StateAnimator",
    };
    private static final String TIME_COMPONENT = STYLE_ROOT + "TimeComponent";

    private static final int DEFAULT_WEIGHT = 400;
    private static final int MIN_HEGT = 1;
    private static final int MAX_HEGT = 1000;
    private static final int HEGT_STEP = 10;
    private static final float TARGET_DEADBAND = 24f;
    private static final float SMOOTH_SPEED = 8.5f;
    private static final float AOD_RETURN_SPEED = 10f;
    /** In our normalized adaptive font (scale=0.90), digit top is +0.72em and HEGT=1000 extends to -0.4455em. */
    private static final float DIGIT_ASCENT_EM = 0.72f;
    private static final float MAX_EXTRA_DESCENT_EM = 0.4455f;
    /** Normal clock fonts allocate ~0.24em descent below baseline (~20dp at stock 86dp, scale=0.97). */
    private static final float NORMAL_DESCENT_RATIO = 0.24f;
    private static final float STOCK_AOD_DATE_GAP_DP = 20f;
    /** NightPearl positions AOD date glyphs ~5dp below timeRealRect.bottom on its own. */
    private static final float NIGHTPEARL_BUILTIN_GAP_DP = 5f;
    private static final float DEFAULT_TOP_DATE_GAP_DP = 14f;
    private static final float MIN_TOP_DATE_GAP_DP = 8f, MAX_TOP_DATE_GAP_DP = 36f;
    private static final ThreadLocal<Object> AOD_RECT_COMPONENT = new ThreadLocal<>();
    private static final int CONTOUR_SAMPLES = 128;
    private static final int SEG_WIDTH = 96;
    private static final long WALLPAPER_RECHECK_MS = 2000L;
    private static final Pattern WGHT_RE = Pattern.compile("'wght'\\s+([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern HEGT_RE = Pattern.compile(",?\\s*'HEGT'\\s+[0-9]+(?:\\.[0-9]+)?");

    private static final Map<Typeface, Meta> ADAPTIVE_TYPEFACES =
            Collections.synchronizedMap(new WeakHashMap<Typeface, Meta>());
    private static final Map<Object, Meta> COMPONENT_META =
            Collections.synchronizedMap(new WeakHashMap<Object, Meta>());
    private static final Map<TextView, Meta> VIEW_META =
            Collections.synchronizedMap(new WeakHashMap<TextView, Meta>());
    private static final Map<TextView, AnimState> ANIM_STATES = new WeakHashMap<>();
    private static final Map<Bitmap, ContourData> DOF_CONTOURS =
            Collections.synchronizedMap(new WeakHashMap<Bitmap, ContourData>());
    private static final Map<Bitmap, ContourData> TEMPLATE_CONTOURS =
            Collections.synchronizedMap(new WeakHashMap<Bitmap, ContourData>());
    private static final Map<View, WeakReference<View>> DOF_VIEW_CACHE = new WeakHashMap<>();
    private static final Map<View, WeakReference<View>> TPL_VIEW_CACHE = new WeakHashMap<>();
    private static final WeakReference<View> NO_CACHED_VIEW = new WeakReference<>(null);
    private static volatile long lastDofMissMs, lastTplMissMs;
    private static final long VIEW_SCAN_COOLDOWN_MS = 1000L;
    private static final LruCache<String, Typeface> VARIANT_CACHE = new LruCache<>(256);

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AnteMeridiem-AdaptiveClock");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean active;
    static volatile boolean inAod;
    static volatile boolean goingToSleep;
    static volatile boolean inWakeTransition;
    static volatile long wakeTransitionStartMs;
    static volatile long lastAodEnterMs;
    private static volatile int cachedWallpaperId = Integer.MIN_VALUE;
    private static volatile long lastWallpaperCheckMs;
    private static volatile int wallpaperGeneration;
    private static volatile ContourData wallContour;
    private static volatile int wallContourGen = -1;
    private static volatile boolean wallScanRunning;
    private static volatile int templateScanHash;

    // Reflection caches for OriginOS DOF / Wallpaper / AOD classes
    private static volatile Field fStaticBitmap, fStaticLocation, fLiveBitmap;
    private static volatile Field fTplBitmap, fTplSrcRect, fTplDstRect;
    private static volatile Method mPairFirst, mPairSecond;
    private static volatile Object transitionCompanion;
    private static volatile Method mStateToStr;

    private AdaptiveClock() { }

    static final class Meta {
        final String fontId;
        final int weight;

        Meta(String fontId, int weight) {
            this.fontId = fontId;
            this.weight = weight > 0 ? weight : DEFAULT_WEIGHT;
        }
    }

    /** Precomputed, horizontally smoothed 1D top-of-object contour across [0..1] screen X -> [0..1] screen Y. */
    private static final class ContourData {
        final String source;
        final float[] topR; // length = CONTOUR_SAMPLES

        ContourData(String source, float[] topR) {
            this.source = source;
            this.topR = topR;
        }
    }

    /** Per-TextView animation & span state allowing in-place Typeface swaps without calling setText() on every frame. */
    private static final class AnimState {
        String text;
        String fontId;
        int weight;
        float[] currentHegt;
        float[] settledTarget;
        int[] renderedHegt;
        AdaptiveDigitSpan[] spans;
        long lastFrameNs;
        boolean unclipped;
        boolean animating;
    }

    /** Mutable-Typeface span: updating {@code typeface} + calling {@code invalidate()} avoids TextView relayout jitter. */
    private static final class AdaptiveDigitSpan extends MetricAffectingSpan {
        volatile Typeface typeface;

        AdaptiveDigitSpan(Typeface typeface) {
            this.typeface = typeface;
        }

        @Override public void updateDrawState(TextPaint tp) {
            Typeface tf = typeface;
            if (tf != null) tp.setTypeface(tf);
        }

        @Override public void updateMeasureState(TextPaint tp) {
            Typeface tf = typeface;
            if (tf != null) tp.setTypeface(tf);
        }
    }

    static boolean isActive() {
        return active;
    }

    /** Extra downward pixels beyond the unstretched baseline due to active {@code HEGT} spans on the last line. */
    static float extraStretchBottomPx(TextView clock) {
        if (clock == null) return 0f;
        AnimState state = ANIM_STATES.get(clock);
        if (state == null || state.renderedHegt == null) return 0f;
        int maxHegt = MIN_HEGT;
        Layout layout = clock.getLayout();
        int lastLineStart = 0;
        if (layout != null && layout.getLineCount() > 1) {
            lastLineStart = layout.getLineStart(layout.getLineCount() - 1);
        }
        for (int i = Math.max(0, lastLineStart); i < state.renderedHegt.length; i++) {
            if (state.renderedHegt[i] > maxHegt) maxHegt = state.renderedHegt[i];
        }
        if (maxHegt <= MIN_HEGT) return 0f;
        float frac = (maxHegt - MIN_HEGT) / (float) (MAX_HEGT - MIN_HEGT);
        return frac * MAX_EXTRA_DESCENT_EM * clock.getTextSize();
    }

    static boolean isAdaptiveId(String id) {
        if (id == null) return false;
        String bare = id.startsWith(FontSpec.ID_PREFIX) ? id.substring(FontSpec.ID_PREFIX.length()) : id;
        return KEY_HOZT.equals(bare) || KEY_VERT.equals(bare);
    }

    static String normalizeId(String id) {
        if (id == null) return null;
        return id.startsWith(FontSpec.ID_PREFIX) ? id : FontSpec.ID_PREFIX + id;
    }

    static void rememberTypeface(Typeface tf, String fontId, int weight) {
        if (tf == null || !isAdaptiveId(fontId)) return;
        ADAPTIVE_TYPEFACES.put(tf, new Meta(normalizeId(fontId), weight));
        active = true;
        ClockLayout.schedule();
    }

    static void rememberDerivedTypeface(Typeface base, Typeface derived, int weight) {
        if (base == null || derived == null) return;
        Meta m = ADAPTIVE_TYPEFACES.get(base);
        if (m == null) return;
        ADAPTIVE_TYPEFACES.put(derived, new Meta(m.fontId, weight > 0 ? weight : m.weight));
        active = true;
        ClockLayout.schedule();
    }

    static boolean isAdaptiveTypeface(Typeface tf) {
        return tf != null && ADAPTIVE_TYPEFACES.containsKey(tf);
    }

    static boolean isAdaptiveClockView(TextView tv) {
        return metaFor(tv) != null;
    }

    /** Hooks OriginOS TimeComponent subclasses and AOD transition state. */
    static void install(ClassLoader loader) {
        for (String name : STYLE_COMPONENTS) {
            try {
                Class<?> type = Class.forName(STYLE_ROOT + name, false, loader);
                HookEntry.interceptMethods(type, "updateFont", chain -> {
                    Object result = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        List<Object> args = chain.getArgs();
                        if (!args.isEmpty() && args.get(0) != null) {
                            Object font = args.get(0);
                            Object idObj = font.getClass().getMethod("getFontId").invoke(font);
                            String id = idObj instanceof String ? (String) idObj : null;
                            int w = DEFAULT_WEIGHT;
                            try {
                                Object wObj = font.getClass().getMethod("getFontWeight").invoke(font);
                                if (wObj instanceof Integer && (Integer) wObj > 0) w = (Integer) wObj;
                            } catch (Throwable ignored) { }
                            if (isAdaptiveId(id)) {
                                COMPONENT_META.put(self, new Meta(normalizeId(id), w));
                                active = true;
                                Log.i(HookEntry.TAG, "AdaptiveClock selected " + id + " w=" + w + " on " + type.getSimpleName());
                            } else {
                                COMPONENT_META.remove(self);
                            }
                            ClockLayout.component(self);
                            ClockLayout.schedule();
                        }
                    } catch (Throwable t) {
                        HookEntry.log("AdaptiveClock updateFont", t);
                    }
                    return result;
                });
            } catch (Throwable ignored) { }
        }
        hookAodTransitions(loader);
    }

    /** Freezes widget positions on frame 0 of power-button sleep, before OriginOS animates clock/widgets. */
    static void onGoingToSleep() {
        goingToSleep = true;
        inWakeTransition = false;
        lastAodEnterMs = SystemClock.uptimeMillis();
    }

    /** Marks the start of AOD -> Keyguard wake transition so widgets stay frozen until animations settle. */
    static void onWakeTransitionStarted() {
        goingToSleep = false;
        inWakeTransition = true;
        wakeTransitionStartMs = SystemClock.uptimeMillis();
    }

    /** True while widget positions should stay frozen (sleep, AOD, or AOD -> Keyguard wake animation). */
    static boolean isWidgetPushFrozen(View decorRoot) {
        if (isInAodMode(decorRoot)) return true;
        if (inWakeTransition) {
            if (SystemClock.uptimeMillis() - wakeTransitionStartMs < 700L) return true;
            inWakeTransition = false;
        }
        return false;
    }

    private static void hookAodTransitions(ClassLoader loader) {
        try {
            Class<?> repo = Class.forName(AOD_REPO_IMPL, false, loader);
            Class<?> ts = Class.forName(TRANSITION_STATE, false, loader);
            // OriginOS 6: TransitionState.Companion.stateToStr(int)
            // OriginOS 7 (R8): static TransitionState$Companion.stateToStr(int)
            Object comp = null;
            Method toStr = null;
            try {
                Field compField = ts.getDeclaredField("Companion");
                compField.setAccessible(true);
                comp = compField.get(null);
                if (comp != null) toStr = comp.getClass().getMethod("stateToStr", int.class);
            } catch (Throwable ignored) { }
            if (toStr == null) {
                try {
                    Class<?> compCls = Class.forName(TRANSITION_STATE + "$Companion", false, loader);
                    Method staticToStr = compCls.getMethod("stateToStr", int.class);
                    if (Modifier.isStatic(staticToStr.getModifiers())) toStr = staticToStr;
                } catch (Throwable ignored) { }
            }
            transitionCompanion = comp;
            mStateToStr = toStr;

            // OriginOS 7: KeyguardAodRepoImpl.currentTransitionState
            Field curStateField = null;
            Method mToAod = null, mToLauncherAod = null, mToKeyguard = null,
                    mInKeyguard = null, mInAodToKg = null, mInLauncherBack = null;
            try {
                curStateField = repo.getDeclaredField("currentTransitionState");
                curStateField.setAccessible(true);
            } catch (Throwable ignored) { }
            try { mToAod = ts.getMethod("isTransitionToAod"); } catch (Throwable ignored) { }
            try { mToLauncherAod = ts.getMethod("inTransitionLauncherKeyguardToAod"); } catch (Throwable ignored) { }
            try { mToKeyguard = ts.getMethod("isTransitionToKeyguard"); } catch (Throwable ignored) { }
            try { mInKeyguard = ts.getMethod("inKeyguard"); } catch (Throwable ignored) { }
            try { mInAodToKg = ts.getMethod("inAodToKeyguard"); } catch (Throwable ignored) { }
            try { mInLauncherBack = ts.getMethod("inLauncherKeyguardAodBack"); } catch (Throwable ignored) { }
            final Field fCurState = curStateField;
            final Method fToAod = mToAod, fToLauncherAod = mToLauncherAod, fToKeyguard = mToKeyguard,
                    fInKeyguard = mInKeyguard, fInAodToKg = mInAodToKg, fInLauncherBack = mInLauncherBack;

            io.github.libxposed.api.XposedInterface.Hooker aodHook = chain -> {
                Object res = chain.proceed();
                try {
                    Boolean next = null;
                    boolean nextWakeAnim = false;
                    String label = null;
                    List<Object> args = chain.getArgs();
                    if (mStateToStr != null
                            && (transitionCompanion != null || Modifier.isStatic(mStateToStr.getModifiers()))
                            && !args.isEmpty() && args.get(0) instanceof Integer) {
                        Object sObj = mStateToStr.invoke(transitionCompanion, args.get(0));
                        String s = sObj instanceof String ? ((String) sObj).toLowerCase(Locale.ROOT) : "";
                        label = s;
                        if (s.equals("aod") || s.equals("keyguard_to_aod") || s.endsWith("_to_aod")
                                || (s.contains("launcher") && s.endsWith("_aod"))) {
                            next = Boolean.TRUE;
                        } else if (s.equals("aod_to_keyguard") || s.contains("to_keyguard") || s.endsWith("_back")) {
                            next = Boolean.FALSE;
                            nextWakeAnim = true;
                        } else if (s.equals("keyguard") || s.equals("no_keyguard")
                                || s.equals("hidden") || s.endsWith("_ready")) {
                            next = Boolean.FALSE;
                        }
                    } else {
                        Object stateObj = (fCurState != null && chain.getThisObject() != null)
                                ? fCurState.get(chain.getThisObject()) : null;
                        if (stateObj != null) {
                            if ((fToAod != null && Boolean.TRUE.equals(fToAod.invoke(stateObj)))
                                    || (fToLauncherAod != null && Boolean.TRUE.equals(fToLauncherAod.invoke(stateObj)))) {
                                next = Boolean.TRUE;
                                label = "os7_to_aod";
                            } else if ((fToKeyguard != null && Boolean.TRUE.equals(fToKeyguard.invoke(stateObj)))
                                    || (fInAodToKg != null && Boolean.TRUE.equals(fInAodToKg.invoke(stateObj)))
                                    || (fInLauncherBack != null && Boolean.TRUE.equals(fInLauncherBack.invoke(stateObj)))) {
                                next = Boolean.FALSE;
                                nextWakeAnim = true;
                                label = "os7_to_keyguard";
                            } else if (fInKeyguard != null && Boolean.TRUE.equals(fInKeyguard.invoke(stateObj))) {
                                next = Boolean.FALSE;
                                label = "os7_keyguard";
                            }
                        }
                        if (next == null && !args.isEmpty() && args.get(0) instanceof Integer) {
                            int st = (Integer) args.get(0);
                            next = resolveOs7AodState(st);
                            nextWakeAnim = (st == 4 || st == 7);
                            label = "os7_state_" + st;
                        }
                    }
                    boolean prevWake = inWakeTransition;
                    if (Boolean.FALSE.equals(next)) {
                        goingToSleep = false;
                        inWakeTransition = nextWakeAnim;
                        if (nextWakeAnim) wakeTransitionStartMs = SystemClock.uptimeMillis();
                    } else if (Boolean.TRUE.equals(next)) {
                        inWakeTransition = false;
                    }
                    if (next != null && next != inAod) {
                        inAod = next;
                        if (inAod) lastAodEnterMs = SystemClock.uptimeMillis();
                        Log.i(HookEntry.TAG, "AdaptiveClock AOD state=" + label + " -> inAod=" + inAod);
                        HyperBigClockHook.onAodChanged(inAod);
                        ClockLayout.schedule();
                        AnalogClock.invalidateTrackedClocks();
                        nudgeClocksOnMain();
                    } else if (prevWake && !inWakeTransition) {
                        ClockLayout.schedule();
                    }
                } catch (Throwable ignored) { }
                return res;
            };
            HookEntry.interceptMethods(repo, "updateState", aodHook);
            try { HookEntry.interceptMethods(repo, "updateStateDirect", aodHook); } catch (Throwable ignored) { }
        } catch (Throwable ignored) { }
        try {
            Class<?> tc = Class.forName(TIME_COMPONENT, false, loader);
            HookEntry.interceptMethods(tc, "onStartedGoingToSleep", chain -> {
                try { onGoingToSleep(); } catch (Throwable ignored) { }
                return chain.proceed();
            });
            try {
                HookEntry.interceptMethods(tc, "onStartedWakingUp", chain -> {
                    if (inAod || goingToSleep) onWakeTransitionStarted();
                    else goingToSleep = false;
                    return chain.proceed();
                });
            } catch (Throwable ignored) { }
        } catch (Throwable ignored) { }
        hookAodRectTrimmer(loader);
    }

    /** OriginOS 7 {@code TransitionState.newState}: 1=AOD, 2=Keyguard, 3=Keyguard->AOD, 4=AOD->Keyguard, 5=LauncherReady, 6=Launcher->AOD, 7=LauncherBack. */
    static Boolean resolveOs7AodState(int state) {
        if (state == 1 || state == 3 || state == 6) return Boolean.TRUE;
        if (state == 2 || state == 4 || state == 5 || state == 7 || state == 0) return Boolean.FALSE;
        return null;
    }

    /**
     * Returns true when HyperOS Big Clock is active on an awake, settled Keyguard so OriginOS 7's
     * {@code S*StateAnimator} skips notification-avoid / full-shade clock animations (translate, scale,
     * deform, alpha, ytde) while keeping AOD/sleep/wake, music expand, and widget animations intact.
     */
    static boolean shouldSuppressBigClockNotificationAnim(Object animator) {
        if (!HyperBigClock.enabled) return false;
        if (inAod || goingToSleep || inWakeTransition || HyperBigClock.isAodAnimating()) return false;
        if (animator == null) return true;
        Object musicAnim = readField(animator, "isMusicExpandOrCloseAnim");
        if (Boolean.TRUE.equals(musicAnim)) return false;
        Object ts = readField(animator, "transitionState");
        if (ts != null) {
            try {
                Method inKg = ts.getClass().getMethod("inKeyguard");
                if (Boolean.FALSE.equals(inKg.invoke(ts))) return false;
            } catch (Throwable ignored) { }
        }
        return true;
    }

    /**
     * Trims the bottom padding of the AOD clock bounding rect reported by single-block widget styles
     * (S1/S2/S3/S5/S6/...) when an adaptive clock font is selected. Because adaptive fonts declare yMin = -0.45em
     * for lockscreen HEGT stretching, Android's includeFontPadding allocates ~0.45em of empty bottom
     * padding below digits that sit on the baseline in AOD (HEGT=1), pushing AOD date too low.
     */
    private static void hookAodRectTrimmer(ClassLoader loader) {
        try {
            io.github.libxposed.api.XposedInterface.Hooker binderHook = chain -> {
                List<Object> args = chain.getArgs();
                Object comp = args.isEmpty() ? null : args.get(0);
                Object prev = AOD_RECT_COMPONENT.get();
                AOD_RECT_COMPONENT.set(comp);
                try {
                    return chain.proceed();
                } finally {
                    if (prev == null) AOD_RECT_COMPONENT.remove();
                    else AOD_RECT_COMPONENT.set(prev);
                }
            };
            for (String rel : AOD_STATE_BINDERS) {
                try {
                    Class<?> binder = Class.forName(STYLE_ROOT + rel, false, loader);
                    for (Method m : binder.getDeclaredMethods()) {
                        String name = m.getName();
                        if (Modifier.isAbstract(m.getModifiers())) continue;
                        if (!(name.startsWith("updateAodPosition")
                                || name.startsWith("updateOS6TimeRealRect")
                                || name.startsWith("updateOS7TimeRealRect"))) continue;
                        Class<?>[] params = m.getParameterTypes();
                        if (params.length == 2 && (params[1] == boolean.class || params[1] == Boolean.class)) {
                            HookEntry.intercept(m, binderHook);
                        }
                    }
                } catch (Throwable ignored) { }
            }

            Class<?> interactorCls = Class.forName(AOD_INTERACTOR_IMPL, false, loader);
            io.github.libxposed.api.XposedInterface.Hooker rectHook = chain -> {
                try {
                    List<Object> args = chain.getArgs();
                    if (!args.isEmpty() && args.get(0) instanceof Rect) {
                        Rect trimmed = trimAodTimeRect((Rect) args.get(0), AOD_RECT_COMPONENT.get());
                        if (trimmed != null) {
                            Object[] next = args.toArray();
                            next[0] = trimmed;
                            return chain.proceed(next);
                        }
                    }
                } catch (Throwable t) {
                    HookEntry.log("trim AOD time rect", t);
                }
                return chain.proceed();
            };
            // OriginOS 6 uses updateOS6TimeRealRect, OriginOS 7 uses updateOS7TimeRealRect + getAodPositionRect + calculateToRect
            for (String methodName : new String[]{"updateOS6TimeRealRect", "updateOS7TimeRealRect"}) {
                try {
                    HookEntry.interceptMethods(interactorCls, methodName, rectHook);
                } catch (Throwable ignored) { }
            }
            io.github.libxposed.api.XposedInterface.Hooker aodPosHook = chain -> {
                Object res = chain.proceed();
                try {
                    if (res instanceof Rect) {
                        Rect adjusted = adjustAodPositionRect((Rect) res, chain.getThisObject());
                        if (adjusted != null) return adjusted;
                    }
                } catch (Throwable t) {
                    HookEntry.log("adjust AOD position rect", t);
                }
                return res;
            };
            for (String rel : STYLE_COMPONENTS) {
                try {
                    Class<?> compCls = Class.forName(STYLE_ROOT + rel, false, loader);
                    HookEntry.interceptMethods(compCls, "getAodPositionRect", aodPosHook);
                } catch (Throwable ignored) { }
            }
            io.github.libxposed.api.XposedInterface.Hooker toRectHook = chain -> {
                Object res = chain.proceed();
                try {
                    List<Object> args = chain.getArgs();
                    if (args.size() >= 2 && args.get(1) instanceof Rect) {
                        adjustAodToRect((Rect) args.get(1), chain.getThisObject());
                    }
                } catch (Throwable t) {
                    HookEntry.log("adjust AOD toRect", t);
                }
                return res;
            };
            io.github.libxposed.api.XposedInterface.Hooker bigClockNoNotifHook = chain -> {
                try {
                    if (shouldSuppressBigClockNotificationAnim(chain.getThisObject())) {
                        return null;
                    }
                } catch (Throwable ignored) { }
                return chain.proceed();
            };
            String[] notifAnimMethods = {
                    "handleTranslateProgress",
                    "handleAlphaProgress",
                    "handleDeformProgress",
                    "handleFullShadeAnimProgress",
                    "onFitYtdeByProgress",
            };
            for (String rel : STATE_ANIMATORS) {
                try {
                    Class<?> animCls = Class.forName(STYLE_ROOT + rel, false, loader);
                    HookEntry.interceptMethods(animCls, "calculateToRect", toRectHook);
                    for (String mName : notifAnimMethods) {
                        try {
                            HookEntry.interceptMethods(animCls, mName, bigClockNoNotifHook);
                        } catch (Throwable ignored) { }
                    }
                } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            HookEntry.log("hook AOD rect trimmer", t);
        }
    }

    /**
     * Adjusts the screen-space AOD clock rect returned by OriginOS 7's {@code S*TimeComponent.getAodPositionRect()}.
     * Stock OriginOS 7 measures the hidden stock string with {@code Paint.getTextBounds()} and centers it inside
     * {@code hourView}, which places the AOD date behind Analog/BigClock/CompactClock spans and misaligns adaptive fonts.
     */
    static Rect adjustAodPositionRect(Rect stock, Object component) {
        if (stock == null || component == null) return null;
        TextView hourView = resolveHourView(component);
        if (hourView == null || hourView.getWidth() <= 0 || hourView.getHeight() <= 0) return null;
        if (!needsOs7AodRectAdjustment(component, hourView)) return null;

        RectF localInk = new RectF();
        if (!computeAodLocalInkBox(component, hourView, localInk, false)) return null;

        int[] loc = new int[2];
        hourView.getLocationOnScreen(loc);
        float sx = viewScreenScaleX(hourView);
        float sy = viewScreenScaleY(hourView);

        int left = Math.round(loc[0] + localInk.left * sx);
        int top = Math.round(loc[1] + localInk.top * sy);
        int right = Math.round(loc[0] + localInk.right * sx);
        int bottom = Math.round(loc[1] + localInk.bottom * sy);
        if (right <= left || bottom <= top) return null;
        stock.set(left, top, right, bottom);
        return stock;
    }

    /**
     * Adjusts {@code toRect} computed by OriginOS 7's {@code S*StateAnimator.calculateToRect(fromRect, toRect)}
     * so the destination AOD clock rect keeps matching our rendered clock bounds as sleep transitions from 0 to 1.
     */
    static boolean adjustAodToRect(Rect toRect, Object animator) {
        if (toRect == null || animator == null) return false;
        Object component = readField(animator, "timeComponent");
        if (component == null) return false;
        TextView hourView = resolveHourView(component);
        if (hourView == null || hourView.getWidth() <= 0 || hourView.getHeight() <= 0) return false;
        if (!needsOs7AodRectAdjustment(component, hourView)) return false;

        RectF localInk = new RectF();
        if (!computeAodLocalInkBox(component, hourView, localInk, true)) return false;

        HyperBigClockHook.BigClockSpan bigSpan = getBigClockSpan(hourView);
        if (bigSpan != null) {
            View host = ClockLayout.keyguardHost(hourView, hourView.getRootView());
            if (host != null && host.getWidth() > 0 && host.getHeight() > 0) {
                int[] hostLoc = new int[2];
                host.getLocationOnScreen(hostLoc);
                float inkW = localInk.width();
                float inkH = localInk.height();
                float aodTop = HyperBigClock.aodCenterTopInHost(host.getHeight(), Math.round(inkH));
                int left = Math.round(hostLoc[0] + (host.getWidth() - inkW) / 2f);
                int top = Math.round(hostLoc[1] + aodTop);
                int right = Math.round(hostLoc[0] + (host.getWidth() + inkW) / 2f);
                int bottom = Math.round(hostLoc[1] + aodTop + inkH);
                if (right > left && bottom > top) {
                    toRect.set(left, top, right, bottom);
                    return true;
                }
            }
        }

        if (getCompactClockSpan(hourView) != null) {
            int[] loc = new int[2];
            hourView.getLocationOnScreen(loc);
            float sx = viewScreenScaleX(hourView);
            float sy = viewScreenScaleY(hourView);
            int left = Math.round(loc[0] + localInk.left * sx);
            int top = Math.round(loc[1] + localInk.top * sy);
            int right = Math.round(loc[0] + localInk.right * sx);
            int bottom = Math.round(loc[1] + localInk.bottom * sy);
            if (right > left && bottom > top) {
                toRect.set(left, top, right, bottom);
                return true;
            }
        }

        View timeView = invokeViewGetter(component, "getTimeView");
        if (timeView == null) {
            Object tvObj = readField(component, "timeView");
            if (tvObj instanceof View) timeView = (View) tvObj;
        }
        Object targetConfig = readField(animator, "targetConfig");
        Object timeConfig = targetConfig != null ? readField(targetConfig, "timeConfig") : null;
        float toScale = readFloatField(timeConfig, "toScaleX", Float.NaN);
        float toTx = readFloatField(timeConfig, "toTranslationX", Float.NaN);
        float toTy = readFloatField(timeConfig, "toTranslationY", Float.NaN);
        if (Float.isNaN(toScale) || toScale <= 0f) {
            toScale = invokeFloatGetter(component, "getAodScaleFactor", 0.97f);
            if (toScale <= 0f) toScale = 0.97f;
        }

        float hourEndX;
        float hourEndY;
        if (timeView != null && !Float.isNaN(toTx) && !Float.isNaN(toTy)) {
            float pivotX = timeView.getPivotX();
            float pivotY = timeView.getPivotY();
            float hourLeftInTime = offsetLeftInAncestor(hourView, timeView);
            float hourTopInTime = offsetTopInAncestor(hourView, timeView);
            float parentOffX = 0f, parentOffY = 0f;
            if (timeView.getParent() instanceof View) {
                int[] pLoc = new int[2];
                ((View) timeView.getParent()).getLocationOnScreen(pLoc);
                parentOffX = pLoc[0];
                parentOffY = pLoc[1];
            }
            hourEndX = parentOffX + (hourLeftInTime - pivotX) * toScale + (timeView.getLeft() + toTx + pivotX);
            hourEndY = parentOffY + (hourTopInTime - pivotY) * toScale + (timeView.getTop() + toTy + pivotY);
        } else if (!toRect.isEmpty()) {
            hourEndX = (toRect.left + toRect.right) / 2f - (hourView.getWidth() / 2f) * toScale;
            hourEndY = (toRect.top + toRect.bottom) / 2f - (hourView.getHeight() / 2f) * toScale;
        } else {
            return false;
        }

        int left = Math.round(hourEndX + localInk.left * toScale);
        int top = Math.round(hourEndY + localInk.top * toScale);
        int right = Math.round(hourEndX + localInk.right * toScale);
        int bottom = Math.round(hourEndY + localInk.bottom * toScale);
        if (right <= left || bottom <= top) return false;
        toRect.set(left, top, right, bottom);
        return true;
    }

    private static TextView resolveHourView(Object component) {
        TextView hourView = AnalogClock.primaryView(component, false);
        if (hourView != null) return hourView;
        hourView = invokeTextViewGetter(component, "getHourView");
        if (hourView != null) return hourView;
        hourView = invokeTextViewGetter(component, "getHourTextView");
        if (hourView != null) return hourView;
        return invokeTextViewGetter(component, "getMHourTextView");
    }

    private static boolean needsOs7AodRectAdjustment(Object component, TextView hourView) {
        return hasDialSpan(hourView)
                || getBigClockSpan(hourView) != null
                || getCompactClockSpan(hourView) != null
                || ClockLayout.digitalScale != ClockLayout.DEFAULT_DIGITAL_SCALE
                || isComponentAdaptive(component, hourView)
                || extraStretchBottomPx(hourView) > 0.5f;
    }

    private static boolean computeAodLocalInkBox(Object component, TextView hourView, RectF out, boolean forAodEnd) {
        if (getBigClockSpan(hourView) != null || getCompactClockSpan(hourView) != null) {
            if (ClockLayout.fullscreenWidgetInkBox(hourView, out) && !out.isEmpty()) return true;
        }
        if (!ClockLayout.clockInkBox(hourView, out) || out.isEmpty()) return false;
        if (forAodEnd && !hasDialSpan(hourView) && getBigClockSpan(hourView) == null
                && getCompactClockSpan(hourView) == null) {
            float extra = extraStretchBottomPx(hourView);
            if (extra > 0f && out.bottom - extra > out.top) {
                out.bottom -= extra;
            }
        }
        if (!hasDialSpan(hourView) && getBigClockSpan(hourView) == null && getCompactClockSpan(hourView) == null) {
            TextView minuteView = AnalogClock.minuteView(component, false);
            if (minuteView == null) minuteView = invokeTextViewGetter(component, "getMinuteView");
            if (minuteView != null && minuteView != hourView
                    && minuteView.getVisibility() == View.VISIBLE
                    && minuteView.getWidth() > 0 && minuteView.getHeight() > 0
                    && !hasBlankSpan(minuteView)) {
                RectF minInk = new RectF();
                if (ClockLayout.clockInkBox(minuteView, minInk) && !minInk.isEmpty()) {
                    if (forAodEnd) {
                        float minExtra = extraStretchBottomPx(minuteView);
                        if (minExtra > 0f && minInk.bottom - minExtra > minInk.top) {
                            minInk.bottom -= minExtra;
                        }
                    }
                    minInk.offset(minuteView.getLeft() - hourView.getLeft(),
                            minuteView.getTop() - hourView.getTop());
                    out.union(minInk);
                }
            }
        }
        return out.width() > 0f && out.height() > 0f;
    }

    private static float viewScreenScaleX(View v) {
        float s = 1f;
        for (View cur = v; cur != null; ) {
            float sx = cur.getScaleX();
            if (sx > 0f) s *= sx;
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return s > 0f ? s : 1f;
    }

    private static float viewScreenScaleY(View v) {
        float s = 1f;
        for (View cur = v; cur != null; ) {
            float sy = cur.getScaleY();
            if (sy > 0f) s *= sy;
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return s > 0f ? s : 1f;
    }

    private static float offsetLeftInAncestor(View child, View ancestor) {
        float x = 0f;
        for (View cur = child; cur != null && cur != ancestor; ) {
            x += cur.getLeft();
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return x;
    }

    private static float offsetTopInAncestor(View child, View ancestor) {
        float y = 0f;
        for (View cur = child; cur != null && cur != ancestor; ) {
            y += cur.getTop();
            ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return y;
    }

    private static Object readField(Object target, String name) {
        if (target == null) return null;
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static float readFloatField(Object target, String name, float fallback) {
        Object v = readField(target, name);
        return v instanceof Number ? ((Number) v).floatValue() : fallback;
    }

    private static View invokeViewGetter(Object target, String name) {
        try {
            Object v = target.getClass().getMethod(name).invoke(target);
            return v instanceof View ? (View) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Rect trimAodTimeRect(Rect rect, Object component) {
        if (rect == null || component == null || rect.height() <= 0) return null;
        TextView hourView = invokeTextViewGetter(component, "getHourView");
        if (hourView == null) hourView = AnalogClock.primaryView(component, false);
        if (hourView == null || hourView.getHeight() <= 0) return null;
        TextView minuteView = invokeTextViewGetter(component, "getMinuteView");
        if (minuteView == null) minuteView = AnalogClock.minuteView(component, false);

        float aodScale = invokeFloatGetter(component, "getAodScaleFactor", 0.97f);
        if (aodScale <= 0f) aodScale = 0.97f;
        float density = hourView.getResources().getDisplayMetrics().density;

        if (hasDialSpan(hourView)) {
            AnalogClock.DialSpan dial = getDialSpan(hourView);
            float dialBottom = dialBottomInView(hourView);
            if (dialBottom <= 0f) dialBottom = hourView.getHeight();
            float dialTop = dial != null ? Math.max(0f, dialBottom - dial.size) : 0f;
            float topGapPx = measureTopDateGapPx(component, hourView, dialTop, density);
            float extraBelowPx = Math.max(0f, topGapPx * aodScale - NIGHTPEARL_BUILTIN_GAP_DP * density);
            int targetBottom = Math.round(rect.top + dialBottom * aodScale + extraBelowPx);
            if (targetBottom <= rect.top || targetBottom == rect.bottom) return null;
            return new Rect(rect.left, rect.top, rect.right, targetBottom);
        }

        HyperBigClockHook.BigClockSpan bigSpan = getBigClockSpan(hourView);
        if (bigSpan != null) {
            float bigBottom = dialBottomInView(hourView);
            if (bigBottom <= 0f) bigBottom = hourView.getHeight();
            int targetBottom = Math.round(rect.top + (bigBottom + hourView.getTranslationY()) * aodScale);
            if (targetBottom <= rect.top || targetBottom == rect.bottom) return null;
            return new Rect(rect.left, rect.top, rect.right, targetBottom);
        }

        boolean stackedMinute = minuteView != null
                && minuteView.getVisibility() == View.VISIBLE
                && minuteView.getHeight() > 0
                && minuteView.getTop() >= hourView.getTop()
                && !hasBlankSpan(minuteView);
        float blockHeight = stackedMinute
                ? (minuteView.getBottom() - hourView.getTop())
                : hourView.getHeight();
        if (blockHeight <= 0f) return null;
        // Reject only if the reported rect is unexpectedly smaller than the clock block itself;
        // S3 includes infoView/widgets inside timeView, making rect.height()/aodScale larger than blockHeight.
        if ((rect.height() / aodScale) + 16f < blockHeight) return null;

        TextView bottomView = stackedMinute ? minuteView : hourView;
        float inkBottom = inkBottomInView(bottomView);
        if (inkBottom > 0f) {
            float inkTopInHour = inkTopInView(hourView);
            float bottomOffsetInBlock = stackedMinute
                    ? (minuteView.getTop() - hourView.getTop()) + inkBottom
                    : inkBottom;
            if (bottomOffsetInBlock > 0f) {
                float topGapPx = measureTopDateGapPx(component, hourView, Math.max(0f, inkTopInHour), density);
                float extraBelowPx = Math.max(0f, topGapPx * aodScale - NIGHTPEARL_BUILTIN_GAP_DP * density);
                int targetBottom = Math.round(rect.top + bottomOffsetInBlock * aodScale + extraBelowPx);
                if (targetBottom > rect.top && targetBottom != rect.bottom) {
                    return new Rect(rect.left, rect.top, rect.right, targetBottom);
                }
                return null;
            }
        }

        // Fallback when TextView layout is unavailable: strip any extra height below the clock block (e.g. S3 widgets).
        if ((rect.height() / aodScale) > blockHeight + 8f) {
            int trimmedBottom = Math.round(rect.top + blockHeight * aodScale);
            if (trimmedBottom > rect.top && trimmedBottom < rect.bottom) {
                return new Rect(rect.left, rect.top, rect.right, trimmedBottom);
            }
        }
        return null;
    }

    private static float measureTopDateGapPx(Object component, TextView hourView, float clockTopInHourView, float density) {
        float fallback = DEFAULT_TOP_DATE_GAP_DP * density;
        ViewParent clockParent = hourView.getParent();
        if (!(clockParent instanceof View)) return fallback;
        TextView dateView = invokeTextViewGetter(component, "getDateView");
        if (dateView == null || dateView.getHeight() <= 0) {
            dateView = invokeTextViewGetter(component, "getWeekView");
        }
        if (dateView == null || dateView.getHeight() <= 0) return fallback;
        int yInParent = dateView.getTop();
        ViewParent p = dateView.getParent();
        while (p instanceof View && p != clockParent) {
            yInParent += ((View) p).getTop();
            p = p.getParent();
        }
        if (p != clockParent) return fallback;
        int base = dateView.getBaseline();
        float dateBottomInParent = yInParent + (base > 0 ? base : dateView.getHeight());
        float clockTopInParent = hourView.getTop() + clockTopInHourView;
        float gap = clockTopInParent - dateBottomInParent;
        if (gap <= 0f) return fallback;
        return Math.max(MIN_TOP_DATE_GAP_DP * density, Math.min(MAX_TOP_DATE_GAP_DP * density, gap));
    }

    private static float inkTopInView(TextView tv) {
        Layout layout = tv.getLayout();
        if (layout == null || layout.getLineCount() <= 0) return -1f;
        float baselineInView = tv.getTotalPaddingTop() + layout.getLineBaseline(0);
        CharSequence raw = tv.getText();
        if (raw != null) {
            String txt = raw.toString();
            int st = layout.getLineStart(0);
            int en = Math.min(txt.length(), layout.getLineEnd(0));
            while (en > st && (txt.charAt(en - 1) == '\n' || txt.charAt(en - 1) == '\r')) en--;
            if (en > st) {
                Rect bounds = new Rect();
                tv.getPaint().getTextBounds(txt, st, en, bounds);
                if (!bounds.isEmpty()) return baselineInView + bounds.top;
            }
        }
        return tv.getTotalPaddingTop() + layout.getLineTop(0);
    }

    private static boolean hasDialSpan(TextView tv) {
        return getDialSpan(tv) != null;
    }

    private static AnalogClock.DialSpan getDialSpan(TextView tv) {
        CharSequence raw = tv != null ? tv.getText() : null;
        if (!(raw instanceof Spanned)) return null;
        AnalogClock.DialSpan[] spans = ((Spanned) raw).getSpans(0, raw.length(), AnalogClock.DialSpan.class);
        return spans.length > 0 ? spans[0] : null;
    }

    private static HyperBigClockHook.BigClockSpan getBigClockSpan(TextView tv) {
        CharSequence raw = tv != null ? tv.getText() : null;
        if (!(raw instanceof Spanned)) return null;
        HyperBigClockHook.BigClockSpan[] spans = ((Spanned) raw).getSpans(0, raw.length(), HyperBigClockHook.BigClockSpan.class);
        return spans.length > 0 ? spans[0] : null;
    }

    private static CompactClockHook.CompactClockSpan getCompactClockSpan(TextView tv) {
        CharSequence raw = tv != null ? tv.getText() : null;
        if (!(raw instanceof Spanned)) return null;
        CompactClockHook.CompactClockSpan[] spans = ((Spanned) raw).getSpans(0, raw.length(), CompactClockHook.CompactClockSpan.class);
        return spans.length > 0 ? spans[0] : null;
    }

    private static boolean hasBlankSpan(TextView tv) {
        CharSequence raw = tv != null ? tv.getText() : null;
        return raw instanceof Spanned
                && ((Spanned) raw).getSpans(0, raw.length(), AnalogClock.BlankSpan.class).length > 0;
    }

    private static float dialBottomInView(TextView tv) {
        Layout layout = tv.getLayout();
        if (layout == null || layout.getLineCount() <= 0) return -1f;
        int padTop = tv.getExtendedPaddingTop();
        int avail = tv.getHeight() - padTop - tv.getExtendedPaddingBottom();
        int vg = tv.getGravity() & android.view.Gravity.VERTICAL_GRAVITY_MASK;
        int vOff = vg == android.view.Gravity.BOTTOM ? avail - layout.getHeight()
                : vg == android.view.Gravity.CENTER_VERTICAL ? (avail - layout.getHeight()) / 2 : 0;
        float origin = padTop + Math.max(0, vOff) - tv.getScrollY() - layout.getLineTop(0);
        return origin + layout.getLineBaseline(0);
    }

    private static float inkBottomInView(TextView tv) {
        Layout layout = tv.getLayout();
        if (layout == null || layout.getLineCount() <= 0) return -1f;
        int lastLine = layout.getLineCount() - 1;
        float baselineInView = tv.getTotalPaddingTop() + layout.getLineBaseline(lastLine);
        float belowBaseline = 0f;
        CharSequence raw = tv.getText();
        if (raw != null) {
            String txt = raw.toString();
            int st = layout.getLineStart(lastLine);
            int en = Math.min(txt.length(), layout.getLineEnd(lastLine));
            while (en > st && (txt.charAt(en - 1) == '\n' || txt.charAt(en - 1) == '\r')) en--;
            if (en > st) {
                Rect bounds = new Rect();
                tv.getPaint().getTextBounds(txt, st, en, bounds);
                if (!bounds.isEmpty() && bounds.bottom > 0) belowBaseline = bounds.bottom;
            }
        }
        return baselineInView + belowBaseline;
    }

    private static boolean isComponentAdaptive(Object component, TextView hourView) {
        if (COMPONENT_META.containsKey(component)) return true;
        if (isAdaptiveId(readClockFontId(component))) return true;
        return isAdaptiveTypeface(hourView.getTypeface());
    }

    private static TextView invokeTextViewGetter(Object target, String name) {
        try {
            Object v = target.getClass().getMethod(name).invoke(target);
            return v instanceof TextView ? (TextView) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static float invokeFloatGetter(Object target, String name, float fallback) {
        try {
            Object v = target.getClass().getMethod(name).invoke(target);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static void nudgeClocksOnMain() {
        for (TextView tv : new ArrayList<>(ANIM_STATES.keySet())) {
            if (tv != null && tv.isAttachedToWindow()) {
                tv.postInvalidateOnAnimation();
            }
        }
    }

    /** Called when a TimeComponent is registered so boot-time adaptive clocks activate immediately. */
    static void inspectComponent(Object component) {
        if (component == null) return;
        if (COMPONENT_META.containsKey(component)) {
            active = true;
            return;
        }
        String fieldId = readClockFontId(component);
        if (isAdaptiveId(fieldId)) {
            COMPONENT_META.put(component, new Meta(normalizeId(fieldId), DEFAULT_WEIGHT));
            active = true;
        }
    }

    /** Called by ClockLayout when scanning components so each clock TextView knows its component's font metadata. */
    static void bindComponentClocks(Object component, List<TextView> clocks) {
        if (component == null || clocks == null) return;
        Meta meta = COMPONENT_META.get(component);
        if (meta == null) {
            String fieldId = readClockFontId(component);
            if (isAdaptiveId(fieldId)) {
                meta = new Meta(normalizeId(fieldId), DEFAULT_WEIGHT);
                COMPONENT_META.put(component, meta);
                active = true;
            }
        }
        for (TextView tv : clocks) {
            if (meta != null) VIEW_META.put(tv, meta);
            else VIEW_META.remove(tv);
        }
    }

    private static String readClockFontId(Object component) {
        for (Class<?> c = component.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField("clockFontId");
                f.setAccessible(true);
                Object v = f.get(component);
                if (v instanceof String) return (String) v;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /** Removes {@code 'HEGT' N} if present so secondary date views inherit only {@code 'wght'}. */
    static String stripHegt(String axes) {
        if (axes == null || !axes.contains("HEGT")) return axes;
        String stripped = HEGT_RE.matcher(axes).replaceAll("").trim();
        if (stripped.startsWith(",")) stripped = stripped.substring(1).trim();
        return stripped;
    }

    static boolean isInAodMode(View decorRoot) {
        if (inAod || goingToSleep) return true;
        if (decorRoot == null) return false;
        try {
            Display d = decorRoot.getDisplay();
            if (d != null) {
                int st = d.getState();
                if (st == Display.STATE_DOZE || st == Display.STATE_DOZE_SUSPEND || st == Display.STATE_OFF) {
                    return true;
                }
            }
            PowerManager pm = (PowerManager) decorRoot.getContext().getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return true;
        } catch (Throwable ignored) { }
        return false;
    }

    static void update(View root, Iterable<WeakReference<TextView>> clocks) {
        if (root == null || clocks == null) return;
        View decorRoot = root.getRootView() != null ? root.getRootView() : root;
        int screenW = decorRoot.getResources().getDisplayMetrics().widthPixels;
        int screenH = decorRoot.getResources().getDisplayMetrics().heightPixels;
        if (screenW <= 0 || screenH <= 0) return;

        List<TextView> liveClocks = new ArrayList<>();
        boolean anyAdaptive = false;
        for (WeakReference<TextView> ref : clocks) {
            TextView tv = ref.get();
            if (tv == null || !tv.isAttachedToWindow()) continue;
            liveClocks.add(tv);
            if (metaFor(tv) != null) anyAdaptive = true;
        }
        if (!anyAdaptive) {
            for (TextView tv : liveClocks) restore(tv);
            return;
        }

        boolean aodNow = isInAodMode(decorRoot);
        ContourData contour = null;
        if (!aodNow) {
            // 1. System cutout mask (when Depth Effect is enabled)
            contour = findDofContour(decorRoot, screenW, screenH);
            // 2. OriginOS TemplateWallpaperView (works WITHOUT Depth Effect button enabled!)
            if (contour == null) {
                contour = findTemplateWallpaperContour(decorRoot, screenW, screenH, liveClocks);
            }
            // 3. Fallback to center-cropped WallpaperManager lock wallpaper
            if (contour == null) {
                Context ctx = decorRoot.getContext().getApplicationContext();
                contour = getOrComputeWallpaperContour(ctx, screenW, screenH, liveClocks);
            }
        }

        long nowNs = SystemClock.elapsedRealtimeNanos();
        int[] loc = new int[2];
        int[] otherLoc = new int[2];

        for (TextView clock : liveClocks) {
            Meta meta = metaFor(clock);
            if (meta == null) {
                restore(clock);
                continue;
            }
            if (clock.getVisibility() != View.VISIBLE || clock.getWidth() <= 0 || clock.getHeight() <= 0) continue;
            CharSequence raw = clock.getText();
            if (raw == null || raw.length() == 0) continue;
            if (raw instanceof Spanned && hasForeignReplacementSpans((Spanned) raw)) continue;

            Layout layout = clock.getLayout();
            if (layout == null) continue;

            restLocationOnScreen(clock, decorRoot, loc);
            float clockLeftPx = loc[0];
            float clockTopPx = loc[1];
            float textSizePx = clock.getTextSize();
            if (textSizePx <= 1f) continue;

            int weight = resolveWeight(meta, clock.getFontVariationSettings());
            String textStr = raw.toString();
            int len = textStr.length();

            AnimState state = ANIM_STATES.get(clock);
            boolean needInstallSpans = state == null
                    || !textStr.equals(state.text)
                    || !meta.fontId.equals(state.fontId)
                    || state.weight != weight
                    || !hasMatchingSpans(raw, state.spans);

            if (state == null || state.currentHegt == null || state.currentHegt.length != len) {
                AnimState next = new AnimState();
                next.currentHegt = new float[len];
                next.settledTarget = new float[len];
                next.renderedHegt = new int[len];
                next.spans = new AdaptiveDigitSpan[len];
                Arrays.fill(next.currentHegt, MIN_HEGT);
                Arrays.fill(next.settledTarget, -1f);
                Arrays.fill(next.renderedHegt, -1);
                if (state != null && state.currentHegt != null) {
                    int keep = Math.min(len, state.currentHegt.length);
                    for (int k = 0; k < keep; k++) {
                        if (state.currentHegt[k] >= MIN_HEGT) next.currentHegt[k] = state.currentHegt[k];
                    }
                    next.unclipped = state.unclipped;
                }
                next.lastFrameNs = nowNs;
                state = next;
                ANIM_STATES.put(clock, state);
                needInstallSpans = true;
            }

            if (!state.unclipped) {
                unclipForStretch(clock);
                state.unclipped = true;
            }

            float dt = (nowNs - state.lastFrameNs) / 1_000_000_000f;
            if (!state.animating) dt = Math.min(dt, 0.016f);
            if (dt < 0.004f) dt = 0.004f;
            else if (dt > 0.05f) dt = 0.05f;
            state.lastFrameNs = nowNs;
            float speed = aodNow ? AOD_RETURN_SPEED : SMOOTH_SPEED;
            float alpha = 1f - (float) Math.exp(-dt * speed);

            float padLeft = clock.getTotalPaddingLeft();
            float padTop = clock.getTotalPaddingTop();
            float maxExtraStretchPx = MAX_EXTRA_DESCENT_EM * textSizePx;
            float marginPx = Math.max(4f, screenH * 0.006f);

            boolean hasDigits = false;
            boolean stillAnimating = false;
            boolean anyVisualChange = false;

            for (int i = 0; i < len; i++) {
                char ch = textStr.charAt(i);
                if (ch < '0' || ch > '9') {
                    state.renderedHegt[i] = -1;
                    state.spans[i] = null;
                    continue;
                }
                hasDigits = true;

                float targetHegt;
                if (aodNow) {
                    targetHegt = MIN_HEGT;
                } else if (contour != null) {
                    int line = layout.getLineForOffset(i);
                    float xA = layout.getPrimaryHorizontal(i);
                    float xB = (i + 1 < len && layout.getLineForOffset(i + 1) == line)
                            ? layout.getPrimaryHorizontal(i + 1)
                            : layout.getLineRight(line);
                    float dLeft = clockLeftPx + padLeft + Math.min(xA, xB);
                    float dRight = clockLeftPx + padLeft + Math.max(xA, xB);
                    if (dRight - dLeft < 4f) {
                        float adv = clock.getPaint().measureText(textStr, i, i + 1);
                        dRight = dLeft + Math.max(8f, adv);
                    }

                    float baselinePx = clockTopPx + padTop + layout.getLineBaseline(line);
                    boolean hasLowerClockRow = line + 1 < layout.getLineCount();
                    if (!hasLowerClockRow) {
                        for (TextView other : liveClocks) {
                            if (other == clock || other.getVisibility() != View.VISIBLE || other.getHeight() <= 0) continue;
                            restLocationOnScreen(other, decorRoot, otherLoc);
                            float oLeft = otherLoc[0];
                            float oRight = otherLoc[0] + other.getWidth();
                            if (oRight <= dLeft + 4f || oLeft >= dRight - 4f) continue;
                            Layout oLayout = other.getLayout();
                            float oTop = (oLayout != null && oLayout.getLineCount() > 0)
                                    ? otherLoc[1] + other.getTotalPaddingTop() + oLayout.getLineBaseline(0)
                                            - DIGIT_ASCENT_EM * other.getTextSize()
                                    : otherLoc[1];
                            // Only treat Views meaningfully below our baseline (e.g. minuteView below hourView,
                            // NOT a same-position Dof clone) as a lower clock row.
                            if (oTop > baselinePx + textSizePx * 0.10f) {
                                hasLowerClockRow = true;
                                break;
                            }
                        }
                    }

                    if (hasLowerClockRow) {
                        // Preserve stock vertical spacing between stacked hours and minutes.
                        targetHegt = MIN_HEGT;
                    } else {
                        float objectTopPx = sampleContourPx(contour, screenW, screenH, dLeft, dRight);
                        float widgetCeilingPx = ClockLayout.widgetStretchCeilingScreenY(
                                clock, decorRoot, dLeft, dRight, baselinePx);
                        float limitPx = Math.min(objectTopPx - marginPx, widgetCeilingPx);
                        float clearance = limitPx - baselinePx;
                        float fraction = clamp01(clearance / Math.max(1f, maxExtraStretchPx));
                        targetHegt = MIN_HEGT + fraction * (MAX_HEGT - MIN_HEGT);
                    }
                } else {
                    targetHegt = state.currentHegt[i] > 0f ? state.currentHegt[i] : MIN_HEGT;
                }

                // Deadband hysteresis on Lock Screen; allow immediate target reset to 1 on AOD while smoothly easing HEGT.
                if (aodNow
                        || state.settledTarget[i] < 0f
                        || Math.abs(targetHegt - state.settledTarget[i]) >= TARGET_DEADBAND
                        || targetHegt <= MIN_HEGT + 1f
                        || targetHegt >= MAX_HEGT - 1f) {
                    state.settledTarget[i] = targetHegt;
                }

                float goal = state.settledTarget[i];
                if (state.currentHegt[i] < MIN_HEGT) {
                    state.currentHegt[i] = MIN_HEGT;
                }
                float diff = goal - state.currentHegt[i];
                if (Math.abs(diff) <= 3f) {
                    state.currentHegt[i] = goal;
                } else {
                    state.currentHegt[i] += diff * alpha;
                    stillAnimating = true;
                }

                int qHegt = quantizeHegt(Math.round(state.currentHegt[i]));
                if (qHegt != state.renderedHegt[i]) {
                    state.renderedHegt[i] = qHegt;
                    anyVisualChange = true;
                }
            }

            if (!hasDigits) continue;

            if (needInstallSpans) {
                state.text = textStr;
                state.fontId = meta.fontId;
                state.weight = weight;
                installSpans(clock, raw, state);
            } else if (anyVisualChange) {
                for (int i = 0; i < len; i++) {
                    AdaptiveDigitSpan span = state.spans[i];
                    int hegt = state.renderedHegt[i];
                    if (span != null && hegt > 0) {
                        Typeface tf = digitTypeface(meta.fontId, weight, hegt);
                        if (tf != null) span.typeface = tf;
                    }
                }
                clock.invalidate();
            }

            state.animating = stillAnimating;
            if (stillAnimating) {
                clock.postInvalidateOnAnimation();
            }
        }
    }

    static void restore(TextView clock) {
        if (clock == null) return;
        ANIM_STATES.remove(clock);
        CharSequence raw = clock.getText();
        if (!(raw instanceof Spanned) || !hasOurSpans(raw)) return;
        try {
            SpannableString clean = new SpannableString(raw.toString());
            Spanned source = (Spanned) raw;
            for (Object span : source.getSpans(0, source.length(), Object.class)) {
                if (span instanceof AdaptiveDigitSpan || span instanceof NoCopySpan || span instanceof SpanWatcher) continue;
                clean.setSpan(span, source.getSpanStart(span), source.getSpanEnd(span), source.getSpanFlags(span));
            }
            clock.setText(clean, TextView.BufferType.SPANNABLE);
        } catch (Throwable ignored) { }
    }

    /** Allows stretched digits (-0.4455em) to draw below standard -0.24em descent without inflating AOD height. */
    private static void unclipForStretch(TextView clock) {
        try {
            clock.setClipToOutline(false);
            ViewParent p = clock.getParent();
            for (int i = 0; i < 4 && p instanceof ViewGroup; i++) {
                ViewGroup g = (ViewGroup) p;
                g.setClipChildren(false);
                g.setClipToPadding(false);
                p = g.getParent();
            }
        } catch (Throwable ignored) { }
    }

    private static void installSpans(TextView clock, CharSequence raw, AnimState state) {
        try {
            SpannableString out = new SpannableString(state.text);
            if (raw instanceof Spanned) {
                Spanned src = (Spanned) raw;
                for (Object span : src.getSpans(0, src.length(), Object.class)) {
                    if (span instanceof AdaptiveDigitSpan || span instanceof NoCopySpan || span instanceof SpanWatcher) continue;
                    out.setSpan(span, src.getSpanStart(span), src.getSpanEnd(span), src.getSpanFlags(span));
                }
            }
            boolean appliedAny = false;
            for (int i = 0; i < state.renderedHegt.length; i++) {
                int hegt = state.renderedHegt[i];
                if (hegt < 0) {
                    state.spans[i] = null;
                    continue;
                }
                Typeface tf = digitTypeface(state.fontId, state.weight, hegt);
                if (tf != null) {
                    AdaptiveDigitSpan span = new AdaptiveDigitSpan(tf);
                    state.spans[i] = span;
                    out.setSpan(span, i, i + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    appliedAny = true;
                }
            }
            if (appliedAny) {
                clock.setText(out, TextView.BufferType.SPANNABLE);
            }
        } catch (Throwable t) {
            HookEntry.log("AdaptiveClock installSpans", t);
        }
    }

    private static boolean hasMatchingSpans(CharSequence cs, AdaptiveDigitSpan[] expected) {
        if (!(cs instanceof Spanned) || expected == null) return false;
        Spanned s = (Spanned) cs;
        for (int i = 0; i < expected.length; i++) {
            if (expected[i] != null && s.getSpanStart(expected[i]) != i) return false;
        }
        return true;
    }

    private static Meta metaFor(TextView clock) {
        Meta m = VIEW_META.get(clock);
        if (m != null) return m;
        return ADAPTIVE_TYPEFACES.get(clock.getTypeface());
    }

    private static boolean hasForeignReplacementSpans(Spanned s) {
        if (s.getSpans(0, s.length(), AnalogClock.OwnSpan.class).length > 0) return true;
        return s.getSpans(0, s.length(), android.text.style.ReplacementSpan.class).length > 0;
    }

    private static boolean hasOurSpans(CharSequence cs) {
        return cs instanceof Spanned && ((Spanned) cs).getSpans(0, cs.length(), AdaptiveDigitSpan.class).length > 0;
    }

    private static int resolveWeight(Meta meta, String currentAxes) {
        if (currentAxes != null) {
            Matcher m = WGHT_RE.matcher(currentAxes);
            if (m.find()) {
                try {
                    return Math.max(1, Math.min(1000, Math.round(Float.parseFloat(m.group(1)))));
                } catch (NumberFormatException ignored) { }
            }
        }
        return meta != null ? meta.weight : DEFAULT_WEIGHT;
    }

    private static int quantizeHegt(int hegt) {
        if (hegt <= MIN_HEGT + 5) return MIN_HEGT;
        if (hegt >= MAX_HEGT - 5) return MAX_HEGT;
        int q = Math.round(hegt / (float) HEGT_STEP) * HEGT_STEP;
        return Math.max(MIN_HEGT, Math.min(MAX_HEGT, q));
    }

    private static Typeface digitTypeface(String fontId, int weight, int hegt) {
        String key = fontId + ":" + weight + ":" + hegt;
        Typeface cached = VARIANT_CACHE.get(key);
        if (cached != null) return cached;

        String path = FontResolver.resolve(FontSpec.PATH_PREFIX + fontId);
        if (path == null || path.equals(FontSpec.FALLBACK_PATH)) return null;
        File file = new File(path);
        if (!file.isFile()) return null;

        try {
            String axes = String.format(Locale.ROOT, "'wght' %d, 'HEGT' %d", weight, hegt);
            Typeface tf = new Typeface.Builder(file).setFontVariationSettings(axes).build();
            if (tf != null) {
                VARIANT_CACHE.put(key, tf);
                ADAPTIVE_TYPEFACES.put(tf, new Meta(fontId, weight));
            }
            return tf;
        } catch (Throwable t) {
            HookEntry.log("AdaptiveClock digitTypeface " + key, t);
            return null;
        }
    }

    // ------------------------------------------------------------------ 1D smoothed contour sampling

    private static float sampleContourPx(
            ContourData contour, int screenW, int screenH, float digitLeftPx, float digitRightPx) {
        float[] topR = contour.topR;
        int n = topR.length;
        int i0 = Math.max(0, Math.min(n - 1, Math.round((digitLeftPx / screenW) * (n - 1))));
        int i1 = Math.max(i0, Math.min(n - 1, Math.round((digitRightPx / screenW) * (n - 1))));
        int count = i1 - i0 + 1;
        if (count == 1) return topR[i0] * screenH;

        float[] slice = new float[count];
        System.arraycopy(topR, i0, slice, 0, count);
        Arrays.sort(slice);
        int idx = Math.max(0, Math.min(count - 1, count / 4));
        return slice[idx] * screenH;
    }

    private static float[] smoothContour7(float[] raw) {
        int n = raw.length;
        float[] out = new float[n];
        final float[] weights = {1f, 3f, 6f, 8f, 6f, 3f, 1f};
        for (int i = 0; i < n; i++) {
            float sum = 0f, wSum = 0f;
            for (int k = -3; k <= 3; k++) {
                int j = Math.max(0, Math.min(n - 1, i + k));
                float w = weights[k + 3];
                sum += raw[j] * w;
                wSum += w;
            }
            out[i] = sum / wSum;
        }
        return out;
    }

    // ------------------------------------------------------------------ Priority 1: OriginOS DOF cutout

    /** Rest-space screen coordinates of {@code v}, ignoring transient ancestor animations (e.g. notification scroll). */
    private static void restLocationOnScreen(View v, View decorRoot, int[] out) {
        if (decorRoot != null && v != null) {
            int x = 0, y = 0;
            View cur = v;
            while (cur != null && cur != decorRoot) {
                x += cur.getLeft();
                y += cur.getTop();
                ViewParent p = cur.getParent();
                if (!(p instanceof View)) break;
                View pv = (View) p;
                x -= pv.getScrollX();
                y -= pv.getScrollY();
                cur = pv;
            }
            if (cur == decorRoot) {
                decorRoot.getLocationOnScreen(out);
                out[0] += x;
                out[1] += y;
                return;
            }
        }
        v.getLocationOnScreen(out);
    }

    private static ContourData findDofContour(View root, int screenW, int screenH) {
        WeakReference<View> cachedRef = DOF_VIEW_CACHE.get(root);
        if (cachedRef == NO_CACHED_VIEW) {
            long now = SystemClock.uptimeMillis();
            if (now != 0L && now - lastDofMissMs < VIEW_SCAN_COOLDOWN_MS) return null;
        } else if (cachedRef != null) {
            View cached = cachedRef.get();
            if (cached != null && cached.isAttachedToWindow() && cached.getRootView() == root.getRootView()
                    && cached.getVisibility() == View.VISIBLE) {
                ContourData c = readContourFromDofCandidate(cached, screenW, screenH);
                if (c != null) return c;
            }
        }
        View[] hit = new View[1];
        ContourData found = findDofContourRec(root, screenW, screenH, 0, hit);
        if (found != null && hit[0] != null) {
            DOF_VIEW_CACHE.put(root, new WeakReference<>(hit[0]));
        } else {
            DOF_VIEW_CACHE.put(root, NO_CACHED_VIEW);
            lastDofMissMs = SystemClock.uptimeMillis();
        }
        return found;
    }

    private static ContourData readContourFromDofCandidate(View v, int screenW, int screenH) {
        String cls = v.getClass().getName();
        if (STATIC_DOF_VIEW.equals(cls)) {
            return readStaticDofContour(v, screenW, screenH);
        } else if (LIVE_DOF_VIEW.equals(cls)) {
            return readLiveDofContour(v, screenW, screenH);
        } else if (v instanceof ImageView && v.getWidth() >= screenW * 0.6f && v.getHeight() >= screenH * 0.6f) {
            Drawable d = ((ImageView) v).getDrawable();
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b != null && !b.isRecycled()) {
                    ContourData cached = DOF_CONTOURS.get(b);
                    if (cached != null) return cached;
                    Bitmap soft = toSoftBitmap(b, CONTOUR_SAMPLES);
                    if (soft != null && soft.hasAlpha() && looksLikeSubjectCutout(soft)) {
                        int[] vloc = new int[2];
                        v.getLocationOnScreen(vloc);
                        ContourData c = buildDofContour(
                                "ImageView",
                                b,
                                soft,
                                new Rect(0, 0, b.getWidth(), b.getHeight()),
                                new RectF(vloc[0], vloc[1], vloc[0] + v.getWidth(), vloc[1] + v.getHeight()),
                                screenW,
                                screenH);
                        DOF_CONTOURS.put(b, c);
                        return c;
                    }
                }
            }
        }
        return null;
    }

    private static ContourData findDofContourRec(View v, int screenW, int screenH, int depth, View[] hitOut) {
        if (v == null || depth > 64 || v.getVisibility() != View.VISIBLE) return null;
        if (depth > 0 && ClockLayout.isNotificationSubtree(v)) return null;
        ContourData c = readContourFromDofCandidate(v, screenW, screenH);
        if (c != null) {
            hitOut[0] = v;
            return c;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                ContourData found = findDofContourRec(g.getChildAt(i), screenW, screenH, depth + 1, hitOut);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static ContourData readStaticDofContour(View v, int screenW, int screenH) {
        try {
            if (fStaticBitmap == null) {
                Field f = v.getClass().getDeclaredField("currentBitmap");
                f.setAccessible(true);
                fStaticBitmap = f;
            }
            Object bmpObj = fStaticBitmap.get(v);
            if (!(bmpObj instanceof Bitmap)) return null;
            Bitmap bmp = (Bitmap) bmpObj;
            if (bmp.isRecycled() || bmp.getWidth() < 16 || bmp.getHeight() < 16) return null;

            ContourData cached = DOF_CONTOURS.get(bmp);
            if (cached != null) return cached;

            Bitmap soft = toSoftBitmap(bmp, CONTOUR_SAMPLES);
            if (soft == null || !soft.hasAlpha()) return null;

            int[] vloc = new int[2];
            v.getLocationOnScreen(vloc);
            int vw = v.getWidth() > 0 ? v.getWidth() : screenW;
            int vh = v.getHeight() > 0 ? v.getHeight() : screenH;
            Rect src = new Rect(0, 0, bmp.getWidth(), bmp.getHeight());
            RectF dst = new RectF(vloc[0], vloc[1], vloc[0] + vw, vloc[1] + vh);

            try {
                if (fStaticLocation == null) {
                    Field fl = v.getClass().getDeclaredField("dOFLocation");
                    fl.setAccessible(true);
                    fStaticLocation = fl;
                }
                Object pair = fStaticLocation.get(v);
                if (pair != null) {
                    if (mPairFirst == null) mPairFirst = pair.getClass().getMethod("getFirst");
                    if (mPairSecond == null) mPairSecond = pair.getClass().getMethod("getSecond");
                    Object first = mPairFirst.invoke(pair);
                    Object second = mPairSecond.invoke(pair);
                    if (first instanceof Rect && !((Rect) first).isEmpty()) src = (Rect) first;
                    if (second instanceof RectF && !((RectF) second).isEmpty()) {
                        RectF r = (RectF) second;
                        dst = new RectF(vloc[0] + r.left, vloc[1] + r.top, vloc[0] + r.right, vloc[1] + r.bottom);
                    }
                }
            } catch (Throwable ignored) { }

            ContourData contour = buildDofContour("StaticWallpaperDOFView", bmp, soft, src, dst, screenW, screenH);
            DOF_CONTOURS.put(bmp, contour);
            Log.i(HookEntry.TAG, "AdaptiveClock cached DOF contour from StaticWallpaperDOFView "
                    + bmp.getWidth() + "x" + bmp.getHeight());
            return contour;
        } catch (Throwable t) {
            HookEntry.log("readStaticDofContour", t);
            return null;
        }
    }

    private static ContourData readLiveDofContour(View v, int screenW, int screenH) {
        try {
            Bitmap bmp = null;
            if (fLiveBitmap == null) {
                Field f = v.getClass().getDeclaredField("foregroundWallpaper");
                f.setAccessible(true);
                fLiveBitmap = f;
            }
            Object obj = fLiveBitmap.get(v);
            if (obj instanceof Bitmap) bmp = (Bitmap) obj;
            if ((bmp == null || bmp.isRecycled()) && v instanceof ImageView) {
                Drawable d = ((ImageView) v).getDrawable();
                if (d instanceof BitmapDrawable) bmp = ((BitmapDrawable) d).getBitmap();
            }
            if (bmp == null || bmp.isRecycled() || bmp.getWidth() < 16 || bmp.getHeight() < 16) return null;

            ContourData cached = DOF_CONTOURS.get(bmp);
            if (cached != null) return cached;

            Bitmap soft = toSoftBitmap(bmp, CONTOUR_SAMPLES);
            if (soft == null || !soft.hasAlpha()) return null;

            int[] vloc = new int[2];
            v.getLocationOnScreen(vloc);
            int vw = v.getWidth() > 0 ? v.getWidth() : screenW;
            int vh = v.getHeight() > 0 ? v.getHeight() : screenH;
            ContourData contour = buildDofContour(
                    "LiveWallpaperDOFView",
                    bmp,
                    soft,
                    new Rect(0, 0, bmp.getWidth(), bmp.getHeight()),
                    new RectF(vloc[0], vloc[1], vloc[0] + vw, vloc[1] + vh),
                    screenW,
                    screenH);
            DOF_CONTOURS.put(bmp, contour);
            Log.i(HookEntry.TAG, "AdaptiveClock cached DOF contour from LiveWallpaperDOFView "
                    + bmp.getWidth() + "x" + bmp.getHeight());
            return contour;
        } catch (Throwable t) {
            HookEntry.log("readLiveDofContour", t);
            return null;
        }
    }

    private static ContourData buildDofContour(
            String source, Bitmap orig, Bitmap soft, Rect src, RectF dst, int screenW, int screenH) {
        float[] raw = new float[CONTOUR_SAMPLES];
        Arrays.fill(raw, 0.85f);

        float scaleX = soft.getWidth() / (float) Math.max(1, orig.getWidth());
        float scaleY = soft.getHeight() / (float) Math.max(1, orig.getHeight());
        float sLeft = src.left * scaleX;
        float sWidth = src.width() * scaleX;
        float sTop = src.top * scaleY;
        float sHeight = src.height() * scaleY;
        float dstW = dst.width();
        float dstH = dst.height();
        int mw = soft.getWidth();
        int mh = soft.getHeight();

        if (dstW > 1f && dstH > 1f && sWidth > 1f && sHeight > 1f) {
            int myStart = Math.max(0, Math.min(mh - 1, Math.round(sTop + 0.05f * sHeight)));
            int myEnd = Math.max(myStart + 1, Math.min(mh, Math.round(sTop + 0.85f * sHeight)));
            for (int i = 0; i < CONTOUR_SAMPLES; i++) {
                float sx = (i / (float) (CONTOUR_SAMPLES - 1)) * screenW;
                if (sx < dst.left || sx > dst.right) continue;
                int mx = Math.max(0, Math.min(mw - 1, Math.round(sLeft + ((sx - dst.left) / dstW) * sWidth)));
                int hits = 0;
                for (int my = myStart; my < myEnd; my++) {
                    if (Color.alpha(soft.getPixel(mx, my)) > 96) {
                        if (++hits >= 2) {
                            float hitScreenY = dst.top + (((my - 1) - sTop) / sHeight) * dstH;
                            raw[i] = clamp01(hitScreenY / screenH);
                            break;
                        }
                    } else {
                        hits = 0;
                    }
                }
            }
        }
        return new ContourData(source, smoothContour7(raw));
    }

    // ------------------------------------------------------------------ Priority 2: TemplateWallpaperView (no cutout button!)

    private static ContourData findTemplateWallpaperContour(
            View root, int screenW, int screenH, List<TextView> liveClocks) {
        View tpl = null;
        WeakReference<View> cachedRef = TPL_VIEW_CACHE.get(root);
        if (cachedRef == NO_CACHED_VIEW) {
            long now = SystemClock.uptimeMillis();
            if (now != 0L && now - lastTplMissMs < VIEW_SCAN_COOLDOWN_MS) return null;
        } else if (cachedRef != null) {
            View c = cachedRef.get();
            if (c != null && c.isAttachedToWindow() && c.getRootView() == root.getRootView()) {
                tpl = c;
            }
        }
        if (tpl == null) {
            tpl = findViewByClass(root, TEMPLATE_WALLPAPER_VIEW, 0);
            if (tpl != null) {
                TPL_VIEW_CACHE.put(root, new WeakReference<>(tpl));
            } else {
                TPL_VIEW_CACHE.put(root, NO_CACHED_VIEW);
                lastTplMissMs = SystemClock.uptimeMillis();
                return null;
            }
        }
        try {
            if (fTplBitmap == null) {
                Field f = tpl.getClass().getDeclaredField("backgroundBitmap");
                f.setAccessible(true);
                fTplBitmap = f;
            }
            Object bmpObj = fTplBitmap.get(tpl);
            if (!(bmpObj instanceof Bitmap)) return null;
            Bitmap bmp = (Bitmap) bmpObj;
            if (bmp.isRecycled() || bmp.getWidth() < 32 || bmp.getHeight() < 32) return null;

            ContourData cached = TEMPLATE_CONTOURS.get(bmp);
            if (cached != null) return cached;

            int hash = System.identityHashCode(bmp);
            if (templateScanHash == hash) return null;
            templateScanHash = hash;

            Rect src = null;
            RectF dst = null;
            try {
                if (fTplSrcRect == null) {
                    Field fs = tpl.getClass().getDeclaredField("backgroundSrcRect");
                    fs.setAccessible(true);
                    fTplSrcRect = fs;
                }
                if (fTplDstRect == null) {
                    Field fd = tpl.getClass().getDeclaredField("backgroundRect");
                    fd.setAccessible(true);
                    fTplDstRect = fd;
                }
                Object sObj = fTplSrcRect.get(tpl);
                Object dObj = fTplDstRect.get(tpl);
                if (sObj instanceof Rect && !((Rect) sObj).isEmpty()) src = new Rect((Rect) sObj);
                if (dObj instanceof RectF && !((RectF) dObj).isEmpty()) dst = new RectF((RectF) dObj);
            } catch (Throwable ignored) { }

            final Rect finalSrc = src;
            final RectF finalDst = dst;
            final List<WeakReference<TextView>> refs = new ArrayList<>(liveClocks.size());
            for (TextView tv : liveClocks) refs.add(new WeakReference<>(tv));

            WORKER.execute(() -> {
                try {
                    Bitmap cropped = renderCroppedForScreen(bmp, finalSrc, finalDst, screenW, screenH);
                    if (cropped != null) {
                        ContourData built = segmentPhotoContour("TemplateWallpaperView", cropped);
                        if (cropped != bmp) cropped.recycle();
                        TEMPLATE_CONTOURS.put(bmp, built);
                        Log.i(HookEntry.TAG, "AdaptiveClock segmented TemplateWallpaperView "
                                + bmp.getWidth() + "x" + bmp.getHeight() + " midTopR="
                                + String.format(Locale.ROOT, "%.2f", built.topR[CONTOUR_SAMPLES / 2]));
                    }
                } catch (Throwable t) {
                    HookEntry.log("template wallpaper segment", t);
                } finally {
                    if (templateScanHash == hash) templateScanHash = 0;
                }
                for (WeakReference<TextView> r : refs) {
                    TextView tv = r.get();
                    if (tv != null && tv.isAttachedToWindow()) tv.postInvalidateOnAnimation();
                }
            });
        } catch (Throwable t) {
            HookEntry.log("findTemplateWallpaperContour", t);
        }
        return null;
    }

    private static View findViewByClass(View v, String className, int depth) {
        if (v == null || depth > 64) return null;
        if (className.equals(v.getClass().getName())) return v;
        if (depth > 0 && ClockLayout.isNotificationSubtree(v)) return null;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View found = findViewByClass(g.getChildAt(i), className, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ Priority 3: WallpaperManager fallback

    private static ContourData getOrComputeWallpaperContour(
            Context ctx, int screenW, int screenH, List<TextView> liveClocks) {
        int gen = currentWallpaperGen(ctx);
        ContourData existing = wallContour;
        if (existing != null && wallContourGen == gen) return existing;

        if (!wallScanRunning) {
            wallScanRunning = true;
            final List<WeakReference<TextView>> refs = new ArrayList<>(liveClocks.size());
            for (TextView tv : liveClocks) refs.add(new WeakReference<>(tv));
            WORKER.execute(() -> {
                try {
                    Bitmap wall = loadLockWallpaper(ctx, screenW, screenH);
                    if (wall != null) {
                        ContourData built = segmentPhotoContour("WallpaperManager", wall);
                        wall.recycle();
                        wallContour = built;
                        wallContourGen = gen;
                        Log.i(HookEntry.TAG, "AdaptiveClock segmented WallpaperManager gen=" + gen
                                + " midTopR=" + String.format(Locale.ROOT, "%.2f", built.topR[CONTOUR_SAMPLES / 2]));
                    }
                } catch (Throwable t) {
                    HookEntry.log("adaptive wallpaper contour", t);
                } finally {
                    wallScanRunning = false;
                }
                for (WeakReference<TextView> r : refs) {
                    TextView tv = r.get();
                    if (tv != null && tv.isAttachedToWindow()) tv.postInvalidateOnAnimation();
                }
            });
        }
        return existing;
    }

    private static int currentWallpaperGen(Context ctx) {
        long now = System.currentTimeMillis();
        if (now - lastWallpaperCheckMs < WALLPAPER_RECHECK_MS && cachedWallpaperId != Integer.MIN_VALUE) {
            return wallpaperGeneration;
        }
        lastWallpaperCheckMs = now;
        try {
            WallpaperManager wm = WallpaperManager.getInstance(ctx);
            int id = wm.getWallpaperId(WallpaperManager.FLAG_LOCK);
            if (id < 0) id = wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM);
            if (id != cachedWallpaperId) {
                cachedWallpaperId = id;
                wallpaperGeneration++;
            }
        } catch (Throwable ignored) { }
        return wallpaperGeneration;
    }

    private static Bitmap loadLockWallpaper(Context ctx, int screenW, int screenH) {
        WallpaperManager wm = WallpaperManager.getInstance(ctx);
        Bitmap raw = decodeWallpaperPfd(wm, WallpaperManager.FLAG_LOCK);
        if (raw == null) raw = decodeWallpaperPfd(wm, WallpaperManager.FLAG_SYSTEM);
        if (raw == null) {
            try {
                Drawable d = wm.getDrawable(WallpaperManager.FLAG_LOCK);
                if (d == null) d = wm.getDrawable();
                if (d instanceof BitmapDrawable) {
                    raw = toSoftBitmap(((BitmapDrawable) d).getBitmap(), SEG_WIDTH * 2);
                }
            } catch (Throwable ignored) { }
        }
        if (raw == null) return null;
        Bitmap cropped = renderCroppedForScreen(raw, null, null, screenW, screenH);
        if (cropped != raw) raw.recycle();
        return cropped;
    }

    private static Bitmap decodeWallpaperPfd(WallpaperManager wm, int flag) {
        try (ParcelFileDescriptor pfd = wm.getWallpaperFile(flag)) {
            if (pfd == null) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = Math.max(1, Math.min(opts.outWidth, opts.outHeight) / (SEG_WIDTH * 2));
            return BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Produces a software ARGB_8888 bitmap of width {@code SEG_WIDTH} matching the exact screen aspect crop. */
    private static Bitmap renderCroppedForScreen(Bitmap src, Rect srcRect, RectF dstRect, int screenW, int screenH) {
        if (src == null || src.isRecycled() || src.getWidth() < 16 || src.getHeight() < 16) return null;
        Bitmap readable = src;
        boolean copied = false;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && src.getConfig() == Bitmap.Config.HARDWARE) {
                readable = src.copy(Bitmap.Config.ARGB_8888, false);
                copied = true;
            }
            if (readable == null) return null;

            int outW = SEG_WIDTH;
            int outH = Math.max(32, Math.round(SEG_WIDTH * (screenH / (float) Math.max(1, screenW))));
            Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);

            Rect rSrc;
            if (srcRect != null && !srcRect.isEmpty()) {
                rSrc = srcRect;
            } else {
                // Center-crop to match screen aspect ratio
                float screenAspect = screenW / (float) Math.max(1, screenH);
                float bmpAspect = readable.getWidth() / (float) readable.getHeight();
                if (bmpAspect > screenAspect * 1.02f) {
                    int cropW = Math.round(readable.getHeight() * screenAspect);
                    int left = (readable.getWidth() - cropW) / 2;
                    rSrc = new Rect(left, 0, left + cropW, readable.getHeight());
                } else if (bmpAspect < screenAspect * 0.98f) {
                    int cropH = Math.round(readable.getWidth() / screenAspect);
                    int top = (readable.getHeight() - cropH) / 2;
                    rSrc = new Rect(0, top, readable.getWidth(), top + cropH);
                } else {
                    rSrc = new Rect(0, 0, readable.getWidth(), readable.getHeight());
                }
            }

            RectF rDst;
            if (dstRect != null && !dstRect.isEmpty() && screenW > 0 && screenH > 0) {
                float sx = outW / (float) screenW;
                float sy = outH / (float) screenH;
                rDst = new RectF(dstRect.left * sx, dstRect.top * sy, dstRect.right * sx, dstRect.bottom * sy);
            } else {
                rDst = new RectF(0, 0, outW, outH);
            }

            c.drawBitmap(readable, rSrc, rDst, null);
            return out;
        } catch (Throwable t) {
            HookEntry.log("renderCroppedForScreen", t);
            return null;
        } finally {
            if (copied && readable != null && readable != src) readable.recycle();
        }
    }

    // ------------------------------------------------------------------ Saliency + top-down flood-fill segmentation

    /**
     * Segments the main foreground subject from a raw photo without any system cutout mask:
     * multi-color upper background palette + lower-center foreground palette + top-down BFS reachability
     * + morphological open/close + largest lower-connected component filter.
     */
    private static ContourData segmentPhotoContour(String source, Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int total = w * h;
        int[] pixels = new int[total];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        // Convert to perceptual opponent color space (Y*0.65, Cb, Cr) so sky brightness gradients don't fool us
        float[] c0 = new float[total];
        float[] c1 = new float[total];
        float[] c2 = new float[total];
        for (int i = 0; i < total; i++) {
            int p = pixels[i];
            float r = Color.red(p);
            float g = Color.green(p);
            float b = Color.blue(p);
            c0[i] = (0.299f * r + 0.587f * g + 0.114f * b) * 0.65f;
            c1[i] = (b - (0.299f * r + 0.587f * g + 0.114f * b)) * 0.90f;
            c2[i] = (r - (0.299f * r + 0.587f * g + 0.114f * b)) * 0.90f;
        }

        // 1. Sample upper background border (top strip + upper left/right margins) -> 8 representative colors
        List<Integer> bgSamples = new ArrayList<>(w * 20);
        int topBandEnd = Math.max(2, Math.round(0.14f * h));
        int sideBandEnd = Math.max(topBandEnd, Math.round(0.30f * h));
        int sideW = Math.max(2, Math.round(0.12f * w));
        for (int y = Math.max(1, Math.round(0.02f * h)); y < topBandEnd; y += 2) {
            for (int x = 0; x < w; x += 2) bgSamples.add(y * w + x);
        }
        for (int y = topBandEnd; y < sideBandEnd; y += 2) {
            for (int x = 0; x < sideW; x += 2) bgSamples.add(y * w + x);
            for (int x = w - sideW; x < w; x += 2) bgSamples.add(y * w + x);
        }
        float[][] bgPal = buildPalette(bgSamples, c0, c1, c2, 8);

        // Distance of every pixel to nearest upper-background color
        float[] bgDist = new float[total];
        for (int i = 0; i < total; i++) {
            bgDist[i] = minPaletteDist(c0[i], c1[i], c2[i], bgPal);
        }

        // Measure intrinsic background color variance in the top band (handles foliage/clouds/bokeh!)
        float[] topDists = new float[bgSamples.size()];
        for (int k = 0; k < bgSamples.size(); k++) topDists[k] = bgDist[bgSamples.get(k)];
        Arrays.sort(topDists);
        float bgNoise = topDists.length > 0 ? topDists[(int) (topDists.length * 0.85f)] : 12f;
        float bgThresh = Math.max(26f, bgNoise * 1.85f + 14f);

        // 2. Sample central-lower foreground region (where people/objects stand) for pixels differing from background
        List<Integer> fgSamples = new ArrayList<>();
        int fgY0 = Math.round(0.50f * h);
        int fgY1 = Math.round(0.86f * h);
        int fgX0 = Math.round(0.24f * w);
        int fgX1 = Math.round(0.76f * w);
        for (int y = fgY0; y < fgY1; y += 2) {
            for (int x = fgX0; x < fgX1; x += 2) {
                int idx = y * w + x;
                if (bgDist[idx] > bgThresh * 0.85f) fgSamples.add(idx);
            }
        }
        float[][] fgPal = fgSamples.size() >= 12 ? buildPalette(fgSamples, c0, c1, c2, 6) : null;

        // 3. Build foreground barrier mask (color contrast + local edge contrast)
        boolean[] barrier = new boolean[total];
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int idx = y * w + x;
                float bd = bgDist[idx];
                float edge = Math.abs(c0[idx + 1] - c0[idx - 1]) + Math.abs(c0[idx + w] - c0[idx - w])
                        + Math.abs(c1[idx + 1] - c1[idx - 1]) + Math.abs(c1[idx + w] - c1[idx - w])
                        + Math.abs(c2[idx + 1] - c2[idx - 1]) + Math.abs(c2[idx + w] - c2[idx - w]);

                boolean isFg;
                if (fgPal != null) {
                    float fd = minPaletteDist(c0[idx], c1[idx], c2[idx], fgPal);
                    isFg = (bd > bgThresh && fd < bd * 1.15f) || (bd > bgThresh * 0.72f && edge > 30f && fd < bd);
                } else {
                    isFg = bd > bgThresh || (bd > bgThresh * 0.75f && edge > 34f);
                }
                barrier[idx] = isFg;
            }
        }

        // 4. Top-down BFS from top rows (y = 0..2): anything reachable without crossing foreground is sky/background
        boolean[] bgReachable = new boolean[total];
        int[] queue = new int[total];
        int head = 0, tail = 0;
        for (int y = 0; y < Math.min(3, h); y++) {
            for (int x = 0; x < w; x++) {
                int idx = y * w + x;
                if (!barrier[idx] && !bgReachable[idx]) {
                    bgReachable[idx] = true;
                    queue[tail++] = idx;
                }
            }
        }
        while (head < tail) {
            int cur = queue[head++];
            int cx = cur % w;
            int cy = cur / w;
            if (cx > 0) {
                int n = cur - 1;
                if (!bgReachable[n] && !barrier[n]) { bgReachable[n] = true; queue[tail++] = n; }
            }
            if (cx + 1 < w) {
                int n = cur + 1;
                if (!bgReachable[n] && !barrier[n]) { bgReachable[n] = true; queue[tail++] = n; }
            }
            if (cy > 0) {
                int n = cur - w;
                if (!bgReachable[n] && !barrier[n]) { bgReachable[n] = true; queue[tail++] = n; }
            }
            if (cy + 1 < h) {
                int n = cur + w;
                if (!bgReachable[n] && !barrier[n]) { bgReachable[n] = true; queue[tail++] = n; }
            }
        }

        boolean[] fgMask = new boolean[total];
        for (int i = 0; i < total; i++) fgMask[i] = !bgReachable[i];

        // 5. Morphological opening (removes isolated wires/speckles) then closing (fills head/shirt highlights)
        fgMask = dilate3(erode3(fgMask, w, h), w, h);
        fgMask = erode3(dilate3(fgMask, w, h), w, h);

        // 6. Keep only connected foreground components anchored in the lower 55% of the screen
        boolean[] mainFg = filterMainForeground(fgMask, w, h);

        // 7. Extract 1D top contour starting below status-bar strip (y >= 0.14*h)
        float[] raw = new float[CONTOUR_SAMPLES];
        Arrays.fill(raw, 0.85f);
        int scanY0 = Math.max(1, Math.round(0.14f * h));
        int scanY1 = Math.min(h - 1, Math.round(0.85f * h));
        for (int i = 0; i < CONTOUR_SAMPLES; i++) {
            int x = Math.max(0, Math.min(w - 1, Math.round((i / (float) (CONTOUR_SAMPLES - 1)) * (w - 1))));
            for (int y = scanY0; y < scanY1; y++) {
                if (mainFg[y * w + x]) {
                    raw[i] = y / (float) h;
                    break;
                }
            }
        }
        return new ContourData(source, smoothContour7(raw));
    }

    /** Greedy farthest-point palette builder (fast k-centers without random seed flakiness). */
    private static float[][] buildPalette(List<Integer> samples, float[] c0, float[] c1, float[] c2, int kMax) {
        if (samples.isEmpty()) return new float[][]{{0f, 0f, 0f}};
        int count = Math.min(kMax, samples.size());
        float[][] pal = new float[count][3];
        int first = samples.get(samples.size() / 2);
        pal[0][0] = c0[first]; pal[0][1] = c1[first]; pal[0][2] = c2[first];
        int built = 1;

        for (int k = 1; k < count; k++) {
            int bestIdx = -1;
            float bestDist = -1f;
            for (int s : samples) {
                float d = Float.MAX_VALUE;
                for (int p = 0; p < built; p++) {
                    float d0 = c0[s] - pal[p][0];
                    float d1 = c1[s] - pal[p][1];
                    float d2 = c2[s] - pal[p][2];
                    float dist = d0 * d0 + d1 * d1 + d2 * d2;
                    if (dist < d) d = dist;
                }
                if (d > bestDist) {
                    bestDist = d;
                    bestIdx = s;
                }
            }
            if (bestIdx < 0 || bestDist < 100f) break;
            pal[built][0] = c0[bestIdx]; pal[built][1] = c1[bestIdx]; pal[built][2] = c2[bestIdx];
            built++;
        }
        return built == count ? pal : Arrays.copyOf(pal, built);
    }

    private static float minPaletteDist(float v0, float v1, float v2, float[][] pal) {
        float bestSq = Float.MAX_VALUE;
        for (float[] p : pal) {
            float d0 = v0 - p[0];
            float d1 = v1 - p[1];
            float d2 = v2 - p[2];
            float sq = d0 * d0 + d1 * d1 + d2 * d2;
            if (sq < bestSq) bestSq = sq;
        }
        return (float) Math.sqrt(bestSq);
    }

    private static boolean[] erode3(boolean[] src, int w, int h) {
        boolean[] out = new boolean[w * h];
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int idx = y * w + x;
                if (src[idx] && src[idx - 1] && src[idx + 1] && src[idx - w] && src[idx + w]) {
                    out[idx] = true;
                }
            }
        }
        return out;
    }

    private static boolean[] dilate3(boolean[] src, int w, int h) {
        boolean[] out = new boolean[w * h];
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int idx = y * w + x;
                if (src[idx] || src[idx - 1] || src[idx + 1] || src[idx - w] || src[idx + w]) {
                    out[idx] = true;
                }
            }
        }
        return out;
    }

    /** Keeps connected foreground blobs touching y >= 0.45*h with area >= 1.2% of image. */
    private static boolean[] filterMainForeground(boolean[] fg, int w, int h) {
        int total = w * h;
        boolean[] visited = new boolean[total];
        boolean[] keep = new boolean[total];
        int[] queue = new int[total];
        int minArea = Math.max(20, Math.round(total * 0.012f));
        int anchorY = Math.round(0.45f * h);

        for (int i = 0; i < total; i++) {
            if (!fg[i] || visited[i]) continue;
            int head = 0, tail = 0;
            visited[i] = true;
            queue[tail++] = i;
            boolean touchesLower = false;
            while (head < tail) {
                int cur = queue[head++];
                int cx = cur % w;
                int cy = cur / w;
                if (cy >= anchorY) touchesLower = true;
                if (cx > 0 && fg[cur - 1] && !visited[cur - 1]) { visited[cur - 1] = true; queue[tail++] = cur - 1; }
                if (cx + 1 < w && fg[cur + 1] && !visited[cur + 1]) { visited[cur + 1] = true; queue[tail++] = cur + 1; }
                if (cy > 0 && fg[cur - w] && !visited[cur - w]) { visited[cur - w] = true; queue[tail++] = cur - w; }
                if (cy + 1 < h && fg[cur + w] && !visited[cur + w]) { visited[cur + w] = true; queue[tail++] = cur + w; }
            }
            if (touchesLower && tail >= minArea) {
                for (int k = 0; k < tail; k++) keep[queue[k]] = true;
            }
        }
        return keep;
    }

    private static Bitmap toSoftBitmap(Bitmap src, int maxWidth) {
        if (src == null || src.isRecycled() || src.getWidth() < 16 || src.getHeight() < 16) return null;
        try {
            Bitmap readable = src;
            boolean copied = false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && src.getConfig() == Bitmap.Config.HARDWARE) {
                readable = src.copy(Bitmap.Config.ARGB_8888, false);
                copied = true;
            }
            if (readable == null) return null;
            Bitmap small = readable.getWidth() <= maxWidth ? readable
                    : Bitmap.createScaledBitmap(
                            readable,
                            maxWidth,
                            Math.max(1, Math.round(readable.getHeight() * (maxWidth / (float) readable.getWidth()))),
                            true);
            if (copied && small != readable) readable.recycle();
            return small;
        } catch (Throwable t) {
            HookEntry.log("toSoftBitmap", t);
            return null;
        }
    }

    private static boolean looksLikeSubjectCutout(Bitmap b) {
        int w = b.getWidth();
        int h = b.getHeight();
        if (w < 16 || h < 16) return false;
        int transparentTop = 0;
        int opaqueBody = 0;
        for (int i = 1; i <= 8; i++) {
            int x = (w * i) / 9;
            if (Color.alpha(b.getPixel(x, h / 20)) < 32) transparentTop++;
            if (Color.alpha(b.getPixel(x, (h * 2) / 3)) > 128) opaqueBody++;
        }
        return transparentTop >= 5 && opaqueBody >= 1;
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
