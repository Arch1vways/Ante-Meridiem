package dev.antemeridiem;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.DisplayMetrics;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Expands OriginOS's depth-effect (foreground cutout) hit zone from the hardcoded stock clock rect
 * ({@code TimeProtoHelper.getTimeDofRectF} / {@code NativeResMgr.nativeSetClockDofRect}) to the
 * actual rendered clock font bounds (Big Clock, Analog Clock, or scaled/custom-font Digital Clock).
 *
 * <p>On OriginOS 6/7, {@code libThemeProcess.so} ({@code VAGThemeComposition::calOS50ThemeDofIsTimeDofOn})
 * decides whether a segmented wallpaper foreground subject can overlap the clock strictly by testing
 * overlap against the {@code clockDofRect} provided by {@code TimeProtoHelper} → {@code NativeResMgr}.
 * Replacing that hardcoded small stock box with the live clock font bounding box lets foreground objects
 * cut out cleanly whenever they touch the clock font anywhere on screen.
 *
 * <p>Hook-side only: never referenced by {@link MainActivity}, {@link FontStore}, {@link FontsProvider},
 * or {@link HyperBigClock}.
 */
final class DepthEffectHook {
    static final String TIME_PROTO_HELPER =
            "com.vivo.systemuiplugin.keyguard.settings.preview.time.TimeProtoHelper";
    static final String THEME_BRIDGE =
            "com.vivo.systemuiplugin.keyguard.theme.ThemeBridge";
    static final String NATIVE_RES_MGR =
            "com.vivo.themeprocess.vag.common.NativeResMgr";
    static final String VIEW_PROXY =
            "com.vivo.themeprocess.vag.common.ViewProxy";

    /** Small outward touch margin as a share of screen width so grazing glyph edges passes >0.1% overlap. */
    private static final float TOUCH_PAD_SHARE = 0.008f;
    private static final int SYNC_DELTA_PX = 8;

    private static final Set<ClassLoader> PLUGIN_SEEN =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<ClassLoader> THEME_SEEN =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private static final ThreadLocal<Boolean> SYNCING = ThreadLocal.withInitial(() -> false);

    private static volatile RectF liveClockRect;
    private static volatile int liveModeKey;
    private static volatile boolean individuationActive;
    private static volatile Rect lastNativeRect;
    private static volatile int lastScreenRange = Integer.MIN_VALUE;
    private static volatile int lastScreenOrientation = Integer.MIN_VALUE;
    private static volatile Method nativeSetClockDofRectMethod;
    private static volatile Method nativeSetClockCoreDofRectMethod;
    private static volatile WeakReference<Object> activeViewProxy = new WeakReference<>(null);
    private static volatile WeakReference<Object> activeThemeBridge = new WeakReference<>(null);
    private static volatile int lastBridgeArg1 = Integer.MIN_VALUE;
    private static volatile int lastBridgeArg2 = Integer.MIN_VALUE;

    private DepthEffectHook() { }

    // ------------------------------------------------------------------ installation

    /** Installs plugin-side hooks inside {@code com.vivo.systemuiplugin}'s ClassLoader. */
    static void installPlugin(ClassLoader cl) {
        if (cl == null || !PLUGIN_SEEN.add(cl)) return;
        hookTimeProtoHelper(cl);
        hookThemeBridge(cl);
        VideoDepthLayers.install(cl);
    }

    /** Installs Themes-side hooks inside {@code com.bbk.theme}'s ClassLoader. */
    static void installTheme(ClassLoader cl) {
        if (cl == null || !THEME_SEEN.add(cl)) return;
        hookNativeResMgr(cl);
        hookViewProxy(cl);
    }

    private static void hookTimeProtoHelper(ClassLoader cl) {
        Class<?> helper = find(cl, TIME_PROTO_HELPER);
        if (helper == null) return;
        try {
            HookEntry.interceptMethods(helper, "getTimeDofRectF", chain -> {
                Object result = chain.proceed();
                if (!(result instanceof RectF)) return result;
                try {
                    List<Object> args = chain.getArgs();
                    if (args.size() >= 2 && isIndividuationStyleData(args.get(1))) {
                        individuationActive = true;
                        return result;
                    }
                    if (args.size() >= 2 && isClassicStyleData(args.get(1))) {
                        individuationActive = false;
                    }
                    Context ctx = !args.isEmpty() && args.get(0) instanceof Context ? (Context) args.get(0) : null;
                    boolean isOtherScreen = args.size() >= 3 && Boolean.TRUE.equals(args.get(2));
                    RectF resolved = resolveClockDofRectF(ctx, (RectF) result, isOtherScreen);
                    if (resolved != null && !resolved.isEmpty()) return resolved;
                } catch (Throwable t) {
                    HookEntry.log("dof getTimeDofRectF", t);
                }
                return result;
            });
        } catch (Throwable t) {
            HookEntry.log("hook TimeProtoHelper.getTimeDofRectF", t);
        }
    }

    private static void hookThemeBridge(ClassLoader cl) {
        Class<?> bridge = find(cl, THEME_BRIDGE);
        if (bridge == null) return;
        try {
            HookEntry.interceptMethods(bridge, "notifyTimeDofRect", chain -> {
                Object[] args = chain.getArgs().toArray();
                try {
                    activeThemeBridge = new WeakReference<>(chain.getThisObject());
                    if (args.length >= 3 && args[1] instanceof Integer && args[2] instanceof Integer) {
                        lastBridgeArg1 = (Integer) args[1];
                        lastBridgeArg2 = (Integer) args[2];
                    }
                    if (!SYNCING.get() && args.length >= 1 && args[0] instanceof RectF) {
                        RectF resolved = resolveClockDofRectF(HookEntry.appContext(), (RectF) args[0], false);
                        if (resolved != null && !resolved.isEmpty()) {
                            args[0] = resolved;
                            return chain.proceed(args);
                        }
                    }
                } catch (Throwable t) {
                    HookEntry.log("dof notifyTimeDofRect", t);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            HookEntry.log("hook ThemeBridge.notifyTimeDofRect", t);
        }
    }

    private static void hookNativeResMgr(ClassLoader cl) {
        Class<?> mgr = find(cl, NATIVE_RES_MGR);
        if (mgr == null) return;
        try {
            Method m = mgr.getDeclaredMethod("nativeSetClockDofRect", int.class, int.class, Rect.class);
            m.setAccessible(true);
            nativeSetClockDofRectMethod = m;
            HookEntry.intercept(m, chain -> {
                Object[] args = chain.getArgs().toArray();
                try {
                    if (args.length >= 3 && args[0] instanceof Integer && args[1] instanceof Integer) {
                        lastScreenRange = (Integer) args[0];
                        lastScreenOrientation = (Integer) args[1];
                        Rect incoming = args[2] instanceof Rect ? (Rect) args[2] : null;
                        if (!SYNCING.get()) {
                            Rect resolved = resolveClockDofRect(HookEntry.appContext(), incoming);
                            if (resolved != null && !resolved.isEmpty()) {
                                lastNativeRect = new Rect(resolved);
                                args[2] = resolved;
                                return chain.proceed(args);
                            }
                        }
                        if (incoming != null && !incoming.isEmpty()) {
                            lastNativeRect = new Rect(incoming);
                        }
                    }
                } catch (Throwable t) {
                    HookEntry.log("dof nativeSetClockDofRect", t);
                }
                return chain.proceed();
            });
        } catch (Throwable t) {
            HookEntry.log("hook NativeResMgr.nativeSetClockDofRect", t);
        }
        try {
            Method core = mgr.getDeclaredMethod("nativeSetClockCoreDofRect", int.class, int.class, Rect[].class);
            core.setAccessible(true);
            nativeSetClockCoreDofRectMethod = core;
            HookEntry.intercept(core, chain -> {
                Object[] args = chain.getArgs().toArray();
                try {
                    if (!SYNCING.get() && args.length >= 3 && args[2] instanceof Rect[]) {
                        Rect[] existing = (Rect[]) args[2];
                        Rect base = unionOf(existing);
                        Rect resolved = resolveClockDofRect(HookEntry.appContext(), base);
                        if (resolved != null && !resolved.isEmpty()) {
                            args[2] = new Rect[]{resolved};
                            return chain.proceed(args);
                        }
                    }
                } catch (Throwable t) {
                    HookEntry.log("dof nativeSetClockCoreDofRect", t);
                }
                return chain.proceed();
            });
        } catch (Throwable ignored) {
            // OriginOS 6 builds without OS70 core-rect JNI method
        }
    }

    private static void hookViewProxy(ClassLoader cl) {
        Class<?> proxy = find(cl, VIEW_PROXY);
        if (proxy == null) return;
        try {
            HookEntry.interceptMethods(proxy, "judgeDeepState", chain -> {
                try {
                    Object self = chain.getThisObject();
                    if (self != null) activeViewProxy = new WeakReference<>(self);
                } catch (Throwable ignored) { }
                return chain.proceed();
            });
        } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------------ live updates & rect calculation

    /** Called by {@link ClockLayout} whenever the live non-AOD clock bounds are measured in full-screen px. */
    static void recordLiveClockBounds(RectF fullScreenRect) {
        if (fullScreenRect == null || fullScreenRect.width() <= 1f || fullScreenRect.height() <= 1f) return;
        int mode = currentModeKey();
        liveClockRect = new RectF(fullScreenRect);
        liveModeKey = mode;
        syncNativeIfNeeded(HookEntry.appContext());
    }

    /** Called when Big Clock, Analog, or Digital layout settings change. */
    static void onClockSettingsChanged() {
        int mode = currentModeKey();
        if (liveModeKey != mode) {
            liveClockRect = null;
        }
        syncNativeIfNeeded(HookEntry.appContext());
    }

    /**
     * Resolves the clock depth-effect {@link RectF} in full-screen pixels for the current clock layout.
     * Prefers the live measured glyph ink bounds when available, falling back to exact analytical bounds
     * for Big Clock, Analog Clock, and scaled/adaptive Digital Clock before the first layout pass.
     */
    static RectF resolveClockDofRectF(Context context, RectF stockRect, boolean isOtherScreen) {
        if (individuationActive) {
            return stockRect != null ? new RectF(stockRect) : null;
        }
        Context ctx = context != null ? context : HookEntry.appContext();
        AnalogClock.ensureLoaded(ctx);

        int screenW = 0, screenH = 0;
        if (ctx != null && ctx.getResources() != null) {
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
                screenW = Math.min(dm.widthPixels, dm.heightPixels);
                screenH = Math.max(dm.widthPixels, dm.heightPixels);
            }
        }
        if (screenW <= 0 || screenH <= 0) {
            if (stockRect != null && !stockRect.isEmpty()) return new RectF(stockRect);
            return stockRect;
        }

        RectF candidate = null;
        int mode = currentModeKey();

        // 1. Prefer exact live rendered glyph ink bounds from the attached lock/editor clock view.
        if (!isOtherScreen) {
            RectF live = liveModeKey == mode ? liveClockRect : null;
            if (live == null) {
                RectF measured = ClockLayout.measureLiveClockRect();
                if (measured != null && !measured.isEmpty()) {
                    liveClockRect = new RectF(measured);
                    liveModeKey = mode;
                    live = measured;
                }
            }
            if (live != null && !live.isEmpty()) {
                candidate = new RectF(live);
            }
        }

        // 2. Analytical bounds before first layout (or for foldable secondary display).
        if (candidate == null) {
            if (HyperBigClock.enabled) {
                Typeface neumatic = HyperBigClockHook.loadFont(ctx, HyperBigClock.FONT_NEUMATIC_ID);
                Typeface heading = HyperBigClockHook.loadFont(ctx, HyperBigClock.FONT_HEADING_ID);
                candidate = HyperBigClock.clockRectForScreen(screenW, screenH,
                        HyperBigClock.style, HyperBigClock.scale, !ClockLayout.dateHidden, neumatic, heading);
            } else if (AnalogClock.analog) {
                float dial = screenW * AnalogClock.DIAL * (AnalogClock.clampScale(AnalogClock.scale) / 100f);
                float cx = stockRect != null && !stockRect.isEmpty() ? stockRect.centerX() : screenW / 2f;
                float top = stockRect != null && !stockRect.isEmpty() ? stockRect.top : screenH * 0.14f;
                float left = Math.max(0f, Math.min(screenW - dial, cx - dial / 2f));
                float clampedTop = Math.max(0f, Math.min(screenH - dial, top));
                candidate = new RectF(left, clampedTop, Math.min(screenW, left + dial),
                        Math.min(screenH, clampedTop + dial));
            } else if (stockRect != null && !stockRect.isEmpty()) {
                float scale = ClockLayout.clampScale(ClockLayout.digitalScale) / 100f;
                if (AdaptiveClock.isActive()) scale *= 1.5f;
                if (Math.abs(scale - 1f) > 0.01f) {
                    float newW = Math.min(screenW * 0.94f, stockRect.width() * scale);
                    float newH = Math.min(screenH * 0.70f, stockRect.height() * scale);
                    float cx = stockRect.centerX();
                    float left = Math.max(0f, Math.min(screenW - newW, cx - newW / 2f));
                    float top = Math.max(0f, stockRect.top);
                    candidate = new RectF(left, top, Math.min(screenW, left + newW),
                            Math.min(screenH, top + newH));
                } else {
                    candidate = new RectF(stockRect);
                }
            }
        }

        if (candidate == null || candidate.isEmpty()) {
            return stockRect != null ? new RectF(stockRect) : null;
        }
        return padAndClamp(candidate, screenW, screenH);
    }

    static Rect resolveClockDofRect(Context context, Rect stockRect) {
        RectF stockF = stockRect != null && !stockRect.isEmpty() ? new RectF(stockRect) : null;
        RectF resolved = resolveClockDofRectF(context, stockF, false);
        if (resolved == null || resolved.isEmpty()) return stockRect;
        return toRect(resolved);
    }

    private static boolean isIndividuationStyleData(Object styleData) {
        Integer type = readStyleType(styleData);
        return type != null && type == 1;
    }

    private static boolean isClassicStyleData(Object styleData) {
        Integer type = readStyleType(styleData);
        return type != null && type == 0;
    }

    private static Integer readStyleType(Object styleData) {
        if (styleData == null) return null;
        try {
            Object v = styleData.getClass().getMethod("getStyleType").invoke(styleData);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) { }
        return null;
    }

    private static RectF padAndClamp(RectF rect, int screenW, int screenH) {
        float pad = Math.max(4f, screenW * TOUCH_PAD_SHARE);
        float left = Math.max(0f, rect.left - pad);
        float top = Math.max(0f, rect.top - pad);
        float right = Math.min(screenW, rect.right + pad);
        float bottom = Math.min(screenH, rect.bottom + pad);
        if (right <= left || bottom <= top) return new RectF(rect);
        return new RectF(left, top, right, bottom);
    }

    private static Rect toRect(RectF r) {
        return new Rect(Math.round(r.left), Math.round(r.top), Math.round(r.right), Math.round(r.bottom));
    }

    private static Rect unionOf(Rect[] rects) {
        if (rects == null || rects.length == 0) return null;
        Rect u = null;
        for (Rect r : rects) {
            if (r == null || r.isEmpty()) continue;
            if (u == null) u = new Rect(r);
            else u.union(r);
        }
        return u;
    }

    private static void syncNativeIfNeeded(Context ctx) {
        Method setDof = nativeSetClockDofRectMethod;
        int range = lastScreenRange;
        int orient = lastScreenOrientation;
        if (setDof == null || range == Integer.MIN_VALUE || orient == Integer.MIN_VALUE) return;

        RectF resolvedF = resolveClockDofRectF(ctx,
                lastNativeRect != null ? new RectF(lastNativeRect) : null, false);
        if (resolvedF == null || resolvedF.isEmpty()) return;
        Rect resolved = toRect(resolvedF);
        Rect prev = lastNativeRect;
        if (prev != null && !differsSignificantly(prev, resolved)) return;

        if (SYNCING.get()) return;
        SYNCING.set(true);
        try {
            lastNativeRect = new Rect(resolved);
            setDof.invoke(null, range, orient, resolved);
            Method setCore = nativeSetClockCoreDofRectMethod;
            if (setCore != null) {
                try {
                    setCore.invoke(null, range, orient, new Rect[]{resolved});
                } catch (Throwable ignored) { }
            }
            Object bridge = activeThemeBridge.get();
            if (bridge != null && lastBridgeArg1 != Integer.MIN_VALUE && lastBridgeArg2 != Integer.MIN_VALUE) {
                try {
                    Method notify = bridge.getClass().getDeclaredMethod("notifyTimeDofRect",
                            RectF.class, int.class, int.class);
                    notify.setAccessible(true);
                    notify.invoke(bridge, resolvedF, lastBridgeArg1, lastBridgeArg2);
                } catch (Throwable ignored) { }
            }
            Object proxy = activeViewProxy.get();
            if (proxy != null) {
                try {
                    Method judge = proxy.getClass().getDeclaredMethod("judgeDeepState");
                    judge.setAccessible(true);
                    judge.invoke(proxy);
                } catch (Throwable ignored) { }
            }
        } catch (Throwable t) {
            HookEntry.log("dof sync", t);
        } finally {
            SYNCING.set(false);
        }
    }

    private static boolean differsSignificantly(Rect a, Rect b) {
        return Math.abs(a.left - b.left) > SYNC_DELTA_PX
                || Math.abs(a.top - b.top) > SYNC_DELTA_PX
                || Math.abs(a.right - b.right) > SYNC_DELTA_PX
                || Math.abs(a.bottom - b.bottom) > SYNC_DELTA_PX;
    }

    private static int currentModeKey() {
        int key = 17;
        key = 31 * key + (HyperBigClock.enabled ? 1 : 0);
        key = 31 * key + HyperBigClock.style;
        key = 31 * key + HyperBigClock.scale;
        key = 31 * key + (ClockLayout.dateHidden ? 1 : 0);
        key = 31 * key + (AnalogClock.analog ? 1 : 0);
        key = 31 * key + AnalogClock.scale;
        key = 31 * key + ClockLayout.digitalScale;
        key = 31 * key + (AdaptiveClock.isActive() ? 1 : 0);
        return key;
    }

    private static Class<?> find(ClassLoader cl, String name) {
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Package-private test reset helper. */
    static void resetForTest() {
        liveClockRect = null;
        liveModeKey = 0;
        lastNativeRect = null;
        lastScreenRange = Integer.MIN_VALUE;
        lastScreenOrientation = Integer.MIN_VALUE;
        nativeSetClockDofRectMethod = null;
        nativeSetClockCoreDofRectMethod = null;
        activeViewProxy = new WeakReference<>(null);
        activeThemeBridge = new WeakReference<>(null);
        lastBridgeArg1 = Integer.MIN_VALUE;
        lastBridgeArg2 = Integer.MIN_VALUE;
    }
}
