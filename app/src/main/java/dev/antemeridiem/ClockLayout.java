package dev.antemeridiem;

import android.appwidget.AppWidgetHostView;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hide the plugin's date or give it the clock's font. Digital clock geometry belongs entirely to vivo.
 *
 * <p>All view state is main-thread-only. A layout/attachment change rebuilds the date bindings; pre-draw only checks
 * those bindings. Each window has one listener and each date retains its own clock source, including when the lock
 * screen and AOD share a window. Weak bindings and removable listeners let discarded plugin views be collected.
 */
final class ClockLayout {
    static final String KEY_DATE_HIDDEN = "date_hidden", KEY_DATE_FONT = "date_font",
            KEY_DIGITAL_SCALE = "digital_scale", KEY_LOCK_ICON_HIDDEN = "lock_icon_hidden";
    static final int MIN_DIGITAL_SCALE = 50, MAX_DIGITAL_SCALE = 150, DEFAULT_DIGITAL_SCALE = 100;
    private static final float ADAPTIVE_BASE_SCALE = 1.5f;
    private static final String VIVO = "com.vivo.";
    private static final float WIDGET_GAP_DP = 8f, ADAPTIVE_WIDGET_GAP_DP = 12f, ANALOG_WIDGET_GAP_DP = 5f,
            PUSH_TOLERANCE_DP = 4f, PUSH_MAX_TOP = 0.8f, PUSH_MAX_BOTTOM = 0.92f;
    static volatile boolean dateHidden, dateFont, lockIconHidden;
    static volatile int digitalScale = DEFAULT_DIGITAL_SCALE;
    private static boolean lastAnalogMode;

    private static final Set<Object> COMPONENTS = weakSet();
    private static final Set<View> AOD_ROOTS = weakSet(), LISTENING = weakSet(), HIDDEN = weakSet(),
            LOCK_ICON_VIEWS = weakSet(), LOCK_ICON_HIDDEN = weakSet(),
            BIG_CLOCK_HIDDEN = weakSet(), FORCED_DOF_VIEWS = weakSet(), BIG_CLOCK_NON_OVERLAPPING = weakSet(),
            AOD_FADE_SCHEDULED = weakSet();
    private static final Set<Object> DOF_FRONT_READY = weakSet();
    private static final Map<Object, Float> DOF_AOD_BG_ALPHA = new WeakHashMap<>();
    private static final Map<TextView, Float> FORCED_DIGITAL_DOF_ALPHA = new WeakHashMap<>();
    private static final Map<View, WeakReference<View>> AOD_BG_TOP_CACHE = new WeakHashMap<>();
    private static final Map<View, WeakReference<View>> TOOLS_VIEW_CACHE = new WeakHashMap<>();
    private static final Map<View, WeakReference<View>> WIDGET_CARD_CACHE = new WeakHashMap<>();
    private static final Map<View, List<WeakReference<View>>> HOST_WIDGETS_CACHE = new WeakHashMap<>();
    private static final WeakReference<View> NO_VIEW_REF = new WeakReference<>(null);
    private static final long GLOBAL_LAYOUT_RESCAN_THROTTLE_MS = 350L;
    private static final Map<View, Watcher> WATCHERS = new WeakHashMap<>();
    private static final Map<TextView, FontState> FONTS = new WeakHashMap<>();
    private static final Map<TextView, SizeState> CLOCK_SIZES = new WeakHashMap<>();
    private static final Map<TextView, float[]> BIG_CLOCK_SHIFT = new WeakHashMap<>();
    private static final Map<View, float[]> BIG_CLOCK_WIDGET_SHIFT = new WeakHashMap<>();
    private static final Map<View, float[]> DIGITAL_WIDGET_SHIFT = new WeakHashMap<>();
    private static final Map<View, NativeBlurState> NATIVE_BLUR_STATE = new WeakHashMap<>();
    private static final Map<View, float[]> BIG_CLOCK_TIMEVIEW_TRANSFORM = new WeakHashMap<>();
    private static final Map<ViewGroup, boolean[]> BIG_CLOCK_CLIP = new WeakHashMap<>();
    private static final Map<View, int[]> BIG_CLOCK_MARGINS = new WeakHashMap<>();
    private static final Map<View, ViewGroup.LayoutParams> BIG_CLOCK_TIMEVIEW_LP = new WeakHashMap<>();
    private static final Map<View, int[]> BIG_CLOCK_CONTAINER = new WeakHashMap<>();
    private static final Map<View, int[]> PUSHED = new WeakHashMap<>();
    private static final Map<View, int[]> CLOCK_GAP_PUSHED = new WeakHashMap<>();
    // Field objects refer back to their declaring class; weak keys alone would still retain the class loader.
    private static final Map<Class<?>, WeakReference<Fields>> FIELDS = new WeakHashMap<>();
    private static final Map<Resources, Map<Integer, String>> NAMES = new WeakHashMap<>();
    private static final Map<Resources, Map<Integer, String>> ENTRY_NAMES = new WeakHashMap<>();
    private static final AtomicBoolean POSTED = new AtomicBoolean();
    private static final RectF AOD_ANIM_BOX = new RectF();
    private static boolean applying;

    private static final Runnable APPLY = () -> {
        POSTED.set(false);
        applyAll();
    };
    private static final View.OnAttachStateChangeListener ATTACH = new View.OnAttachStateChangeListener() {
        @Override public void onViewAttachedToWindow(View v) {
            if (onMain()) applyAll();
            else schedule();
        }

        @Override public void onViewDetachedFromWindow(View v) {
            Watcher old = WATCHERS.remove(v);
            if (old != null) old.remove();
            schedule();
        }
    };

    private ClockLayout() { }

    // ------------------------------------------------------------------ settings and triggers

    static int clampScale(int percent) {
        return Math.max(MIN_DIGITAL_SCALE, Math.min(MAX_DIGITAL_SCALE, percent));
    }

    static void update(boolean hideDate, boolean clockFontOnDate) {
        update(hideDate, clockFontOnDate, DEFAULT_DIGITAL_SCALE, lockIconHidden);
    }

    static void update(boolean hideDate, boolean clockFontOnDate, int scalePercent) {
        update(hideDate, clockFontOnDate, scalePercent, lockIconHidden);
    }

    static void update(boolean hideDate, boolean clockFontOnDate, int scalePercent, boolean hideLockIcon) {
        if (!onMain()) {
            main().post(() -> update(hideDate, clockFontOnDate, scalePercent, hideLockIcon));
            return;
        }
        int clamped = clampScale(scalePercent);
        boolean dateHideChanged = hideDate != dateHidden;
        boolean dateFontChanged = clockFontOnDate != dateFont;
        boolean lockIconChanged = hideLockIcon != lockIconHidden;
        if (!dateHideChanged && !dateFontChanged && !lockIconChanged && clamped == digitalScale) return;
        dateHidden = hideDate;
        dateFont = clockFontOnDate;
        lockIconHidden = hideLockIcon;
        digitalScale = clamped;
        if ((dateHideChanged || dateFontChanged) && (HyperBigClock.enabled || CompactClock.enabled)) {
            AnalogClock.reapplyAll();
        }
        applyAll();
    }

    static void component(Object component) {
        if (component == null || isNativeResizableComponent(component)) return;
        if (!onMain()) {
            main().post(() -> component(component));
            return;
        }
        COMPONENTS.add(component);
        AdaptiveClock.inspectComponent(component);
        if (dateHidden || dateFont || lockIconHidden || AnalogClock.analog || HyperBigClock.enabled || CompactClock.enabled
                || HyperBigClock.frontHour || HyperBigClock.frontMinute
                || digitalScale != DEFAULT_DIGITAL_SCALE || AdaptiveClock.isActive()) {
            schedule();
        } else {
            main().post(() -> {
                try {
                    RectF r = measureLiveClockRect();
                    if (r != null && !r.isEmpty()) DepthEffectHook.recordLiveClockBounds(r);
                } catch (Throwable ignored) { }
            });
        }
    }

    static void aodRoot(View root) {
        if (root == null) return;
        if (!onMain()) {
            main().post(() -> aodRoot(root));
            return;
        }
        AOD_ROOTS.add(root);
        if (dateHidden || dateFont || HyperBigClock.enabled || CompactClock.enabled) schedule();
    }

    static void schedule() {
        if (POSTED.compareAndSet(false, true)) main().post(APPLY);
    }

    static void applyNow() {
        applyAll();
    }

    static void applyAll() {
        if (!onMain()) {
            schedule();
            return;
        }
        if (applying) return;
        if (POSTED.getAndSet(false)) main().removeCallbacks(APPLY);
        applying = true;
        try {
            boolean customLayout = AnalogClock.analog || HyperBigClock.enabled || CompactClock.enabled;
            boolean hideStockDate = dateHidden || HyperBigClock.enabled || CompactClock.enabled;
            boolean scaleActive = !customLayout && digitalScale != DEFAULT_DIGITAL_SCALE;
            boolean adaptiveActive = !customLayout && AdaptiveClock.isActive();
            boolean widgetAdapt = customLayout || scaleActive || adaptiveActive;
            boolean frontActive = !AnalogClock.analog && !CompactClock.enabled
                    && (HyperBigClock.frontHour || HyperBigClock.frontMinute);
            if (!hideStockDate && !dateFont && !lockIconHidden && !widgetAdapt && !frontActive) {
                restoreUnused(Collections.emptySet(), Collections.emptySet(), Collections.emptySet());
                releaseLockIconHidden();
                releaseBigClock();
                releaseCutoutFrontLayers(false);
                releaseAllPushed();
                releaseAllClockGapPushed();
                clear();
                return;
            }
            if (!lockIconHidden) releaseLockIconHidden();
            if (!HyperBigClock.enabled && !CompactClock.enabled) {
                releaseBigClock();
            }
            Map<View, Frame> frames = new IdentityHashMap<>();
            for (Object c : new ArrayList<>(COMPONENTS)) {
                try {
                    Fields f = fields(c.getClass());
                    List<TextView> clocks = new ArrayList<>(), primary = new ArrayList<>();
                    for (int i = 0; i < f.clocks.size(); i++) {
                        Object v = f.clocks.get(i).get(c);
                        if (!(v instanceof TextView) || clocks.contains(v)) continue;
                        clocks.add((TextView) v);
                        if (f.primary.get(i)) primary.add((TextView) v);
                    }
                    List<View> dates = new ArrayList<>();
                    for (Field field : f.dates) {
                        Object v = field.get(c);
                        if (v instanceof View) dates.add((View) v);
                    }
                    AdaptiveClock.bindComponentClocks(c, clocks);
                    layout(clocks, primary, dates, null, isNativeResizableComponent(c), frames);
                } catch (Throwable t) {
                    HookEntry.log("date component", t);
                }
            }
            for (View root : new ArrayList<>(AOD_ROOTS)) {
                try {
                    listen(root);
                    if (!root.isAttachedToWindow()) continue;
                    List<TextView> clocks = AnalogClock.aodTimes(root);
                    layout(clocks, clocks, Collections.emptyList(), root, false, frames);
                } catch (Throwable t) {
                    HookEntry.log("date AOD", t);
                }
            }
            Set<View> hidden = identitySet();
            Set<TextView> fonts = identitySet();
            Set<TextView> scaledClocks = identitySet();
            for (Frame frame : frames.values()) {
                for (Binding b : frame.dates) {
                    View date = b.date.get();
                    if (hideStockDate && date != null) hidden.add(date);
                    TextView clock = b.clock.get();
                    if (dateFont && clock != null && clock.getTypeface() != null) {
                        for (WeakReference<TextView> ref : b.texts) {
                            TextView text = ref.get();
                            if (text != null && text != clock) fonts.add(text);
                        }
                    }
                }
                for (WeakReference<TextView> ref : frame.clocks) {
                    TextView clock = ref.get();
                    if (clock != null && !frame.nativeResizableClocks.contains(clock)
                            && (scaleActive || (!customLayout && AdaptiveClock.isAdaptiveClockView(clock)))) {
                        scaledClocks.add(clock);
                    }
                }
            }
            restoreUnused(hidden, fonts, scaledClocks);
            if (!widgetAdapt) releaseAllPushed();
            for (View root : new ArrayList<>(WATCHERS.keySet())) {
                if (!frames.containsKey(root) || !root.isAttachedToWindow()) {
                    Watcher old = WATCHERS.remove(root);
                    if (old != null) old.remove();
                }
            }
            for (Map.Entry<View, Frame> entry : frames.entrySet()) {
                guard(entry.getKey(), entry.getValue());
                enforce(entry.getValue());
            }
        } finally {
            applying = false;
        }
    }

    // ------------------------------------------------------------------ discovery

    private static void layout(List<TextView> clocks, List<TextView> primary, List<View> knownDates, View aodScope,
            boolean nativeResizable, Map<View, Frame> frames) {
        for (View v : clocks) listen(v);
        for (View v : knownDates) listen(v);
        TextView first = firstAttached(primary);
        if (first == null) first = firstAttached(clocks);
        View anchor = first != null ? first : aodScope;
        if (anchor == null) {
            for (View d : knownDates) {
                if (d.isAttachedToWindow()) { anchor = d; break; }
            }
        }
        // The attach listener, rather than a permanent timer, handles a not-yet-attached component.
        if (anchor == null || !anchor.isAttachedToWindow()) return;
        View root = anchor.getRootView();
        Set<View> skip = identitySet(), holders = identitySet(), seen = identitySet();
        for (TextView clock : clocks) {
            skip.add(clock);
            for (ViewParent p = clock.getParent(); p instanceof View; p = p.getParent()) holders.add((View) p);
        }
        List<View> dates = new ArrayList<>();
        View scope = first != null ? first : anchor;
        boolean preserveInfoWidget = !HyperBigClock.enabled && !CompactClock.enabled;
        for (View d : knownDates) {
            if (d.getRootView() != root || skip.contains(d) || holders.contains(d)) continue;
            scope = commonAncestor(scope, d);
            // OriginOS 7 puts InfoWidgetContainer (CountDownWidget etc.) inside dateGroup:
            // on normal/analog/adaptive clocks keep dateGroup visible and hide only date TextViews;
            // on HyperOS Big Clock / Compact Clock hide the whole stock header including countdown.
            if (preserveInfoWidget && containsInfoWidget(d)) continue;
            if (!seen.add(d)) continue;
            dates.add(d);
        }
        if (aodScope != null) scope = aodScope;
        else if (first != null && (dates.isEmpty() || scope == root)) scope = pluginTop(first, root);
        scan(scope, skip, holders, dates, seen, 0, preserveInfoWidget);
        Frame frame = frames.get(root);
        if (frame == null) {
            frame = new Frame(root);
            frames.put(root, frame);
        }
        if (aodScope == null) {
            for (TextView clock : clocks) frame.addClock(clock, primary.contains(clock), nativeResizable);
            for (View d : dates) frame.addKnownDate(d);
        }
        for (View d : dates) frame.add(d, first);
    }

    private static TextView firstAttached(List<TextView> views) {
        TextView fallback = null;
        for (TextView v : views) {
            if (!v.isAttachedToWindow()) continue;
            if (v.isShown()) return v;
            if (fallback == null) fallback = v;
        }
        return fallback;
    }

    private static View commonAncestor(View a, View b) {
        Set<View> parents = identitySet();
        for (View v = a; v != null; v = parent(v)) parents.add(v);
        for (View v = b; v != null; v = parent(v)) if (parents.contains(v)) return v;
        return a;
    }

    private static View parent(View view) {
        ViewParent p = view.getParent();
        return p instanceof View ? (View) p : null;
    }

    /** Prefer the nearest clock container; stop at the host SystemUI hierarchy. */
    private static View pluginTop(View clock, View root) {
        View best = parent(clock);
        if (best == null) return clock;
        for (View v = best; v != null && v != root; v = parent(v)) {
            try {
                if (v.getId() != View.NO_ID
                        && v.getResources().getResourcePackageName(v.getId()).equals(HookEntry.SYSTEMUI)) break;
            } catch (Resources.NotFoundException ignored) { }
            String id = vivoId(v);
            if (id != null) {
                List<String> w = words(id);
                if (w.contains("time") || w.contains("clock")) return v;
            }
            if (v.getResources() != clock.getResources() && !v.getClass().getName().startsWith(VIVO)) break;
            best = v;
        }
        return best;
    }

    private static void scan(View v, Set<View> clocks, Set<View> holders, List<View> dates, Set<View> seen, int depth,
            boolean preserveInfoWidget) {
        if (v == null || depth > 48 || clocks.contains(v) || v.getVisibility() == View.GONE) return;
        if (!holders.contains(v)) {
            if (isNotificationSubtree(v) || isWidget(v)) return;
            if (isDate(v) && (!preserveInfoWidget || !containsInfoWidget(v))) {
                if (seen.add(v)) dates.add(v);
                return;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) {
                scan(group.getChildAt(i), clocks, holders, dates, seen, depth + 1, preserveInfoWidget);
            }
        }
    }

    /** True when {@code v} is a container holding OriginOS's above-clock {@code InfoWidgetContainer} (e.g. CountDownWidget). */
    static boolean containsInfoWidget(View v) {
        if (!(v instanceof ViewGroup)) return false;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View child = g.getChildAt(i);
            if ("InfoWidgetContainer".equals(child.getClass().getSimpleName())
                    || "info".equals(entryName(child))) {
                return true;
            }
            if (containsInfoWidget(child)) return true;
        }
        return false;
    }

    private static boolean isInsideDateContainer(View v) {
        for (View cur = parent(v); cur != null; cur = parent(cur)) {
            if (isDate(cur)) return true;
            String id = entryName(cur);
            if ("date_group".equals(id) || "dateGroup".equals(id)) return true;
        }
        return false;
    }

    private static void collectTexts(View v, List<WeakReference<TextView>> out, int depth) {
        if (depth > 48 || isWidget(v)) return;
        if (v instanceof TextView) out.add(new WeakReference<>((TextView) v));
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) collectTexts(group.getChildAt(i), out, depth + 1);
        }
    }

    private static int distance(View date, View clock) {
        if (clock == null) return Integer.MAX_VALUE;
        View ancestor = commonAncestor(date, clock);
        int result = 0;
        for (View v = date; v != null && v != ancestor; v = parent(v)) result++;
        for (View v = clock; v != null && v != ancestor; v = parent(v)) result++;
        return result;
    }

    private static final class Binding {
        final WeakReference<View> date;
        WeakReference<TextView> clock;
        final List<WeakReference<TextView>> texts = new ArrayList<>();

        Binding(View date, TextView clock) {
            this.date = new WeakReference<>(date);
            this.clock = new WeakReference<>(clock);
            collectTexts(date, texts, 0);
        }
    }

    private static final class Frame {
        final WeakReference<View> root;
        final List<Binding> dates = new ArrayList<>();
        final List<WeakReference<TextView>> clocks = new ArrayList<>();
        final List<WeakReference<TextView>> primary = new ArrayList<>();
        final Set<TextView> nativeResizableClocks = identitySet();
        final List<WeakReference<View>> knownDates = new ArrayList<>();
        final List<WeakReference<View>> widgets = new ArrayList<>();
        boolean widgetsDirty = true;
        boolean clutterDirty = true;
        boolean lockIconsDirty = true;
        boolean dofBoundsDirty = true;

        Frame(View root) {
            this.root = new WeakReference<>(root);
        }

        void addClock(TextView clock, boolean isPrimary, boolean nativeResizable) {
            if (!containsRef(clocks, clock)) clocks.add(new WeakReference<>(clock));
            if (isPrimary && !containsRef(primary, clock)) primary.add(new WeakReference<>(clock));
            if (nativeResizable) nativeResizableClocks.add(clock);
        }

        void addKnownDate(View date) {
            if (!containsRef(knownDates, date)) knownDates.add(new WeakReference<>(date));
        }

        private static <T extends View> boolean containsRef(List<WeakReference<T>> list, T target) {
            for (WeakReference<T> ref : list) if (ref.get() == target) return true;
            return false;
        }

        void add(View date, TextView clock) {
            for (Binding b : dates) {
                if (b.date.get() != date) continue;
                if (distance(date, clock) < distance(date, b.clock.get())) b.clock = new WeakReference<>(clock);
                return;
            }
            dates.add(new Binding(date, clock));
        }
    }

    // ------------------------------------------------------------------ window lifecycle and pre-draw

    private static void listen(View view) {
        if (LISTENING.add(view)) view.addOnAttachStateChangeListener(ATTACH);
    }

    private static final class Watcher implements ViewTreeObserver.OnPreDrawListener,
            ViewTreeObserver.OnGlobalLayoutListener {
        final WeakReference<View> root;
        final WeakReference<ViewTreeObserver> observer;
        Frame frame;
        boolean dirty;
        long lastRescanMs;

        Watcher(View root, ViewTreeObserver observer, Frame frame) {
            this.root = new WeakReference<>(root);
            this.observer = new WeakReference<>(observer);
            this.frame = frame;
        }

        @Override public void onGlobalLayout() {
            dirty = true;
            if (frame != null) {
                frame.widgetsDirty = true;
                frame.clutterDirty = true;
                frame.lockIconsDirty = true;
                frame.dofBoundsDirty = true;
            }
            // Keep AOD_BG_TOP_CACHE / TOOLS_VIEW_CACHE valid while cached views stay attached;
            // only clear negative NO_VIEW_REF entries on throttled rescans so notification scrolls
            // never trigger full view-tree walks at 120Hz.
        }

        @Override public boolean onPreDraw() {
            try {
                if (dirty) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (lastRescanMs == 0L || now - lastRescanMs >= GLOBAL_LAYOUT_RESCAN_THROTTLE_MS) {
                        lastRescanMs = now == 0L ? 1L : now;
                        View r = root.get();
                        if (r != null && AOD_BG_TOP_CACHE.get(r) == NO_VIEW_REF) AOD_BG_TOP_CACHE.remove(r);
                        HOST_WIDGETS_CACHE.clear();
                        applyAll();
                    } else {
                        // Throttle rapid notification-scroll layout storms; keep O(1) per-frame enforcement.
                        if (frame != null) {
                            frame.widgetsDirty = false;
                            frame.clutterDirty = false;
                            frame.lockIconsDirty = false;
                            frame.dofBoundsDirty = false;
                        }
                        enforce(frame);
                    }
                } else {
                    enforce(frame);
                }
            } catch (Throwable t) { HookEntry.log("date guard", t); }
            return true;
        }

        void removeFrom(ViewTreeObserver o) {
            if (o == null || !o.isAlive()) return;
            o.removeOnPreDrawListener(this);
            o.removeOnGlobalLayoutListener(this);
        }

        void remove() {
            removeFrom(observer.get());
            View view = root.get();
            if (view != null) removeFrom(view.getViewTreeObserver());
        }
    }

    private static void guard(View root, Frame frame) {
        ViewTreeObserver observer = root.getViewTreeObserver();
        if (!observer.isAlive()) return;
        Watcher old = WATCHERS.get(root);
        if (old != null && old.observer.get() == observer) {
            old.frame = frame;
            old.dirty = false;
            return;
        }
        if (old != null) old.remove();
        Watcher watcher = new Watcher(root, observer, frame);
        WATCHERS.put(root, watcher);
        listen(root);
        observer.addOnGlobalLayoutListener(watcher);
        observer.addOnPreDrawListener(watcher);
    }

    private static void clear() {
        for (Watcher watcher : new ArrayList<>(WATCHERS.values())) watcher.remove();
        WATCHERS.clear();
        for (View view : new ArrayList<>(LISTENING)) view.removeOnAttachStateChangeListener(ATTACH);
        LISTENING.clear();
    }

    private static void enforce(Frame frame) {
        boolean hideStockDate = dateHidden || HyperBigClock.enabled || CompactClock.enabled;
        for (Binding b : frame.dates) {
            try {
                View date = b.date.get();
                if (date == null || !date.isAttachedToWindow()) continue;
                if (hideStockDate && date.getVisibility() == View.VISIBLE) {
                    HIDDEN.add(date);
                    date.setVisibility(View.INVISIBLE);
                }
                TextView clock = b.clock.get();
                if (!dateFont || clock == null || !clock.isAttachedToWindow()) continue;
                Typeface want = clock.getTypeface();
                String axes = AdaptiveClock.stripHegt(clock.getFontVariationSettings());
                for (WeakReference<TextView> ref : b.texts) {
                    TextView text = ref.get();
                    if (text != null) font(text, clock, want, axes);
                }
            } catch (Throwable t) { HookEntry.log("date binding", t); }
        }
        boolean analogNow = AnalogClock.analog || HyperBigClock.enabled || CompactClock.enabled;
        if (analogNow != lastAnalogMode) {
            lastAnalogMode = analogNow;
            releaseAllPushed();
            frame.widgets.clear();
            frame.widgetsDirty = true;
            for (WeakReference<TextView> ref : frame.clocks) {
                TextView clock = ref.get();
                if (clock != null) restoreClockSize(clock);
            }
        }
        View root = frame.root.get();
        View decorRoot = root != null ? root.getRootView() : null;
        boolean isAod = AOD_ROOTS.contains(root) || AdaptiveClock.isInAodMode(decorRoot);
        boolean freezeLegacyWidgets = isAod || AdaptiveClock.isWidgetPushFrozen(decorRoot);
        if (analogNow) {
            releaseAllClockGapPushed();
            for (WeakReference<TextView> ref : frame.clocks) {
                TextView clock = ref.get();
                if (clock != null && clock.isAttachedToWindow()) {
                    try { restoreClockSize(clock); } catch (Throwable t) { HookEntry.log("restore clock size", t); }
                    try { AdaptiveClock.restore(clock); } catch (Throwable t) { HookEntry.log("restore adaptive clock", t); }
                }
            }
            if (HyperBigClock.enabled || CompactClock.enabled) {
                try {
                    boolean aodAnimNow = HyperBigClock.enabled && HyperBigClock.isAodAnimating();
                    if (freezeLegacyWidgets || aodAnimNow) holdFullscreenWidgetPositions(root);
                    applyBigClockFullscreen(frame, isAod, freezeLegacyWidgets);
                } catch (Throwable t) { HookEntry.log("big clock layout", t); }
            } else {
                releaseBigClock();
                if (freezeLegacyWidgets) holdDigitalWidgetPositions(root);
                if (!isAod) {
                    try { updateAnalogWidgetPush(frame, freezeLegacyWidgets); } catch (Throwable t) { HookEntry.log("analog widget push", t); }
                }
            }
        } else {
            releaseBigClock();
            boolean anyScaled = false;
            boolean anyEnlarged = false;
            for (WeakReference<TextView> ref : frame.clocks) {
                TextView clock = ref.get();
                if (clock == null || !clock.isAttachedToWindow()) continue;
                try {
                    if (frame.nativeResizableClocks.contains(clock)) {
                        restoreClockSize(clock);
                        continue;
                    }
                    float eff = effectiveScaleFor(clock);
                    if (Math.abs(eff - 1f) > 0.005f) {
                        scaleClock(clock, eff);
                        anyScaled = true;
                        if (eff > 1.005f) anyEnlarged = true;
                    } else {
                        restoreClockSize(clock);
                    }
                } catch (Throwable t) { HookEntry.log("digital clock scale", t); }
            }
            if (anyEnlarged) {
                try { updateVerticalClockGap(frame); } catch (Throwable t) { HookEntry.log("vertical clock gap", t); }
            } else {
                releaseAllClockGapPushed();
            }
            if (AOD_ROOTS.contains(root)) {
                for (WeakReference<TextView> ref : frame.clocks) {
                    TextView clock = ref.get();
                    if (clock != null) AdaptiveClock.restore(clock);
                }
            } else {
                try { AdaptiveClock.update(root, frame.clocks); } catch (Throwable t) { HookEntry.log("adaptive clock", t); }
            }
            if (AOD_ROOTS.contains(root) || (!anyScaled && !AdaptiveClock.isActive())) {
                releaseFramePushed(frame);
            } else {
                if (freezeLegacyWidgets) holdDigitalWidgetPositions(root);
                if (!isAod) {
                    try { updateDigitalWidgetPush(frame, freezeLegacyWidgets); } catch (Throwable t) { HookEntry.log("digital widget push", t); }
                }
            }
        }
        boolean aodAnim = HyperBigClock.enabled && HyperBigClock.isAodAnimating();
        if (lockIconHidden && root != null && root.isAttachedToWindow() && !AOD_ROOTS.contains(root)) {
            try {
                if (!aodAnim && (frame.lockIconsDirty || LOCK_ICON_VIEWS.isEmpty())) {
                    frame.lockIconsDirty = false;
                    hideLockIcons(root, 0);
                } else {
                    enforceLockIconsHidden();
                }
            } catch (Throwable t) { HookEntry.log("hide lock icon", t); }
        } else if (!lockIconHidden && (!LOCK_ICON_HIDDEN.isEmpty() || !LOCK_ICON_VIEWS.isEmpty())) {
            releaseLockIconHidden();
        }
        try {
            applyCutoutFrontLayers(frame, isAod);
        } catch (Throwable t) {
            HookEntry.log("cutout front layer", t);
        }
        if (!isAod && !aodAnim && frame.dofBoundsDirty && root != null && root.isAttachedToWindow()) {
            frame.dofBoundsDirty = false;
            try { reportLiveClockBounds(frame); } catch (Throwable t) { HookEntry.log("dof clock bounds", t); }
        }
    }

    /** True when {@code component} has a live, visible front-of-cutout DOF layer active on the lock screen. */
    static boolean isDofFrontLayerReady(Object component) {
        return component != null && DOF_FRONT_READY.contains(component);
    }

    /**
     * Prevents {@code TimeComponent.unloadDof()} from tearing down {@code timeViewDof} while
     * "Hours/Minutes in front" is enabled on a live clock (e.g. live video depth wallpapers where
     * OriginOS's static reverse-support flow is inactive).
     */
    static boolean shouldKeepDofLoaded(Object component) {
        if (component == null) return false;
        boolean frontActive = !AnalogClock.analog && !CompactClock.enabled
                && (HyperBigClock.frontHour || HyperBigClock.frontMinute);
        if (!frontActive) return false;
        View hour = AnalogClock.primaryView(component, false);
        View containerDof = viewField(component, "containerDof", View.class);
        return hour != null && hour.isAttachedToWindow()
                && containerDof != null && containerDof.isAttachedToWindow();
    }

    private static java.lang.reflect.Method findNoArgMethod(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) { }
        }
        return null;
    }

    /**
     * Loads {@code TimeComponent.loadDof()} on demand when SystemUIPlugin skipped it (such as with
     * live video depth wallpapers) so {@code hourViewDof} renders above {@code video_wallpaper_deep_of_field_container}.
     */
    private static boolean ensureDofLoaded(Object component, TextView hour, TextView minute) {
        if (component == null || hour == null || !hour.isAttachedToWindow()) return false;
        View containerDof = viewField(component, "containerDof", View.class);
        if (containerDof == null || !containerDof.isAttachedToWindow()) return false;
        try {
            java.lang.reflect.Method m = findNoArgMethod(component.getClass(), "loadDof");
            if (m == null) return false;
            m.invoke(component);
        } catch (Throwable t) {
            HookEntry.log("ensureDofLoaded loadDof", t);
            return false;
        }
        TextView hourDof = AnalogClock.primaryView(component, true);
        if (hourDof == null || !hourDof.isAttachedToWindow()) return false;
        View timeView = viewField(component, "timeView", View.class);
        View timeViewDof = viewField(component, "timeViewDof", View.class);
        if (timeView != null && timeViewDof != null && timeView.getWidth() > 0 && timeView.getHeight() > 0) {
            ViewGroup.LayoutParams srcLp = timeView.getLayoutParams();
            ViewGroup.LayoutParams dstLp = timeViewDof.getLayoutParams();
            if (srcLp != null && dstLp != null && (dstLp.width != srcLp.width || dstLp.height != srcLp.height)) {
                dstLp.width = srcLp.width;
                dstLp.height = srcLp.height;
                timeViewDof.setLayoutParams(dstLp);
            }
            timeViewDof.setX(timeView.getX());
            timeViewDof.setY(timeView.getY());
        }
        try {
            hourDof.setTypeface(hour.getTypeface());
            hourDof.setTextSize(TypedValue.COMPLEX_UNIT_PX, hour.getTextSize());
            hourDof.setTextColor(hour.getCurrentTextColor());
            CharSequence ht = hour.getText();
            if (ht != null && ht.length() > 0) hourDof.setText(ht);
            TextView minuteDof = AnalogClock.minuteView(component, true);
            if (minute != null && minuteDof != null) {
                minuteDof.setTypeface(minute.getTypeface());
                minuteDof.setTextSize(TypedValue.COMPLEX_UNIT_PX, minute.getTextSize());
                minuteDof.setTextColor(minute.getCurrentTextColor());
                CharSequence mt = minute.getText();
                if (mt != null && mt.length() > 0) minuteDof.setText(mt);
            }
        } catch (Throwable ignored) { }
        // Register the newly inflated hourViewDof / minuteViewDof in AnalogClock.TRACKED
        // so BigClockSpan(dofLayer=true) is attached and invalidated, then schedule a full
        // layout pass so applyBigClockFullscreen sizes and positions hourViewDof like hourView.
        AnalogClock.attach(component);
        if (HyperBigClock.enabled) {
            AnalogClock.render(component);
        }
        schedule();
        return true;
    }

    /**
     * In OriginOS's {@code vivo_keyguard_os5.xml}, {@code live_template_wallpaper_deep_of_field_container}
     * (which hosts {@code LiveWallpaperDOFView} for live photos and live wallpapers) sits as a sibling
     * AFTER {@code main_content}, so it paints on top of {@code time_container_deep}. Moving it into
     * {@code main_content} right beside {@code template_wallpaper_deep_of_field_container} and
     * {@code video_wallpaper_deep_of_field_container} — above {@code time_container} and below
     * {@code aod_root_view_bg_top} / {@code time_container_deep} — keeps the cutout over the base clock
     * while letting {@code hourViewDof} / {@code minuteViewDof} draw in front of the cutout.
     */
    private static void ensureLiveDofBelowFrontClock(View containerDof) {
        if (containerDof == null) return;
        ViewParent mainParent = containerDof.getParent();
        if (!(mainParent instanceof ViewGroup)) return;
        ViewGroup mainContent = (ViewGroup) mainParent;
        ViewParent hostParent = mainContent.getParent();
        if (!(hostParent instanceof ViewGroup)) return;
        ViewGroup host = (ViewGroup) hostParent;

        int dofIndex = mainContent.indexOfChild(containerDof);
        if (dofIndex < 0) return;

        View liveDofContainer = null;
        for (int i = 0; i < host.getChildCount(); i++) {
            View child = host.getChildAt(i);
            if ("live_template_wallpaper_deep_of_field_container".equals(vivoId(child))) {
                liveDofContainer = child;
                break;
            }
        }
        if (liveDofContainer == null) return;

        int insertIndex = dofIndex;
        for (int i = 0; i < dofIndex; i++) {
            String name = vivoId(mainContent.getChildAt(i));
            if ("video_wallpaper_deep_of_field_container".equals(name)
                    || "template_wallpaper_deep_of_field_container".equals(name)) {
                insertIndex = i + 1;
            }
        }
        ViewGroup.LayoutParams lp = mainContent instanceof android.widget.RelativeLayout
                ? new android.widget.RelativeLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                : new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        host.removeView(liveDofContainer);
        mainContent.addView(liveDofContainer, Math.min(insertIndex, mainContent.getChildCount()), lp);
    }

    /** Current opacity (0..1) of {@code aod_root_view_bg_top} during a wake-from-AOD cross-fade. */
    static float dofAodBgAlpha(Object component) {
        if (component == null) return 0f;
        Float v = DOF_AOD_BG_ALPHA.get(component);
        return v != null ? v : 0f;
    }

    private static final class CutoutHideSpan extends ForegroundColorSpan {
        final int color;

        CutoutHideSpan(int color) {
            super(color);
            this.color = color;
        }
    }

    private static void applyCutoutFrontLayers(Frame frame, boolean isAod) {
        View frameRoot = frame.root.get();
        float bgAlpha = aodBlackBgAlpha(frameRoot);
        boolean effectiveAod = isAod;
        // Guard against stale AdaptiveClock.inAod after waking from deep sleep (OFF -> ON)
        // when KeyguardAodRepoImpl has not emitted a new transition state yet. Skip during the
        // first 1.5s after entering AOD so the screen-off animation is never cancelled while the
        // display is still STATE_ON and aod_root_view_bg_top is still ramping up from 0.
        if (effectiveAod && bgAlpha <= 0.02f
                && android.os.SystemClock.uptimeMillis() - AdaptiveClock.lastAodEnterMs > 1500L
                && isScreenAwakeAndInteractive(frameRoot)) {
            effectiveAod = false;
            AdaptiveClock.inAod = false;
            AdaptiveClock.goingToSleep = false;
            HyperBigClockHook.onAodChanged(false);
        }
        boolean frontActive = !AnalogClock.analog && !CompactClock.enabled
                && (HyperBigClock.frontHour || HyperBigClock.frontMinute);
        if (!frontActive || effectiveAod) {
            boolean wasReady = !DOF_FRONT_READY.isEmpty();
            releaseCutoutFrontLayers(effectiveAod);
            if (wasReady) {
                AnalogClock.invalidateTrackedClocks();
            }
            return;
        }
        if (frameRoot == null || !frameRoot.isAttachedToWindow() || AOD_ROOTS.contains(frameRoot)) {
            return;
        }
        for (Object c : new ArrayList<>(COMPONENTS)) {
            try {
                TextView hour = AnalogClock.primaryView(c, false);
                TextView hourDof = AnalogClock.primaryView(c, true);
                TextView minute = AnalogClock.minuteView(c, false);
                TextView minuteDof = AnalogClock.minuteView(c, true);
                if (hour != null && hour.isAttachedToWindow() && (hourDof == null || !hourDof.isAttachedToWindow())) {
                    if (ensureDofLoaded(c, hour, minute)) {
                        hourDof = AnalogClock.primaryView(c, true);
                        minuteDof = AnalogClock.minuteView(c, true);
                    }
                }
                if (hour == null || hourDof == null || !hour.isAttachedToWindow() || !hourDof.isAttachedToWindow()) {
                    DOF_AOD_BG_ALPHA.remove(c);
                    if (DOF_FRONT_READY.remove(c)) {
                        if (hour != null) hour.invalidate();
                        if (hourDof != null) hourDof.invalidate();
                    }
                    continue;
                }
                if (hourDof.getRootView() != frameRoot) continue;
                View timeViewDof = findNamedAncestor(hourDof, "time_view");
                if (timeViewDof == null) {
                    timeViewDof = viewField(c, "timeViewDof", View.class);
                }
                if (timeViewDof == null) {
                    DOF_AOD_BG_ALPHA.remove(c);
                    if (DOF_FRONT_READY.remove(c)) {
                        hour.invalidate();
                        hourDof.invalidate();
                    }
                    continue;
                }
                // Keep the DOF clock layer visible immediately from frame 0 of wake so S1StateAnimator
                // never fades timeViewDof down to 0 and delays the cutout front layer after waking.
                View containerDof = findNamedAncestor(timeViewDof, "time_container_deep");
                if (containerDof == null) {
                    containerDof = viewField(c, "containerDof", View.class);
                }
                if (containerDof != null) {
                    ensureLiveDofBelowFrontClock(containerDof);
                    if (containerDof.getVisibility() != View.VISIBLE) containerDof.setVisibility(View.VISIBLE);
                    if (containerDof.getAlpha() < 0.99f) containerDof.setAlpha(1f);
                }
                if (timeViewDof.getVisibility() != View.VISIBLE) timeViewDof.setVisibility(View.VISIBLE);
                if (timeViewDof.getAlpha() < 0.99f) timeViewDof.setAlpha(1f);
                FORCED_DOF_VIEWS.add(timeViewDof);

                View dateGroupDof = viewField(c, "dateGroupDof", View.class);
                if (dateGroupDof != null && dateGroupDof.getAlpha() > 0f) {
                    dateGroupDof.setAlpha(0f);
                }

                // Sync lock-screen digit color & shadow once the AOD black fade is nearly done;
                // during AOD transitions or masked single-view cutout, keep DOF shadow clear so
                // shadows never double up, flash, or ghost behind transparent masked digits.
                boolean maskActive = !HyperBigClock.enabled && (minute == null || minuteDof == null)
                        && (!HyperBigClock.frontHour || !HyperBigClock.frontMinute);
                if (bgAlpha <= 0.05f) {
                    int hourColor = hour.getCurrentTextColor();
                    if (hourDof.getCurrentTextColor() != hourColor) hourDof.setTextColor(hourColor);
                    if (HyperBigClock.enabled || maskActive) {
                        clearViewShadow(hourDof);
                    } else {
                        syncViewShadow(hour, hourDof);
                    }
                    if (minute != null && minuteDof != null) {
                        int minColor = minute.getCurrentTextColor();
                        if (minuteDof.getCurrentTextColor() != minColor) minuteDof.setTextColor(minColor);
                        if (HyperBigClock.enabled) clearViewShadow(minuteDof);
                        else syncViewShadow(minute, minuteDof);
                    }
                } else {
                    clearViewShadow(hourDof);
                    if (minuteDof != null) clearViewShadow(minuteDof);
                }

                float prevBg = dofAodBgAlpha(c);
                DOF_AOD_BG_ALPHA.put(c, bgAlpha);
                boolean newlyReady = DOF_FRONT_READY.add(c);

                if (HyperBigClock.enabled) {
                    if (hourDof.getVisibility() != hour.getVisibility()) hourDof.setVisibility(hour.getVisibility());
                    float ha = hour.getAlpha();
                    if (Math.abs(hourDof.getAlpha() - ha) > 0.005f) hourDof.setAlpha(ha);
                    clearCutoutHideSpans(hourDof);
                    if (newlyReady || Math.abs(bgAlpha - prevBg) > 0.005f) {
                        hour.invalidate();
                        hourDof.invalidate();
                    }
                } else if (minute != null && minuteDof != null) {
                    // Split stacked digital style (e.g. S3 / S8): selected row stays 100% in front
                    // immediately; excluded row cross-fades out smoothly with aod_root_view_bg_top.
                    clearCutoutHideSpans(hourDof);
                    clearCutoutHideSpans(minuteDof);
                    setDigitalDofAlpha(hourDof, HyperBigClock.frontHour ? hour.getAlpha() : hour.getAlpha() * bgAlpha);
                    setDigitalDofAlpha(minuteDof, HyperBigClock.frontMinute ? minute.getAlpha() : minute.getAlpha() * bgAlpha);
                } else {
                    // Single-view digital style (e.g. S1 / S2): mask excluded half smoothly with bgAlpha.
                    float ha = hour.getAlpha();
                    if (Math.abs(hourDof.getAlpha() - ha) > 0.005f) hourDof.setAlpha(ha);
                    applyDigitalPartMask(hourDof, HyperBigClock.frontHour, HyperBigClock.frontMinute, bgAlpha);
                }

                // Track aod_root_view_bg_top every VSYNC until it settles at 0 so RenderThread
                // alpha animations never stop before we finish clearing the wake cross-fade.
                if (bgAlpha > 0.005f) {
                    scheduleAodFadeTick(hourDof);
                }
            } catch (Throwable t) {
                HookEntry.log("cutout front component", t);
            }
        }
    }

    private static void scheduleAodFadeTick(View anchor) {
        if (anchor == null || !anchor.isAttachedToWindow()) return;
        if (!AOD_FADE_SCHEDULED.add(anchor)) return;
        anchor.postOnAnimation(() -> {
            AOD_FADE_SCHEDULED.remove(anchor);
            if (!anchor.isAttachedToWindow()) return;
            applyAll();
            anchor.invalidate();
        });
    }

    private static void releaseCutoutFrontLayers(boolean isAod) {
        if (!DOF_FRONT_READY.isEmpty()) {
            DOF_FRONT_READY.clear();
        }
        DOF_AOD_BG_ALPHA.clear();
        if (!FORCED_DIGITAL_DOF_ALPHA.isEmpty()) {
            for (Map.Entry<TextView, Float> e : new ArrayList<>(FORCED_DIGITAL_DOF_ALPHA.entrySet())) {
                TextView tv = e.getKey();
                if (tv != null) {
                    try { tv.setAlpha(e.getValue() != null ? e.getValue() : 1f); } catch (Throwable ignored) { }
                }
            }
            FORCED_DIGITAL_DOF_ALPHA.clear();
        }
        for (Object c : new ArrayList<>(COMPONENTS)) {
            try {
                TextView hourDof = AnalogClock.primaryView(c, true);
                if (hourDof != null) clearCutoutHideSpans(hourDof);
                TextView minDof = AnalogClock.minuteView(c, true);
                if (minDof != null) clearCutoutHideSpans(minDof);
            } catch (Throwable ignored) { }
        }
        if (!FORCED_DOF_VIEWS.isEmpty()) {
            for (View v : new ArrayList<>(FORCED_DOF_VIEWS)) {
                // Only hide timeViewDof back to 0f on Lock Screen; never zero it when entering AOD!
                if (!isAod && v != null) {
                    try { v.setAlpha(0f); } catch (Throwable ignored) { }
                }
            }
            FORCED_DOF_VIEWS.clear();
        }
    }

    private static void syncViewShadow(TextView src, TextView dst) {
        if (src == null || dst == null) return;
        float r = src.getShadowRadius(), dx = src.getShadowDx(), dy = src.getShadowDy();
        int col = src.getShadowColor();
        if (Math.abs(dst.getShadowRadius() - r) > 0.01f
                || Math.abs(dst.getShadowDx() - dx) > 0.01f
                || Math.abs(dst.getShadowDy() - dy) > 0.01f
                || dst.getShadowColor() != col) {
            dst.setShadowLayer(r, dx, dy, col);
        }
    }

    private static void clearViewShadow(TextView tv) {
        if (tv == null) return;
        if (tv.getShadowRadius() > 0f || tv.getShadowColor() != 0) {
            tv.setShadowLayer(0f, 0f, 0f, 0);
        }
    }

    private static void setDigitalDofAlpha(TextView tv, float target) {
        if (!FORCED_DIGITAL_DOF_ALPHA.containsKey(tv)) {
            FORCED_DIGITAL_DOF_ALPHA.put(tv, 1f);
        }
        if (Math.abs(tv.getAlpha() - target) > 0.005f) {
            tv.setAlpha(target);
        }
    }

    /** Masks the hidden half of a single-TextView digital clock ("12:34") on {@code hourViewDof}. */
    static void applyDigitalPartMask(TextView tv, boolean showHours, boolean showMinutes) {
        applyDigitalPartMask(tv, showHours, showMinutes, 0f);
    }

    static void applyDigitalPartMask(TextView tv, boolean showHours, boolean showMinutes, float excludedAlpha) {
        if (tv == null) return;
        CharSequence raw = tv.getText();
        if (raw == null || raw.length() == 0) return;
        if ((showHours && showMinutes) || excludedAlpha >= 0.99f) {
            clearCutoutHideSpans(tv);
            return;
        }
        String s = raw.toString();
        int sepStart = -1, sepEnd = -1;
        boolean seenDigit = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean digit = Character.isDigit(ch);
            if (digit) {
                if (sepStart >= 0) {
                    sepEnd = i;
                    break;
                }
                seenDigit = true;
            } else if (seenDigit && sepStart < 0) {
                sepStart = i;
            }
        }
        int hideStart, hideEnd;
        if (sepStart >= 0 && sepEnd > sepStart) {
            hideStart = showHours ? sepStart : 0;
            hideEnd = showHours ? s.length() : sepEnd;
        } else if (s.length() >= 4) {
            int mid = s.length() / 2;
            hideStart = showHours ? mid : 0;
            hideEnd = showHours ? s.length() : mid;
        } else {
            return;
        }
        int maskColor;
        if (excludedAlpha <= 0.01f) {
            maskColor = Color.TRANSPARENT;
        } else {
            int base = tv.getCurrentTextColor();
            int a = Math.max(0, Math.min(255, Math.round(Color.alpha(base) * excludedAlpha)));
            maskColor = Color.argb(a, Color.red(base), Color.green(base), Color.blue(base));
        }
        if (raw instanceof Spannable) {
            Spannable sp = (Spannable) raw;
            CutoutHideSpan[] existing = sp.getSpans(0, sp.length(), CutoutHideSpan.class);
            if (existing.length == 1 && sp.getSpanStart(existing[0]) == hideStart
                    && sp.getSpanEnd(existing[0]) == hideEnd
                    && existing[0].color == maskColor) {
                return;
            }
            for (CutoutHideSpan old : existing) sp.removeSpan(old);
            sp.setSpan(new CutoutHideSpan(maskColor), hideStart, hideEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            tv.invalidate();
        } else {
            SpannableString ss = new SpannableString(raw);
            ss.setSpan(new CutoutHideSpan(maskColor), hideStart, hideEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            tv.setText(ss, TextView.BufferType.SPANNABLE);
        }
    }

    private static void clearCutoutHideSpans(TextView tv) {
        if (tv == null) return;
        CharSequence raw = tv.getText();
        if (!(raw instanceof Spannable)) return;
        Spannable sp = (Spannable) raw;
        CutoutHideSpan[] spans = sp.getSpans(0, sp.length(), CutoutHideSpan.class);
        if (spans.length == 0) return;
        for (CutoutHideSpan s : spans) sp.removeSpan(s);
        tv.invalidate();
    }

    private static <T extends View> T viewField(Object o, String name, Class<T> type) {
        if (o == null) return null;
        Field f = PluginHooks.findField(o.getClass(), name);
        if (f == null) return null;
        try {
            Object v = f.get(o);
            return type.isInstance(v) ? type.cast(v) : null;
        } catch (IllegalAccessException | RuntimeException e) {
            return null;
        }
    }

    private static View findNamedAncestor(View v, String entry) {
        for (View cur = parent(v); cur != null; cur = parent(cur)) {
            if (entry.equals(entryName(cur))) return cur;
        }
        return null;
    }

    /**
     * Returns the current alpha (0..1) of OriginOS's solid-black {@code aod_root_view_bg_top}
     * layer stacked between {@code time_container} and {@code time_container_deep}.
     */
    static float aodBlackBgAlpha(View root) {
        if (root == null || !root.isAttachedToWindow()) return 0f;
        WeakReference<View> cachedRef = AOD_BG_TOP_CACHE.get(root);
        View bg;
        if (cachedRef == NO_VIEW_REF) {
            return 0f;
        }
        bg = cachedRef != null ? cachedRef.get() : null;
        if (bg == null || !bg.isAttachedToWindow() || bg.getRootView() != root.getRootView()) {
            bg = findNamedDescendant(root, "aod_root_view_bg_top", 0);
            AOD_BG_TOP_CACHE.put(root, bg != null ? new WeakReference<>(bg) : NO_VIEW_REF);
        }
        if (bg == null || !bg.isAttachedToWindow() || bg.getVisibility() != View.VISIBLE) return 0f;
        return Math.max(0f, Math.min(1f, bg.getAlpha()));
    }

    private static boolean isScreenAwakeAndInteractive(View root) {
        if (root == null) return false;
        try {
            android.view.Display d = root.getDisplay();
            if (d == null || d.getState() != android.view.Display.STATE_ON) return false;
            android.os.PowerManager pm = (android.os.PowerManager)
                    root.getContext().getSystemService(android.content.Context.POWER_SERVICE);
            return pm != null && pm.isInteractive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static View findNamedDescendant(View v, String entry, int depth) {
        if (v == null || depth > 18) return null;
        if (entry.equals(entryName(v))) return v;
        if (depth > 0 && isNotificationSubtree(v)) return null;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View hit = findNamedDescendant(g.getChildAt(i), entry, depth + 1);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    /** Fast check to prune notification list/row subtrees without pruning NotificationShadeWindowView / NotificationPanelView. */
    static boolean isNotificationSubtree(View v) {
        if (v == null) return false;
        String simple = v.getClass().getSimpleName();
        if ("NotificationStackScrollLayout".equals(simple)
                || "ExpandableNotificationRow".equals(simple)
                || "ActivatableNotificationView".equals(simple)
                || simple.contains("NotificationStack")
                || simple.contains("NotificationRow")
                || simple.contains("NotificationList")) {
            return true;
        }
        String entry = entryName(v);
        return "notification_stack_scroller".equals(entry)
                || "notification_container_parent".equals(entry)
                || "notification_panel_list".equals(entry);
    }

    private static final class SizeState {
        float basePx, appliedPx;

        SizeState(float px) {
            basePx = appliedPx = px;
        }
    }

    private static float effectiveScaleFor(TextView clock) {
        float scale = digitalScale / 100f;
        if (AdaptiveClock.isAdaptiveClockView(clock)) {
            scale *= ADAPTIVE_BASE_SCALE;
        }
        return scale;
    }

    private static void scaleClock(TextView clock, float scale) {
        CharSequence raw = clock.getText();
        if (raw instanceof Spanned && ((Spanned) raw).getSpans(0, raw.length(), AnalogClock.OwnSpan.class).length > 0) return;
        float cur = clock.getTextSize();
        if (cur <= 0f) return;
        SizeState state = CLOCK_SIZES.get(clock);
        if (state == null) {
            state = new SizeState(cur);
            CLOCK_SIZES.put(clock, state);
        } else if (Math.abs(cur - state.appliedPx) > 0.5f) {
            state.basePx = cur;
        }
        float want = Math.max(1f, state.basePx * scale);
        want = fitToWidth(clock, raw, cur, want);
        if (Math.abs(cur - want) > 0.5f) {
            clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, want);
        }
        state.appliedPx = clock.getTextSize();
    }

    private static float fitToWidth(TextView clock, CharSequence raw, float curSize, float wantSize) {
        if (raw == null || raw.length() == 0 || curSize <= 0f) return wantSize;
        android.text.TextPaint paint = clock.getPaint();
        if (paint == null) return wantSize;
        char widest = widestDigit(paint);
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch >= '0' && ch <= '9') sb.append(widest);
            else sb.append(ch);
        }
        float measuredAtCur = paint.measureText(sb.toString());
        if (measuredAtCur <= 0f) return wantSize;
        float measuredAtWant = measuredAtCur * (wantSize / curSize);
        float availW = availableWidth(clock);
        if (measuredAtWant > availW) {
            return Math.max(1f, wantSize * (availW / measuredAtWant));
        }
        return wantSize;
    }

    private static char widestDigit(android.text.TextPaint paint) {
        char best = '8';
        float max = -1f;
        for (char d = '0'; d <= '9'; d++) {
            float w = paint.measureText(String.valueOf(d));
            if (w > max) {
                max = w;
                best = d;
            }
        }
        return best;
    }

    private static float availableWidth(TextView clock) {
        int screenW = clock.getResources().getDisplayMetrics().widthPixels;
        float maxW = screenW * 0.94f;
        ViewGroup.LayoutParams lp = clock.getLayoutParams();
        if (lp != null && lp.width > 0 && clock.getWidth() > 0) {
            float w = clock.getWidth() - clock.getPaddingLeft() - clock.getPaddingRight();
            if (w > 0f) maxW = Math.min(maxW, w);
        }
        ViewParent p = clock.getParent();
        while (p instanceof View) {
            View pv = (View) p;
            int pw = pv.getWidth() - pv.getPaddingLeft() - pv.getPaddingRight();
            if (pw > 0) {
                maxW = Math.min(maxW, pw * 0.96f);
                break;
            }
            p = pv.getParent();
        }
        return Math.max(1f, maxW);
    }

    private static void restoreClockSize(TextView clock) {
        SizeState state = CLOCK_SIZES.remove(clock);
        if (state == null) return;
        if (Math.abs(clock.getTextSize() - state.appliedPx) <= 0.5f && state.basePx > 0f) {
            clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, state.basePx);
        }
    }

    private static void updateVerticalClockGap(Frame frame) {
        View root = frame.root.get();
        if (root == null || !root.isAttachedToWindow() || frame.clocks.size() < 2) return;

        List<TextView> visible = new ArrayList<>();
        for (WeakReference<TextView> ref : frame.clocks) {
            TextView tv = ref.get();
            if (tv != null && tv.isAttachedToWindow() && tv.getVisibility() == View.VISIBLE
                    && tv.getAlpha() > 0.01f && tv.getWidth() > 0
                    && !frame.nativeResizableClocks.contains(tv)) {
                visible.add(tv);
            }
        }
        if (visible.size() < 2) return;

        RectF[] boxes = new RectF[visible.size()];
        for (int i = 0; i < visible.size(); i++) {
            RectF box = new RectF();
            textInkBox(visible.get(i), box);
            if (!mapToRootClockGap(root, visible.get(i), box, true)) return;
            boxes[i] = box;
        }

        float upperBottom = Float.NEGATIVE_INFINITY;
        float upperTop = Float.POSITIVE_INFINITY;
        float upperTextSize = 0f;
        for (int i = 0; i < visible.size(); i++) {
            if (boxes[i].top < upperTop) {
                upperTop = boxes[i].top;
            }
        }
        // Any clock view starting near the top row belongs to the upper (hours) row
        float density = root.getResources().getDisplayMetrics().density;
        float topBandLimit = upperTop + 24f * density;
        List<TextView> lowerClocks = new ArrayList<>();
        float lowerStockTop = Float.POSITIVE_INFINITY;

        for (int i = 0; i < visible.size(); i++) {
            TextView tv = visible.get(i);
            RectF b = boxes[i];
            if (b.top <= topBandLimit) {
                upperBottom = Math.max(upperBottom, b.bottom);
                upperTextSize = Math.max(upperTextSize, tv.getTextSize());
            } else if (b.top > upperTop + b.height() * 0.4f) {
                lowerClocks.add(tv);
                lowerStockTop = Math.min(lowerStockTop, b.top);
            }
        }

        if (lowerClocks.isEmpty() || upperBottom <= 0f || lowerStockTop == Float.POSITIVE_INFINITY) {
            releaseAllClockGapPushed();
            return;
        }

        float desiredGap = Math.max(16f * density, upperTextSize * 0.16f);
        float actualGap = lowerStockTop - upperBottom;
        int shift = Math.max(0, Math.round(desiredGap - actualGap));
        if (shift <= 1) {
            releaseAllClockGapPushed();
            return;
        }

        for (TextView lower : lowerClocks) {
            if (!CLOCK_GAP_PUSHED.containsKey(lower) && lower.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                CLOCK_GAP_PUSHED.put(lower, new int[]{((ViewGroup.MarginLayoutParams) lower.getLayoutParams()).topMargin, 0});
            }
            pushBy(lower, CLOCK_GAP_PUSHED.get(lower), shift);
        }
    }

    private static boolean mapToRootClockGap(View root, View v, RectF r, boolean stock) {
        View cur = v;
        while (cur != root) {
            Matrix m = cur.getMatrix();
            if (!m.isIdentity()) m.mapRect(r);
            r.offset(cur.getLeft(), cur.getTop());
            if (stock) {
                int[] p = CLOCK_GAP_PUSHED.get(cur);
                if (p != null && p[1] != 0) r.offset(0f, -p[1]);
            }
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) return false;
            View pv = (View) p;
            r.offset(-pv.getScrollX(), -pv.getScrollY());
            cur = pv;
        }
        return true;
    }

    private static void releaseAllClockGapPushed() {
        for (Map.Entry<View, int[]> e : new ArrayList<>(CLOCK_GAP_PUSHED.entrySet())) unpush(e.getKey(), e.getValue());
        CLOCK_GAP_PUSHED.clear();
    }

    private static boolean isLockHost(View v) {
        if (v == null) return false;
        String name = v.getClass().getSimpleName();
        return "KeyguardOsView".equals(name) || "KeyguardPreviewContainer".equals(name);
    }

    static View keyguardHost(View anchor, View fallback) {
        for (View v = anchor; v != null && v != fallback; v = parent(v)) {
            if (isLockHost(v)) return v;
        }
        return fallback;
    }

    private static void reportLiveClockBounds(Frame frame) {
        View root = frame.root.get();
        if (root == null || !root.isAttachedToWindow() || AOD_ROOTS.contains(root)) return;
        List<WeakReference<TextView>> sources = frame.primary.isEmpty() ? frame.clocks : frame.primary;
        List<TextView> views = new ArrayList<>(sources.size());
        for (WeakReference<TextView> ref : sources) {
            TextView c = ref.get();
            if (c != null) views.add(c);
        }
        RectF bounds = computeClockScreenBounds(views);
        if (bounds != null && !bounds.isEmpty()) {
            DepthEffectHook.recordLiveClockBounds(bounds);
        }
    }

    /**
     * Measures the exact live rendered clock font ink bounding box in full-screen display coordinates
     * from any currently attached non-AOD clock component, or returns null if none is laid out yet.
     */
    static RectF measureLiveClockRect() {
        if (!onMain()) return null;
        for (Object c : new ArrayList<>(COMPONENTS)) {
            try {
                Fields f = fields(c.getClass());
                List<TextView> primary = new ArrayList<>(), all = new ArrayList<>();
                for (int i = 0; i < f.clocks.size(); i++) {
                    Object v = f.clocks.get(i).get(c);
                    if (!(v instanceof TextView) || all.contains(v)) continue;
                    all.add((TextView) v);
                    if (f.primary.get(i)) primary.add((TextView) v);
                }
                RectF r = computeClockScreenBounds(primary.isEmpty() ? all : primary);
                if (r != null && !r.isEmpty()) return r;
            } catch (Throwable ignored) { }
        }
        return null;
    }

    private static RectF computeClockScreenBounds(List<TextView> views) {
        if (views == null || views.isEmpty()) return null;
        TextView anchor = null;
        for (TextView c : views) {
            if (c != null && c.isAttachedToWindow() && c.getVisibility() == View.VISIBLE
                    && c.getWidth() > 0 && c.getHeight() > 0 && !isAodView(c)) {
                anchor = c;
                break;
            }
        }
        if (anchor == null) return null;
        View root = anchor.getRootView();
        if (root == null || AOD_ROOTS.contains(root) || AdaptiveClock.isInAodMode(root)) return null;
        View host = keyguardHost(anchor, root);
        if (host == null) return null;
        int hostW = host.getWidth(), hostH = host.getHeight();
        if (hostW <= 0 || hostH <= 0) return null;
        // Require a portrait lock/editor container (avoid tiny thumbnail cards).
        if (!isLockHost(host) && hostH < hostW * 1.2f) return null;

        RectF union = null;
        RectF tmp = new RectF();
        for (TextView c : views) {
            if (c == null || !c.isAttachedToWindow() || c.getVisibility() != View.VISIBLE
                    || c.getWidth() <= 0 || c.getHeight() <= 0 || c.getAlpha() <= 0.01f) continue;
            if (keyguardHost(c, root) != host) continue;
            if (!clockInkBox(c, tmp)) continue;
            if (!mapToRoot(host, c, tmp, false)) continue;
            if (tmp.width() <= 0f || tmp.height() <= 0f) continue;
            if (union == null) union = new RectF(tmp);
            else union.union(tmp);
        }
        if (union == null || union.isEmpty()) return null;

        android.util.DisplayMetrics dm = host.getResources().getDisplayMetrics();
        float screenW = Math.min(dm.widthPixels, dm.heightPixels);
        float screenH = Math.max(dm.widthPixels, dm.heightPixels);
        if (screenW <= 0f || screenH <= 0f) return null;
        float sx = screenW / hostW;
        float sy = screenH / hostH;
        RectF out = new RectF(
                Math.max(0f, union.left * sx),
                Math.max(0f, union.top * sy),
                Math.min(screenW, union.right * sx),
                Math.min(screenH, union.bottom * sy));
        return out.width() > 1f && out.height() > 1f ? out : null;
    }

    /** Exact visible glyph/span ink bounds (both horizontal and vertical) in {@code view}'s local coordinates. */
    static boolean clockInkBox(TextView view, RectF out) {
        if (view == null || view.getWidth() <= 0 || view.getHeight() <= 0) return false;
        CharSequence raw = view.getText();
        if (raw == null || raw.length() == 0) return false;
        HyperBigClockHook.BigClockSpan big = getBigClockSpan(view);
        if (big != null) {
            return bigClockSpanBox(view, big, out);
        }
        CompactClockHook.CompactClockSpan compact = getCompactClockSpan(view);
        if (compact != null) {
            return compactClockSpanBox(view, compact, out);
        }
        Layout layout = view.getLayout();
        if (layout == null || layout.getLineCount() == 0) {
            out.set(0f, 0f, view.getWidth(), view.getHeight());
            return true;
        }
        int padTop = view.getExtendedPaddingTop();
        int avail = view.getHeight() - padTop - view.getExtendedPaddingBottom();
        int vg = view.getGravity() & Gravity.VERTICAL_GRAVITY_MASK;
        int vOff = vg == Gravity.BOTTOM ? avail - layout.getHeight()
                : vg == Gravity.CENTER_VERTICAL ? (avail - layout.getHeight()) / 2 : 0;
        float originY = padTop + Math.max(0, vOff) - view.getScrollY() - layout.getLineTop(0);
        float originX = view.getCompoundPaddingLeft() - view.getScrollX();
        if (raw instanceof Spanned) {
            AnalogClock.DialSpan[] dials = ((Spanned) raw).getSpans(0, raw.length(), AnalogClock.DialSpan.class);
            if (dials.length > 0) {
                float baseline = originY + layout.getLineBaseline(0);
                float left = originX + layout.getLineLeft(0);
                out.set(left, baseline - dials[0].size, left + dials[0].size, baseline);
                return out.width() > 0f && out.height() > 0f;
            }
        }
        String s = raw.toString();
        Rect ink = new Rect();
        float left = Float.POSITIVE_INFINITY, top = Float.POSITIVE_INFINITY;
        float right = Float.NEGATIVE_INFINITY, bottom = Float.NEGATIVE_INFINITY;
        for (int line = 0; line < layout.getLineCount(); line++) {
            int start = layout.getLineStart(line), end = Math.min(s.length(), layout.getLineEnd(line));
            while (end > start && (s.charAt(end - 1) == '\n' || s.charAt(end - 1) == '\r')) end--;
            if (end <= start) continue;
            view.getPaint().getTextBounds(s, start, end, ink);
            if (ink.isEmpty()) continue;
            float baseline = originY + layout.getLineBaseline(line);
            float lineLeft = originX + layout.getLineLeft(line);
            float lineRight = originX + layout.getLineRight(line);
            left = Math.min(left, lineLeft + Math.min(0, ink.left));
            right = Math.max(right, Math.max(lineRight, lineLeft + ink.right));
            top = Math.min(top, baseline + ink.top);
            bottom = Math.max(bottom, baseline + ink.bottom);
        }
        if (right > left && bottom > top) {
            bottom += AdaptiveClock.extraStretchBottomPx(view);
            out.set(left, top, right, bottom);
            return true;
        }
        out.set(0f, 0f, view.getWidth(), view.getHeight());
        return true;
    }

    private static void updateDigitalWidgetPush(Frame frame, boolean freezeLegacyWidgets) {
        updateWidgetPush(frame, false, false, AdaptiveClock.isActive() ? ADAPTIVE_WIDGET_GAP_DP : WIDGET_GAP_DP, freezeLegacyWidgets);
    }

    private static void updateAnalogWidgetPush(Frame frame, boolean freezeLegacyWidgets) {
        updateWidgetPush(frame, true, false, ANALOG_WIDGET_GAP_DP, freezeLegacyWidgets);
    }

    private static void updateWidgetPush(Frame frame, boolean analogMode, boolean fullscreen, float gapDp,
            boolean freezeLegacyWidgets) {
        View root = frame.root.get();
        if (root == null || !root.isAttachedToWindow()) return;
        List<WeakReference<TextView>> sources = frame.primary.isEmpty() ? frame.clocks : frame.primary;
        TextView firstPrimary = null;
        for (WeakReference<TextView> ref : sources) {
            TextView c = ref.get();
            if (c != null && c.isAttachedToWindow() && c.getVisibility() == View.VISIBLE && c.getWidth() > 0
                    && (fullscreen || analogMode || !frame.nativeResizableClocks.contains(c))) {
                firstPrimary = c;
                break;
            }
        }
        if (firstPrimary == null || firstPrimary.isLayoutRequested()) return;
        View host = keyguardHost(firstPrimary, root);
        RectF clockBounds = null;
        RectF clockRestBounds = null;
        RectF tmp = new RectF();
        RectF restTmp = new RectF();
        for (WeakReference<TextView> ref : sources) {
            TextView c = ref.get();
            if (c == null || !c.isAttachedToWindow() || c.getVisibility() != View.VISIBLE || c.getWidth() <= 0) continue;
            if (!fullscreen && !analogMode && frame.nativeResizableClocks.contains(c)) continue;
            if (fullscreen) {
                if (!fullscreenWidgetInkBox(c, tmp)) continue;
            } else if (analogMode) {
                CharSequence raw = c.getText();
                if (!(raw instanceof Spanned)) continue;
                Spanned spans = (Spanned) raw;
                if (spans.getSpans(0, raw.length(), AnalogClock.DialSpan.class).length == 0
                        && getBigClockSpan(c) == null) continue;
                tmp.set(0f, 0f, c.getWidth(), c.getHeight());
            } else {
                if (AnalogClock.hasOwn(c.getText())) continue;
                textInkBox(c, tmp);
                tmp.bottom += AdaptiveClock.extraStretchBottomPx(c);
            }
            restTmp.set(tmp);
            if (mapToRoot(host, c, tmp, false)) {
                if (clockBounds == null) clockBounds = new RectF(tmp);
                else clockBounds.union(tmp);
            }
            if (fullscreen) {
                clockRestBounds = clockBounds;
            } else if (mapToRootLayoutOnly(host, c, restTmp)) {
                if (clockRestBounds == null) clockRestBounds = new RectF(restTmp);
                else clockRestBounds.union(restTmp);
            }
        }
        if (clockBounds == null || clockBounds.height() <= 0f) return;
        if (clockRestBounds == null || clockRestBounds.height() <= 0f) clockRestBounds = clockBounds;
        float density = host.getResources().getDisplayMetrics().density;
        if (!fullscreen && (frame.widgetsDirty || frame.widgets.isEmpty())) {
            if (host.isLayoutRequested()) return;
            Set<View> skip = identitySet(), holders = identitySet();
            for (WeakReference<TextView> ref : frame.clocks) {
                TextView c = ref.get();
                if (c == null) continue;
                skip.add(c);
                for (ViewParent p = c.getParent(); p instanceof View; p = p.getParent()) holders.add((View) p);
            }
            for (WeakReference<View> ref : frame.knownDates) {
                View d = ref.get();
                if (d == null) continue;
                skip.add(d);
                for (ViewParent p = d.getParent(); p instanceof View; p = p.getParent()) holders.add((View) p);
            }
            List<View> found = new ArrayList<>();
            findBelow(host, host, 0, clockRestBounds, skip, holders, found, density, tmp);
            trackWidgets(frame, host, found);
        }
        if (frame.widgets.isEmpty()) return;
        float contentBottom = clockBounds.bottom;
        float contentRestBottom = clockRestBounds.bottom;
        if (!dateHidden && !fullscreen) {
            for (WeakReference<View> ref : frame.knownDates) {
                View d = ref.get();
                if (d == null || !d.isAttachedToWindow() || d.getVisibility() != View.VISIBLE || d.getAlpha() <= 0.01f) continue;
                if (d instanceof TextView) textInkBox((TextView) d, tmp);
                else tmp.set(0f, 0f, d.getWidth(), d.getHeight());
                restTmp.set(tmp);
                if (mapToRoot(host, d, tmp, true) && tmp.bottom > clockBounds.top) {
                    contentBottom = Math.max(contentBottom, tmp.bottom);
                }
                if (mapToRootLayoutOnly(host, d, restTmp) && restTmp.bottom > clockRestBounds.top) {
                    contentRestBottom = Math.max(contentRestBottom, restTmp.bottom);
                }
            }
        }
        float needed = Float.NEGATIVE_INFINITY, gap = gapDp * density;
        float maxWidgetBottom = maxWidgetBottomInHost(host, gap);
        float minTop = clockBounds.top + Math.min(clockBounds.height() * 0.25f, 36f * density)
                - PUSH_TOLERANCE_DP * density;
        RectF cellBounds = new RectF();
        float[] baseOffset = new float[1];
        boolean anyMarginWidgets = false;
        for (WeakReference<View> ref : frame.widgets) {
            View w = ref.get();
            if (w == null) continue;
            if (!w.isAttachedToWindow() || w.getVisibility() != View.VISIBLE || w.getHeight() <= 0
                    || w.isLayoutRequested()) {
                continue;
            }
            View nativeBlur = findNativeBlurContainer(w);
            if (nativeBlur != null) {
                if (isAboveClockInfoWidget(w, tmp, host, cellBounds, minTop)) {
                    if (fullscreen) releaseFullscreenWidget(w);
                    else releaseDigitalWidget(w);
                    continue;
                }
                tmp.setEmpty();
                if (!collectNativeBlurCardMetrics(w, nativeBlur, host, tmp, true, baseOffset)) continue;
                if (fullscreen) {
                    if (tmp.right > clockRestBounds.left && tmp.left < clockRestBounds.right
                            && tmp.bottom > clockRestBounds.top) {
                        float targetTop = Math.max(0f, Math.min(maxWidgetBottom - tmp.height(), contentRestBottom + gap));
                        alignNativeBlurWidget(w, nativeBlur, baseOffset[0], targetTop, true);
                    } else {
                        releaseFullscreenWidget(w);
                    }
                } else {
                    if (tmp.right > clockRestBounds.left && tmp.left < clockRestBounds.right
                            && tmp.bottom > clockRestBounds.top && contentRestBottom + gap > tmp.top) {
                        float targetTop = Math.max(tmp.top, Math.min(maxWidgetBottom - tmp.height(), contentRestBottom + gap));
                        if (targetTop > tmp.top + 0.5f) {
                            alignNativeBlurWidget(w, nativeBlur, baseOffset[0], targetTop, false);
                        } else {
                            releaseDigitalWidget(w);
                        }
                    } else {
                        releaseDigitalWidget(w);
                    }
                }
                continue;
            }
            if (freezeLegacyWidgets) continue;
            if (fullscreen) {
                if (isAboveClockInfoWidget(w, tmp, host, cellBounds, minTop)) {
                    releaseFullscreenWidget(w);
                    continue;
                }
                tmp.setEmpty();
                collectWidgetBounds(w, host, tmp, cellBounds);
                if (tmp.isEmpty()) continue;
                if (tmp.right > clockBounds.left && tmp.left < clockBounds.right
                        && tmp.bottom > clockBounds.top) {
                    float targetTop = Math.max(0f, Math.min(maxWidgetBottom - tmp.height(), contentBottom + gap));
                    alignFullscreenWidget(w, host, tmp.top, targetTop);
                } else {
                    releaseFullscreenWidget(w);
                }
            } else if (isFullscreenWidget(w, entryName(w))) {
                if (isAboveClockInfoWidget(w, tmp, host, cellBounds, minTop)) {
                    releaseDigitalWidget(w);
                    continue;
                }
                tmp.setEmpty();
                collectWidgetBounds(w, host, tmp, cellBounds);
                if (tmp.isEmpty()) continue;
                if (tmp.right > clockBounds.left && tmp.left < clockBounds.right
                        && tmp.bottom > clockBounds.top && contentBottom + gap > tmp.top) {
                    float targetTop = Math.max(tmp.top, Math.min(maxWidgetBottom - tmp.height(), contentBottom + gap));
                    if (targetTop > tmp.top + 0.5f) alignDigitalWidget(w, host, tmp.top, targetTop);
                    else releaseDigitalWidget(w);
                } else {
                    releaseDigitalWidget(w);
                }
            } else {
                anyMarginWidgets = true;
                tmp.set(0f, 0f, w.getWidth(), w.getHeight());
                if (mapToRoot(host, w, tmp, true)) needed = Math.max(needed, contentBottom + gap - tmp.top);
            }
        }
        if (fullscreen || freezeLegacyWidgets || !anyMarginWidgets) return;
        if (needed == Float.NEGATIVE_INFINITY) return;
        int shift = Math.max(0, Math.round(needed));
        for (WeakReference<View> ref : frame.widgets) {
            View w = ref.get();
            if (w != null && !isFullscreenWidget(w, entryName(w))) pushBy(w, PUSHED.get(w), shift);
        }
    }

    private static void trackWidgets(Frame frame, View host, List<View> found) {
        frame.widgetsDirty = false;
        List<View> stale = new ArrayList<>();
        for (WeakReference<View> ref : frame.widgets) {
            View w = ref.get();
            if (w != null && !found.contains(w)) stale.add(w);
        }
        for (View w : stale) {
            unpush(w, PUSHED.remove(w));
            releaseDigitalWidget(w);
        }
        for (View w : new ArrayList<>(BIG_CLOCK_WIDGET_SHIFT.keySet())) {
            if (w != null && !found.contains(w) && isDescendant(host, w) && w.isShown()) {
                releaseFullscreenWidget(w);
            }
        }
        for (View w : new ArrayList<>(DIGITAL_WIDGET_SHIFT.keySet())) {
            if (w != null && !found.contains(w) && isDescendant(host, w) && w.isShown()) {
                releaseDigitalWidget(w);
            }
        }
        for (Map.Entry<View, NativeBlurState> e : new ArrayList<>(NATIVE_BLUR_STATE.entrySet())) {
            View w = e.getKey();
            NativeBlurState st = e.getValue();
            if (w != null && st != null && st.active && !found.contains(w) && isDescendant(host, w) && w.isShown()) {
                releaseNativeBlurWidget(w, false);
            }
        }
        for (java.util.Iterator<Map.Entry<View, int[]>> it = PUSHED.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<View, int[]> e = it.next();
            View w = e.getKey();
            if (w != null && !found.contains(w) && isDescendant(host, w)) {
                unpush(w, e.getValue());
                it.remove();
            }
        }
        frame.widgets.clear();
        for (View w : found) {
            frame.widgets.add(new WeakReference<>(w));
            if (!HyperBigClock.enabled && !CompactClock.enabled
                    && !isFullscreenWidget(w, entryName(w))
                    && !PUSHED.containsKey(w) && w.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                PUSHED.put(w, new int[]{((ViewGroup.MarginLayoutParams) w.getLayoutParams()).topMargin, 0});
            }
        }
    }

    private static void findBelow(View root, View v, int depth, RectF clock, Set<View> skip, Set<View> holders,
            List<View> out, float density, RectF tmp) {
        if (v.getVisibility() != View.VISIBLE || depth > 40) return;
        if (!holders.contains(v) && (isNotificationSubtree(v) || isDate(v) || isAodView(v))) return;
        if (skip.contains(v)) return;
        String id = entryName(v);
        if ("tools_view".equals(id) || "quick_tools_view".equals(id) || "time_container_deep".equals(id)) return;
        if (v != root && !holders.contains(v)) {
            float h = root.getHeight();
            float minTop = clock.top + Math.min(clock.height() * 0.25f, 36f * density) - PUSH_TOLERANCE_DP * density;
            if (isFullscreenWidget(v, id)) {
                if (isInsideDateContainer(v)) return;
                tmp.setEmpty();
                View nativeBlur = findNativeBlurContainer(v);
                if (nativeBlur != null) {
                    collectNativeBlurCardMetrics(v, nativeBlur, root, tmp, true, null);
                } else {
                    collectWidgetBounds(v, root, tmp, new RectF());
                }
                boolean infoWidget = isInfoWidget(v, id);
                if (!tmp.isEmpty() && tmp.right > clock.left && tmp.left < clock.right
                        && (!infoWidget || tmp.top >= minTop)
                        && tmp.bottom > clock.top && tmp.top < PUSH_MAX_TOP * h) {
                    out.add(v);
                }
                return;
            }
            tmp.set(0f, 0f, v.getWidth(), v.getHeight());
            if (!mapToRoot(root, v, tmp, true)) return;
            if (tmp.width() <= 0f || tmp.height() <= 0f) return;
            if (tmp.right <= clock.left || tmp.left >= clock.right || tmp.bottom <= clock.top) return;
            if (tmp.top >= minTop) {
                if (tmp.top >= PUSH_MAX_TOP * h) return;
                if (tmp.bottom <= PUSH_MAX_BOTTOM * h) {
                    out.add(v);
                    return;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                findBelow(root, g.getChildAt(i), depth + 1, clock, skip, holders, out, density, tmp);
            }
        }
    }

    private static void textInkBox(TextView view, RectF out) {
        Layout layout = view.getLayout();
        if (layout == null || layout.getLineCount() == 0) {
            out.set(0f, 0f, view.getWidth(), view.getHeight());
            return;
        }
        String s = String.valueOf(view.getText());
        Rect ink = new Rect();
        float top = Float.POSITIVE_INFINITY, bottom = Float.NEGATIVE_INFINITY;
        int padTop = view.getExtendedPaddingTop();
        int avail = view.getHeight() - padTop - view.getExtendedPaddingBottom();
        int vg = view.getGravity() & Gravity.VERTICAL_GRAVITY_MASK;
        int vOff = vg == Gravity.BOTTOM ? avail - layout.getHeight()
                : vg == Gravity.CENTER_VERTICAL ? (avail - layout.getHeight()) / 2 : 0;
        float origin = padTop + Math.max(0, vOff) - view.getScrollY() - layout.getLineTop(0);
        CharSequence raw = view.getText();
        if (raw instanceof Spanned) {
            AnalogClock.DialSpan[] dials = ((Spanned) raw).getSpans(0, raw.length(), AnalogClock.DialSpan.class);
            if (dials.length > 0) {
                float baseline = origin + layout.getLineBaseline(0);
                out.set(0f, baseline - dials[0].size, view.getWidth(), baseline);
                return;
            }
            HyperBigClockHook.BigClockSpan[] bigs = ((Spanned) raw).getSpans(0, raw.length(), HyperBigClockHook.BigClockSpan.class);
            if (bigs.length > 0) {
                float baseline = origin + layout.getLineBaseline(0);
                float boxTop = baseline - (bigs[0].height - bigs[0].padBottom);
                out.set(0f, boxTop, view.getWidth(), boxTop + bigs[0].height);
                return;
            }
            CompactClockHook.CompactClockSpan[] compacts = ((Spanned) raw).getSpans(0, raw.length(), CompactClockHook.CompactClockSpan.class);
            if (compacts.length > 0) {
                float baseline = origin + layout.getLineBaseline(0);
                float boxTop = baseline - (compacts[0].height - compacts[0].padBottom);
                out.set(0f, boxTop, view.getWidth(), boxTop + compacts[0].height);
                return;
            }
        }
        for (int line = 0; line < layout.getLineCount(); line++) {
            int start = layout.getLineStart(line), end = Math.min(s.length(), layout.getLineEnd(line));
            while (end > start && (s.charAt(end - 1) == '\n' || s.charAt(end - 1) == '\r')) end--;
            if (end <= start) continue;
            view.getPaint().getTextBounds(s, start, end, ink);
            if (ink.isEmpty()) continue;
            float baseline = origin + layout.getLineBaseline(line);
            top = Math.min(top, baseline + ink.top);
            bottom = Math.max(bottom, baseline + ink.bottom);
        }
        if (bottom > top) out.set(0f, top, view.getWidth(), bottom);
        else out.set(0f, 0f, view.getWidth(), view.getHeight());
    }

    static boolean mapToRoot(View root, View v, RectF r, boolean stock) {
        View cur = v;
        while (cur != root) {
            Matrix m = cur.getMatrix();
            if (!m.isIdentity()) m.mapRect(r);
            r.offset(cur.getLeft(), cur.getTop());
            if (stock) {
                int[] p = PUSHED.get(cur);
                if (p != null && p[1] != 0) r.offset(0f, -p[1]);
                float[] widget = BIG_CLOCK_WIDGET_SHIFT.get(cur);
                if (widget != null && Math.abs(cur.getTranslationY() - widget[0] - widget[1]) < 0.5f) {
                    r.offset(0f, -widget[1]);
                }
                float[] dWidget = DIGITAL_WIDGET_SHIFT.get(cur);
                if (dWidget != null && Math.abs(cur.getTranslationY() - dWidget[0] - dWidget[1]) < 0.5f) {
                    r.offset(0f, -dWidget[1]);
                }
            }
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) return false;
            View pv = (View) p;
            r.offset(-pv.getScrollX(), -pv.getScrollY());
            cur = pv;
        }
        return true;
    }

    private static final class NativeBlurState {
        int stockTopMargin;
        int appliedTopMargin;
        boolean fullscreen;
        boolean active;
    }

    /**
     * Called right after OriginOS 7's {@code WidgetContainer.updateUI} or
     * {@code WidgetPreviewContainer.updateWidgetViewParams} writes {@code WidgetAlign.topAnchor} into
     * {@code blurContainer.LayoutParams.topMargin}. Records the fresh stock anchor and immediately
     * re-applies our active target margin before the next layout/draw frame (zero 1-frame flash).
     */
    static void onNativeWidgetContainerUpdated(View widget) {
        if (widget == null) return;
        View blur = findNativeBlurContainer(widget);
        if (blur == null) return;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) blur.getLayoutParams();
        int freshStock = lp.topMargin;
        NativeBlurState state = NATIVE_BLUR_STATE.get(widget);
        if (state == null) {
            state = new NativeBlurState();
            state.stockTopMargin = freshStock;
            state.appliedTopMargin = freshStock;
            NATIVE_BLUR_STATE.put(widget, state);
            if (AnalogClock.analog || HyperBigClock.enabled || CompactClock.enabled
                    || digitalScale != DEFAULT_DIGITAL_SCALE || AdaptiveClock.isActive()) {
                schedule();
            }
            return;
        }
        state.stockTopMargin = freshStock;
        if (state.active) {
            int reapply = state.fullscreen
                    ? state.appliedTopMargin
                    : Math.max(freshStock, state.appliedTopMargin);
            if (lp.topMargin != reapply) {
                lp.topMargin = reapply;
                blur.setLayoutParams(lp);
            }
            syncNativeAuxiliaryMargins(widget, reapply);
            state.appliedTopMargin = reapply;
            schedule();
        }
    }

    /**
     * Returns OriginOS 7's native {@code WidgetBlurContainer} (or editor {@code previewWidgetBlurContainer})
     * whose {@code LayoutParams.topMargin} is read by {@code WidgetStateAnimator.getBlurContainerTop()},
     * or {@code null} for OriginOS 6 / legacy widget views.
     */
    static View findNativeBlurContainer(View widget) {
        if (widget == null) return null;
        View blur = viewField(widget, "blurContainer", View.class);
        if (blur == null) blur = viewField(widget, "previewWidgetBlurContainer", View.class);
        if (blur == null && widget instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) widget;
            for (int i = 0; i < g.getChildCount(); i++) {
                View child = g.getChildAt(i);
                if (child != null && "WidgetBlurContainer".equals(child.getClass().getSimpleName())) {
                    blur = child;
                    break;
                }
            }
        }
        if (blur != null && blur.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
            return blur;
        }
        return null;
    }

    private static void syncNativeAuxiliaryMargins(View widget, int topMargin) {
        for (String name : new String[]{"fbeLayout", "previewFrameLayout", "widgetContainerStubRv"}) {
            View aux = viewField(widget, name, View.class);
            if (aux != null && aux.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) aux.getLayoutParams();
                if (lp.topMargin != topMargin) {
                    lp.topMargin = topMargin;
                    aux.setLayoutParams(lp);
                }
            }
        }
    }

    /**
     * Measures the widget cards' rest-space bounds in {@code host} (ignoring transient
     * {@code blurContainer.translationY/scaleY} animations) and optionally outputs
     * {@code baseOffset[0] = widgetOriginY + widgetPaddingTop + innerCardTopInBlur}.
     */
    private static boolean collectNativeBlurCardMetrics(View widget, View blur, View host, RectF outRestInHost,
            boolean useStockTop, float[] outBaseOffset) {
        if (widget.getVisibility() != View.VISIBLE || widget.getWidth() <= 0 || widget.getHeight() <= 0) return false;
        if (blur.getVisibility() != View.VISIBLE) return false;
        ViewGroup.MarginLayoutParams blurLp = (ViewGroup.MarginLayoutParams) blur.getLayoutParams();
        RectF localInBlur = new RectF();
        RectF scratch = new RectF();
        collectLocalAppWidgetBounds(blur, blur, localInBlur, scratch);
        if (localInBlur.isEmpty()) {
            if (blur.getWidth() <= 0 || blur.getHeight() <= 0) return false;
            localInBlur.set(blur.getPaddingLeft(), blur.getPaddingTop(),
                    blur.getWidth() - blur.getPaddingRight(), blur.getHeight() - blur.getPaddingBottom());
            if (localInBlur.isEmpty()) localInBlur.set(0f, 0f, blur.getWidth(), blur.getHeight());
        }
        if (localInBlur.isEmpty()) return false;
        float[] widgetOrigin = new float[2];
        if (!layoutOffsetInAncestor(widget, host, widgetOrigin)) return false;
        NativeBlurState state = NATIVE_BLUR_STATE.get(widget);
        int topMargin = (useStockTop && state != null) ? state.stockTopMargin : blurLp.topMargin;
        float blurLeft = blur.getLeft() != 0 ? blur.getLeft() : (widget.getPaddingLeft() + blurLp.leftMargin);
        float baseY = widgetOrigin[1] + widget.getPaddingTop() + localInBlur.top;
        float restTop = baseY + topMargin;
        float restLeft = widgetOrigin[0] + blurLeft + localInBlur.left;
        outRestInHost.set(restLeft, restTop, restLeft + localInBlur.width(), restTop + localInBlur.height());
        if (outBaseOffset != null && outBaseOffset.length > 0) outBaseOffset[0] = baseY;
        return !outRestInHost.isEmpty();
    }

    private static View cachedWidgetCard(View hostView) {
        WeakReference<View> ref = WIDGET_CARD_CACHE.get(hostView);
        if (ref == NO_VIEW_REF) return null;
        View card = ref != null ? ref.get() : null;
        if (card != null && card.isAttachedToWindow() && card.getRootView() == hostView.getRootView()) {
            return card;
        }
        card = findNamedDescendant(hostView, "template_normal_view", 0);
        WIDGET_CARD_CACHE.put(hostView, card != null ? new WeakReference<>(card) : NO_VIEW_REF);
        return card;
    }

    private static void collectLocalAppWidgetBounds(View v, View ancestor, RectF out, RectF scratch) {
        if (v.getVisibility() != View.VISIBLE || v.getWidth() <= 0 || v.getHeight() <= 0) return;
        if (v instanceof AppWidgetHostView) {
            View card = cachedWidgetCard(v);
            if (card != null && card.isShown() && card.getWidth() > 0 && card.getHeight() > 0) {
                scratch.set(0f, 0f, card.getWidth(), card.getHeight());
            } else {
                card = v;
                scratch.set(v.getPaddingLeft(), v.getPaddingTop(),
                        v.getWidth() - v.getPaddingRight(), v.getHeight() - v.getPaddingBottom());
            }
            if (!scratch.isEmpty() && mapToRootLayoutOnly(ancestor, card, scratch)) out.union(scratch);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectLocalAppWidgetBounds(g.getChildAt(i), ancestor, out, scratch);
            }
        }
    }

    private static boolean layoutOffsetInAncestor(View v, View ancestor, float[] outXY) {
        float x = 0f, y = 0f;
        View cur = v;
        while (cur != ancestor) {
            x += cur.getLeft();
            y += cur.getTop();
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) return false;
            View pv = (View) p;
            x -= pv.getScrollX();
            y -= pv.getScrollY();
            cur = pv;
        }
        outXY[0] = x;
        outXY[1] = y;
        return true;
    }

    /** Maps {@code r} from {@code v} into {@code root} using pure layout offsets, ignoring transient view animations. */
    private static boolean mapToRootLayoutOnly(View root, View v, RectF r) {
        View cur = v;
        while (cur != root) {
            r.offset(cur.getLeft(), cur.getTop());
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) return false;
            View pv = (View) p;
            r.offset(-pv.getScrollX(), -pv.getScrollY());
            cur = pv;
        }
        return true;
    }

    /**
     * Positions OriginOS 7 widgets natively by writing {@code blurContainer.LayoutParams.topMargin}
     * (leaving {@code WidgetContainer.translationY == 0} and {@code blurContainer.translationY/scaleY}
     * untouched for {@code WidgetStateAnimator}).
     */
    private static void alignNativeBlurWidget(View widget, View blur, float baseOffset, float targetTop,
            boolean fullscreen) {
        // Ensure no legacy translationY offset lingers on WidgetContainer itself.
        if (BIG_CLOCK_WIDGET_SHIFT.containsKey(widget)) releaseLegacyFullscreenWidget(widget);
        if (DIGITAL_WIDGET_SHIFT.containsKey(widget)) releaseLegacyDigitalWidget(widget);
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) blur.getLayoutParams();
        NativeBlurState state = NATIVE_BLUR_STATE.get(widget);
        if (state == null) {
            state = new NativeBlurState();
            state.stockTopMargin = lp.topMargin;
            state.appliedTopMargin = lp.topMargin;
            NATIVE_BLUR_STATE.put(widget, state);
        } else if (!state.active) {
            state.stockTopMargin = lp.topMargin;
        }
        int wantTopMargin = Math.round(targetTop - baseOffset);
        wantTopMargin = fullscreen ? Math.max(0, wantTopMargin) : Math.max(state.stockTopMargin, wantTopMargin);
        // During AOD -> Keyguard wake, AdaptiveClock digits ramp HEGT from 1 -> target; never pull the
        // widget up on frame 0 only to push it right back down as HEGT expands.
        if (!fullscreen && AdaptiveClock.inWakeTransition && state.active && wantTopMargin < state.appliedTopMargin) {
            wantTopMargin = state.appliedTopMargin;
        }
        if (Math.abs(lp.topMargin - wantTopMargin) > 1) {
            lp.topMargin = wantTopMargin;
            blur.setLayoutParams(lp);
        }
        syncNativeAuxiliaryMargins(widget, lp.topMargin);
        state.active = true;
        state.fullscreen = fullscreen;
        state.appliedTopMargin = lp.topMargin;
    }

    private static void releaseNativeBlurWidget(View widget, boolean fullscreenOnly) {
        if (widget == null) return;
        NativeBlurState state = NATIVE_BLUR_STATE.get(widget);
        if (state == null || !state.active) return;
        if (fullscreenOnly && !state.fullscreen) return;
        View blur = findNativeBlurContainer(widget);
        if (blur != null) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) blur.getLayoutParams();
            if (lp.topMargin != state.stockTopMargin) {
                lp.topMargin = state.stockTopMargin;
                blur.setLayoutParams(lp);
            }
            syncNativeAuxiliaryMargins(widget, state.stockTopMargin);
        }
        state.active = false;
        state.appliedTopMargin = state.stockTopMargin;
    }

    private static void alignFullscreenWidget(View widget, View host, float stockTop, float targetTop) {
        float shift = (targetTop - stockTop) / Math.max(0.05f, ancestorScaleY(widget, host));
        float[] state = BIG_CLOCK_WIDGET_SHIFT.get(widget);
        float current = widget.getTranslationY();
        float base = state != null && Math.abs(current - state[0] - state[1]) < 0.5f ? state[0] : current;
        BIG_CLOCK_WIDGET_SHIFT.put(widget, new float[]{base, shift, targetTop});
        if (Math.abs(current - base - shift) > 0.5f) widget.setTranslationY(base + shift);
    }

    private static void releaseLegacyFullscreenWidget(View widget) {
        float[] state = BIG_CLOCK_WIDGET_SHIFT.remove(widget);
        if (widget != null && state != null && Math.abs(widget.getTranslationY() - state[0] - state[1]) < 0.5f) {
            widget.setTranslationY(state[0]);
        }
    }

    private static void releaseFullscreenWidget(View widget) {
        releaseLegacyFullscreenWidget(widget);
        releaseNativeBlurWidget(widget, true);
    }

    private static void releaseFullscreenWidgets() {
        for (View widget : new ArrayList<>(BIG_CLOCK_WIDGET_SHIFT.keySet())) releaseLegacyFullscreenWidget(widget);
        for (View widget : new ArrayList<>(NATIVE_BLUR_STATE.keySet())) releaseNativeBlurWidget(widget, true);
    }

    private static void alignDigitalWidget(View widget, View host, float stockTop, float targetTop) {
        float shift = (targetTop - stockTop) / Math.max(0.05f, ancestorScaleY(widget, host));
        float[] state = DIGITAL_WIDGET_SHIFT.get(widget);
        float current = widget.getTranslationY();
        float base = state != null && Math.abs(current - state[0] - state[1]) < 0.5f ? state[0] : current;
        DIGITAL_WIDGET_SHIFT.put(widget, new float[]{base, shift, targetTop});
        if (Math.abs(current - base - shift) > 0.5f) widget.setTranslationY(base + shift);
    }

    private static void releaseLegacyDigitalWidget(View widget) {
        float[] state = DIGITAL_WIDGET_SHIFT.remove(widget);
        if (widget != null && state != null && Math.abs(widget.getTranslationY() - state[0] - state[1]) < 0.5f) {
            widget.setTranslationY(state[0]);
        }
    }

    private static void releaseDigitalWidget(View widget) {
        releaseLegacyDigitalWidget(widget);
        releaseNativeBlurWidget(widget, false);
    }

    /**
     * Keeps the widget's visual top pinned to its lock-screen {@code targetTop} ({@code state[2]}) across
     * sleep, AOD, and {@code aod_to_keyguard} wake animations while OriginOS animates the inner
     * {@code blurContainer} translation/scale. Holding through wake prevents the widget from sliding
     * down with {@code blurContainer} and then snapping back up when the wake transition ends.
     */
    private static void holdDigitalWidgetPositions(View root) {
        if (root == null || DIGITAL_WIDGET_SHIFT.isEmpty()) return;
        RectF bounds = new RectF();
        RectF scratch = new RectF();
        for (Map.Entry<View, float[]> entry : new ArrayList<>(DIGITAL_WIDGET_SHIFT.entrySet())) {
            View widget = entry.getKey();
            float[] state = entry.getValue();
            if (widget == null || state == null || !widget.isShown() || widget.getRootView() != root) continue;
            View host = keyguardHost(widget, root);
            bounds.setEmpty();
            collectWidgetBounds(widget, host, bounds, scratch);
            if (!bounds.isEmpty()) alignDigitalWidget(widget, host, bounds.top, state[2]);
        }
    }

    /**
     * Lowest screen Y that an Adaptive Clock digit may stretch down to without touching a bottom-pinned
     * widget (i.e. when {@code WidgetContainer} has already reached {@code tools_view} and cannot be pushed
     * further down). Returns {@link Float#POSITIVE_INFINITY} when widgets have room to move or none overlap.
     */
    static float widgetStretchCeilingScreenY(View clockView, View decorRoot,
            float digitLeftScreenX, float digitRightScreenX, float baselineScreenY) {
        if (clockView == null || decorRoot == null) return Float.POSITIVE_INFINITY;
        View host = keyguardHost(clockView, decorRoot);
        if (host == null || host.getHeight() <= 0) return Float.POSITIVE_INFINITY;
        List<View> widgets = cachedHostWidgets(host);
        if (widgets.isEmpty()) return Float.POSITIVE_INFINITY;
        int[] hostLoc = new int[2];
        host.getLocationOnScreen(hostLoc);
        float density = host.getResources().getDisplayMetrics().density;
        float gap = ADAPTIVE_WIDGET_GAP_DP * density;
        float maxWidgetBottom = maxWidgetBottomInHost(host, gap);
        RectF bounds = new RectF();
        RectF scratch = new RectF();
        float ceiling = Float.POSITIVE_INFINITY;
        for (View w : widgets) {
            if (!w.isAttachedToWindow() || w.getVisibility() != View.VISIBLE) continue;
            bounds.setEmpty();
            View nativeBlur = findNativeBlurContainer(w);
            if (nativeBlur != null) {
                collectNativeBlurCardMetrics(w, nativeBlur, host, bounds, false, null);
            } else {
                collectWidgetBounds(w, host, bounds, scratch);
            }
            if (bounds.isEmpty()) continue;
            float wLeft = hostLoc[0] + bounds.left;
            float wRight = hostLoc[0] + bounds.right;
            if (wRight <= digitLeftScreenX || wLeft >= digitRightScreenX) continue;
            float wTop = hostLoc[1] + bounds.top;
            if (wTop < baselineScreenY - 12f * density) continue;
            float lowestPossibleWidgetTop = hostLoc[1] + Math.max(bounds.top, maxWidgetBottom - bounds.height());
            ceiling = Math.min(ceiling, lowestPossibleWidgetTop - gap);
        }
        return ceiling;
    }

    private static List<View> cachedHostWidgets(View host) {
        List<WeakReference<View>> refs = HOST_WIDGETS_CACHE.get(host);
        List<View> out = new ArrayList<>();
        if (refs != null) {
            boolean allValid = true;
            for (WeakReference<View> r : refs) {
                View w = r.get();
                if (w != null && w.isAttachedToWindow() && w.getRootView() == host.getRootView()) {
                    out.add(w);
                } else {
                    allValid = false;
                }
            }
            if (allValid) return out;
            out.clear();
        }
        findFullscreenWidgets(host, out);
        List<WeakReference<View>> nextRefs = new ArrayList<>(out.size());
        for (View w : out) nextRefs.add(new WeakReference<>(w));
        HOST_WIDGETS_CACHE.put(host, nextRefs);
        return out;
    }

    private static void holdFullscreenWidgetPositions(View root) {
        if (root == null || BIG_CLOCK_WIDGET_SHIFT.isEmpty()) return;
        RectF bounds = new RectF();
        RectF scratch = new RectF();
        for (Map.Entry<View, float[]> entry : new ArrayList<>(BIG_CLOCK_WIDGET_SHIFT.entrySet())) {
            View widget = entry.getKey();
            float[] state = entry.getValue();
            if (widget == null || state == null || !widget.isShown() || widget.getRootView() != root) continue;
            View host = keyguardHost(widget, root);
            bounds.setEmpty();
            collectWidgetBounds(widget, host, bounds, scratch);
            if (!bounds.isEmpty()) alignFullscreenWidget(widget, host, bounds.top, state[2]);
        }
    }

    private static float maxWidgetBottomInHost(View host, float gap) {
        float hostH = host.getHeight();
        WeakReference<View> cachedRef = TOOLS_VIEW_CACHE.get(host);
        View tools;
        if (cachedRef == NO_VIEW_REF) {
            tools = null;
        } else {
            tools = cachedRef != null ? cachedRef.get() : null;
            if (tools == null || !tools.isAttachedToWindow() || tools.getRootView() != host.getRootView()) {
                tools = findNamedDescendant(host, "tools_view", 0);
                if (tools == null) tools = findNamedDescendant(host, "quick_tools_view", 0);
                TOOLS_VIEW_CACHE.put(host, tools != null ? new WeakReference<>(tools) : NO_VIEW_REF);
            }
        }
        if (tools != null && tools.isShown() && tools.getHeight() > 0) {
            RectF r = new RectF(0f, 0f, tools.getWidth(), tools.getHeight());
            if (mapToRoot(host, tools, r, false) && r.top > hostH * 0.65f && r.top < hostH) {
                return Math.max(hostH * 0.5f, r.top - gap);
            }
        }
        return hostH;
    }

    private static void pushBy(View v, int[] p, int shift) {
        if (p == null) return;
        ViewGroup.LayoutParams raw = v.getLayoutParams();
        if (!(raw instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
        int cur = lp.topMargin;
        if (cur != p[0] + p[1]) p[0] = cur;
        int next = p[0] + shift;
        if (cur != next) {
            lp.topMargin = next;
            v.setLayoutParams(lp);
        }
        p[1] = shift;
    }

    private static void unpush(View v, int[] p) {
        if (v == null || p == null || p[1] == 0) return;
        ViewGroup.LayoutParams raw = v.getLayoutParams();
        if (!(raw instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
        if (lp.topMargin == p[0] + p[1]) {
            lp.topMargin = p[0];
            v.setLayoutParams(lp);
        }
    }

    private static boolean isDescendant(View root, View v) {
        for (View cur = v; cur != null; cur = parent(cur)) {
            if (cur == root) return true;
        }
        return false;
    }

    private static void releaseFramePushed(Frame frame) {
        for (WeakReference<View> ref : frame.widgets) {
            View w = ref.get();
            if (w != null) {
                unpush(w, PUSHED.remove(w));
                releaseDigitalWidget(w);
            }
        }
        frame.widgets.clear();
        frame.widgetsDirty = true;
    }

    private static void releaseAllPushed() {
        for (Map.Entry<View, int[]> e : new ArrayList<>(PUSHED.entrySet())) unpush(e.getKey(), e.getValue());
        PUSHED.clear();
        for (View widget : new ArrayList<>(DIGITAL_WIDGET_SHIFT.keySet())) releaseLegacyDigitalWidget(widget);
        DIGITAL_WIDGET_SHIFT.clear();
        for (Map.Entry<View, NativeBlurState> e : new ArrayList<>(NATIVE_BLUR_STATE.entrySet())) {
            if (e.getValue() != null && !e.getValue().fullscreen) {
                releaseNativeBlurWidget(e.getKey(), false);
            }
        }
    }

    // ------------------------------------------------------------------ HyperOS Big Clock full-screen framing

    /**
     * Positions HyperOS Big Clock full-screen like HyperOS 3:
     * <ul>
     *   <li>Hides the duplicate date and lock icon, and positions widgets below the rendered clock.</li>
     *   <li>Removes horizontal side margins on {@code time_view} and unclips ancestors so edge-to-edge digits
     *       never clip horizontally.</li>
     *   <li>Locks every Big Clock TextView ({@code hourView} and {@code hourViewDof}) to the EXACT same screen
     *       position and visual scale while OriginOS animates its clock containers.</li>
     * </ul>
     */
    private static void applyBigClockFullscreen(Frame frame, boolean isAod, boolean freezeLegacyWidgets) {
        View root = frame.root.get();
        if (root == null || !root.isAttachedToWindow()) return;
        TextView anchor = null;
        for (WeakReference<TextView> ref : frame.clocks) {
            TextView c = ref.get();
            if (c != null && c.isAttachedToWindow() && c.getVisibility() == View.VISIBLE
                    && (getBigClockSpan(c) != null || getCompactClockSpan(c) != null)) {
                anchor = c;
                break;
            }
        }
        if (anchor == null) return;
        View host = keyguardHost(anchor, root);
        if (!isLockHost(host)) return;
        int hostW = host.getWidth(), hostH = host.getHeight();
        if (hostW <= 0 || hostH <= 0) return;

        boolean aodAnim = HyperBigClock.enabled && HyperBigClock.isAodAnimating();
        // Hide duplicate date and lock-screen indicators outside the editor preview (skip tree walks on steady frames).
        if (!aodAnim && "KeyguardOsView".equals(host.getClass().getSimpleName())) {
            if (frame.clutterDirty) {
                frame.clutterDirty = false;
                hideBigClockClutter(host, 0);
            } else {
                enforceBigClockClutterHidden();
            }
        }
        if (!aodAnim && !isAod && (frame.widgetsDirty || frame.widgets.isEmpty()) && !host.isLayoutRequested()) {
            List<View> widgets = new ArrayList<>();
            findFullscreenWidgets(host, widgets);
            trackWidgets(frame, host, widgets);
        }

        // 2. Unclip ancestors, expand time_view side margins to full width, and lock position + scale
        //    identically across Lock Screen, AOD, and AOD<->Keyguard transitions (zero jump / zero shrink).
        RectF box = new RectF();
        for (WeakReference<TextView> ref : frame.clocks) {
            TextView c = ref.get();
            if (c == null || !c.isAttachedToWindow() || c.getVisibility() != View.VISIBLE) continue;
            if (keyguardHost(c, root) != host) continue;
            HyperBigClockHook.BigClockSpan bigSpan = getBigClockSpan(c);
            CompactClockHook.CompactClockSpan compactSpan = bigSpan == null ? getCompactClockSpan(c) : null;
            if (bigSpan == null && compactSpan == null) continue;
            if (!aodAnim) {
                unclipAncestors(c, host);
                expandTimeViewMargins(c, host, isAod);
            } else {
                View timeView = findNamedAncestor(c, "time_view");
                if (timeView != null) {
                    if (Math.abs(timeView.getTranslationX()) > 0.05f) timeView.setTranslationX(0f);
                    if (Math.abs(timeView.getTranslationY()) > 0.05f) timeView.setTranslationY(0f);
                    if (Math.abs(timeView.getScaleX() - 1f) > 0.001f) timeView.setScaleX(1f);
                    if (Math.abs(timeView.getScaleY() - 1f) > 0.001f) timeView.setScaleY(1f);
                }
            }
            if (c.isLayoutRequested()) continue;
            positionBigClockView(c, host, bigSpan, box, 0.05f);
        }
        // Native OS 7 blurContainer.topMargin is updated when awake; legacy OS 6 containers stay frozen during wake.
        if (!isAod && !aodAnim) updateWidgetPush(frame, false, true, WIDGET_GAP_DP, freezeLegacyWidgets);
    }

    /**
     * Lightweight O(1) per-VSYNC updater used during the HyperOS Lock Screen <-> AOD animation.
     * Avoids full view-tree scans so translation and scale compensation run smoothly at 120 FPS.
     */
    static void updateBigClockAodPosition() {
        if (!onMain() || !HyperBigClock.enabled || BIG_CLOCK_SHIFT.isEmpty()) return;
        for (TextView c : BIG_CLOCK_SHIFT.keySet()) {
            if (c == null || !c.isAttachedToWindow() || c.getVisibility() != View.VISIBLE
                    || c.isLayoutRequested()) continue;
            HyperBigClockHook.BigClockSpan bigSpan = getBigClockSpan(c);
            if (bigSpan == null) continue;
            View host = keyguardHost(c, c.getRootView());
            if (!isLockHost(host) || host.getWidth() <= 0 || host.getHeight() <= 0) continue;
            View timeView = findNamedAncestor(c, "time_view");
            if (timeView != null) {
                if (Math.abs(timeView.getTranslationX()) > 0.05f) timeView.setTranslationX(0f);
                if (Math.abs(timeView.getTranslationY()) > 0.05f) timeView.setTranslationY(0f);
                if (Math.abs(timeView.getScaleX() - 1f) > 0.001f) timeView.setScaleX(1f);
                if (Math.abs(timeView.getScaleY() - 1f) > 0.001f) timeView.setScaleY(1f);
            }
            positionBigClockView(c, host, bigSpan, AOD_ANIM_BOX, 0.05f);
            holdFullscreenWidgetPositions(c.getRootView());
        }
    }

    private static void positionBigClockView(TextView c, View host, HyperBigClockHook.BigClockSpan bigSpan,
            RectF box, float epsilon) {
        if (!clockInkBox(c, box)) return;
        float[] state = BIG_CLOCK_SHIFT.get(c);
        if (state == null) {
            state = new float[]{c.getTranslationX(), c.getTranslationY(), c.getScaleX(), c.getScaleY()};
            BIG_CLOCK_SHIFT.put(c, state);
        }
        int hostW = host.getWidth(), hostH = host.getHeight();
        float inkHeight = box.height();
        float defaultTop = bigSpan != null
                ? HyperBigClock.targetTopInHost(bigSpan.style, hostH, Math.round(inkHeight))
                : CompactClock.targetTopInHost(hostH);
        float placedTop = placedClockTopInHost(c, host);
        float maxTop = Math.max(defaultTop, hostH - inkHeight - hostH * 0.04f);
        float lockTop = placedTop >= 0f
                ? Math.max(defaultTop, Math.min(placedTop, maxTop))
                : defaultTop;
        float targetTop = lockTop;
        if (bigSpan != null) {
            float aodProg = HyperBigClock.currentAodProgress(bigSpan.aod || isAodView(c));
            if (aodProg > 0.001f) {
                float aodTop = HyperBigClock.aodCenterTopInHost(hostH, Math.round(inkHeight));
                targetTop = lockTop + (aodTop - lockTop) * aodProg;
            }
        }
        // Counter ancestor animations while keeping the clock at exact 1:1 visual scale.
        float ancSx = clampAncestorScale(ancestorScaleX(c, host));
        float ancSy = clampAncestorScale(ancestorScaleY(c, host));
        float wantSx = 1f / ancSx;
        float wantSy = 1f / ancSy;
        if (Math.abs(c.getScaleX() - wantSx) > 0.001f) {
            c.setPivotX(c.getWidth() / 2f);
            c.setPivotY(0f);
            c.setScaleX(wantSx);
        }
        if (Math.abs(c.getScaleY() - wantSy) > 0.001f) {
            c.setPivotX(c.getWidth() / 2f);
            c.setPivotY(0f);
            c.setScaleY(wantSy);
        }

        if (!mapToRoot(host, c, box, false)) return;

        float errX = hostW / 2f - box.centerX();
        float errY = targetTop - box.top;
        if (Math.abs(errX) > epsilon) {
            c.setTranslationX(c.getTranslationX() + errX / ancSx);
        }
        if (Math.abs(errY) > epsilon) {
            c.setTranslationY(c.getTranslationY() + errY / ancSy);
        }
    }

    static boolean fullscreenWidgetInkBox(TextView view, RectF out) {
        Layout layout = view.getLayout();
        if (layout == null || layout.getLineCount() == 0) return false;
        int heightAboveBaseline;
        HyperBigClockHook.BigClockSpan big = getBigClockSpan(view);
        if (big != null) {
            big.inkBounds(view.getPaint(), out);
            heightAboveBaseline = big.height - big.padBottom;
        } else {
            CompactClockHook.CompactClockSpan compact = getCompactClockSpan(view);
            if (compact == null) return false;
            compact.inkBounds(view.getPaint(), out);
            heightAboveBaseline = compact.height - compact.padBottom;
        }
        if (out.isEmpty()) return false;
        int padTop = view.getExtendedPaddingTop();
        int space = view.getHeight() - padTop - view.getExtendedPaddingBottom() - layout.getHeight();
        int gravity = view.getGravity() & Gravity.VERTICAL_GRAVITY_MASK;
        int offset = gravity == Gravity.BOTTOM ? space : gravity == Gravity.CENTER_VERTICAL ? space / 2 : 0;
        float left = view.getCompoundPaddingLeft() + layout.getLineLeft(0) - view.getScrollX();
        float baseline = padTop + Math.max(0, offset) + layout.getLineBaseline(0)
                - view.getScrollY() - layout.getLineTop(0);
        out.offset(left, baseline - heightAboveBaseline);
        return true;
    }

    private static void findFullscreenWidgets(View view, List<View> widgets) {
        if (view.getVisibility() != View.VISIBLE || isAodView(view) || isNotificationSubtree(view)) return;
        String id = entryName(view);
        if ("tools_view".equals(id) || "quick_tools_view".equals(id) || "time_container_deep".equals(id)) return;
        if (isFullscreenWidget(view, id)) {
            if (!isInsideDateContainer(view)) widgets.add(view);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                findFullscreenWidgets(group.getChildAt(i), widgets);
            }
        }
    }

    private static boolean isInfoWidget(View view, String id) {
        return "InfoWidgetContainer".equals(view.getClass().getSimpleName()) || "info".equals(id);
    }

    private static boolean isAboveClockInfoWidget(View w, RectF tmp, View host, RectF cellBounds, float minTop) {
        if (isInsideDateContainer(w)) return true;
        if (!isInfoWidget(w, entryName(w))) return false;
        tmp.setEmpty();
        collectWidgetBounds(w, host, tmp, cellBounds);
        return !tmp.isEmpty() && tmp.top < minTop;
    }

    private static boolean isFullscreenWidget(View view, String id) {
        String simple = view.getClass().getSimpleName();
        return "keyguard_widget_container".equals(id) || "WidgetContainer".equals(simple)
                || "WidgetPreviewContainer".equals(simple)
                || "InfoWidgetContainer".equals(simple)
                || view instanceof AppWidgetHostView;
    }

    private static void collectWidgetBounds(View view, View host, RectF out, RectF scratch) {
        if (view.getVisibility() != View.VISIBLE || view.getWidth() <= 0 || view.getHeight() <= 0) return;
        collectAppWidgetBounds(view, host, out, scratch);
        if (!out.isEmpty()) return;
        scratch.set(view.getPaddingLeft(), view.getPaddingTop(),
                view.getWidth() - view.getPaddingRight(), view.getHeight() - view.getPaddingBottom());
        if (scratch.isEmpty()) scratch.set(0f, 0f, view.getWidth(), view.getHeight());
        if (!scratch.isEmpty() && mapToRoot(host, view, scratch, true)) out.union(scratch);
    }

    private static void collectAppWidgetBounds(View view, View host, RectF out, RectF scratch) {
        if (view.getVisibility() != View.VISIBLE || view.getWidth() <= 0 || view.getHeight() <= 0) return;
        if (view instanceof AppWidgetHostView) {
            // Vivo's templates add a transparent inset around the actual card in each widget cell.
            View card = cachedWidgetCard(view);
            if (card != null && card.isShown() && card.getWidth() > 0 && card.getHeight() > 0) {
                scratch.set(0f, 0f, card.getWidth(), card.getHeight());
            } else {
                card = view;
                scratch.set(view.getPaddingLeft(), view.getPaddingTop(),
                        view.getWidth() - view.getPaddingRight(), view.getHeight() - view.getPaddingBottom());
            }
            if (!scratch.isEmpty() && mapToRoot(host, card, scratch, true)) out.union(scratch);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectAppWidgetBounds(group.getChildAt(i), host, out, scratch);
            }
        }
    }

    private static float clampAncestorScale(float s) {
        return Math.max(0.65f, Math.min(1.5f, s));
    }

    private static void expandTimeViewMargins(View c, View host, boolean isAod) {
        int hostW = host.getWidth(), hostH = host.getHeight();
        // Ensure hourView itself wraps its full BigClockSpan height rather than being constrained by a fixed row height.
        ViewGroup.LayoutParams clp = c.getLayoutParams();
        if (clp != null && clp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            if (!BIG_CLOCK_CONTAINER.containsKey(c)) {
                BIG_CLOCK_CONTAINER.put(c, new int[]{clp.width, clp.height, 0, 0});
            }
            clp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            c.setLayoutParams(clp);
        }
        for (View cur = parent(c); cur != null && cur != host; cur = parent(cur)) {
            String entry = entryName(cur);
            if ("time_view".equals(entry)) {
                // Keep time_view full-screen [0, 0, hostW, hostH] with forceHasOverlappingRendering(false)
                // so HWUI never clips Big Clock digits in an offscreen saveLayer when alpha < 1.
                // Only reset time_view's transform during AOD: while awake, OriginOS 7's S*StateAnimator
                // reads time_view's translation/scale during continuous notification scrolling, so zeroing
                // it on every pre-draw fights S*StateAnimator and makes the clock stutter while scrolling.
                if (BIG_CLOCK_NON_OVERLAPPING.add(cur)) {
                    try { cur.forceHasOverlappingRendering(false); } catch (Throwable ignored) { }
                }
                if (isAod || HyperBigClock.enabled) {
                    if (!BIG_CLOCK_TIMEVIEW_TRANSFORM.containsKey(cur)) {
                        BIG_CLOCK_TIMEVIEW_TRANSFORM.put(cur, new float[]{
                                cur.getTranslationX(), cur.getTranslationY(), cur.getScaleX(), cur.getScaleY()
                        });
                    }
                    if (Math.abs(cur.getTranslationX()) > 0.5f) cur.setTranslationX(0f);
                    if (Math.abs(cur.getTranslationY()) > 0.5f) cur.setTranslationY(0f);
                    if (Math.abs(cur.getScaleX() - 1f) > 0.002f) cur.setScaleX(1f);
                    if (Math.abs(cur.getScaleY() - 1f) > 0.002f) cur.setScaleY(1f);
                    if (HyperBigClock.enabled && !isAod && cur.getAlpha() < 0.99f) {
                        cur.setAlpha(1f);
                    }
                }

                ViewGroup.LayoutParams raw = cur.getLayoutParams();
                if (!(raw instanceof ViewGroup.MarginLayoutParams)) continue;
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
                boolean needWidth = hostW > 0 && lp.width != hostW && lp.width != ViewGroup.LayoutParams.MATCH_PARENT;
                boolean needHeight = hostH > 0
                        ? (lp.height != hostH && lp.height != ViewGroup.LayoutParams.MATCH_PARENT)
                        : lp.height != ViewGroup.LayoutParams.WRAP_CONTENT;
                boolean needMargins = lp.leftMargin != 0 || lp.topMargin != 0
                        || lp.rightMargin != 0 || lp.bottomMargin != 0;
                boolean needPad = cur.getPaddingLeft() != 0 || cur.getPaddingTop() != 0
                        || cur.getPaddingRight() != 0 || cur.getPaddingBottom() != 0;
                if (needWidth || needHeight || needMargins || needPad) {
                    int[] saved = BIG_CLOCK_MARGINS.get(cur);
                    if (saved == null) {
                        BIG_CLOCK_MARGINS.put(cur, new int[]{
                                lp.width, lp.height,
                                lp.leftMargin, lp.topMargin, lp.rightMargin, lp.bottomMargin,
                                cur.getPaddingLeft(), cur.getPaddingTop(),
                                cur.getPaddingRight(), cur.getPaddingBottom()
                        });
                    } else if (BIG_CLOCK_TIMEVIEW_LP.get(cur) != lp || lp.topMargin != 0) {
                        // OriginOS updated time_view's placement (e.g. user dragged the clock lower/higher).
                        saved[3] = lp.topMargin;
                    }
                    if (needWidth) lp.width = hostW;
                    if (needHeight) lp.height = hostH > 0 ? hostH : ViewGroup.LayoutParams.WRAP_CONTENT;
                    lp.leftMargin = 0;
                    lp.topMargin = 0;
                    lp.rightMargin = 0;
                    lp.bottomMargin = 0;
                    if (needWidth || needHeight || needMargins) cur.setLayoutParams(lp);
                    if (needPad) cur.setPadding(0, 0, 0, 0);
                }
                BIG_CLOCK_TIMEVIEW_LP.put(cur, lp);
            } else if ("time_container".equals(entry) || "time_container_deep".equals(entry)) {
                if (BIG_CLOCK_NON_OVERLAPPING.add(cur)) {
                    try { cur.forceHasOverlappingRendering(false); } catch (Throwable ignored) { }
                }
                // OriginOS constrains time_container above tools_view (~2073px), which clips tall Big Clocks
                // and prevents them from extending cleanly underneath the fingerprint icon like HyperOS 3.
                ViewGroup.LayoutParams raw = cur.getLayoutParams();
                if (raw == null) continue;
                int aboveRule = 0;
                if (raw instanceof android.widget.RelativeLayout.LayoutParams) {
                    aboveRule = ((android.widget.RelativeLayout.LayoutParams) raw).getRule(android.widget.RelativeLayout.ABOVE);
                }
                int bottomMargin = raw instanceof ViewGroup.MarginLayoutParams
                        ? ((ViewGroup.MarginLayoutParams) raw).bottomMargin : 0;
                boolean needH = hostH > 0 && raw.height != hostH && raw.height != ViewGroup.LayoutParams.MATCH_PARENT;
                if (needH || aboveRule != 0 || bottomMargin != 0) {
                    if (!BIG_CLOCK_CONTAINER.containsKey(cur)) {
                        BIG_CLOCK_CONTAINER.put(cur, new int[]{raw.width, raw.height, aboveRule, bottomMargin});
                    }
                    if (hostH > 0) raw.height = hostH;
                    if (raw instanceof android.widget.RelativeLayout.LayoutParams && aboveRule != 0) {
                        ((android.widget.RelativeLayout.LayoutParams) raw).removeRule(android.widget.RelativeLayout.ABOVE);
                    }
                    if (raw instanceof ViewGroup.MarginLayoutParams) {
                        ((ViewGroup.MarginLayoutParams) raw).bottomMargin = 0;
                    }
                    cur.setLayoutParams(raw);
                }
            }
        }
    }

    private static float placedClockTopInHost(TextView clock, View host) {
        View timeView = findNamedAncestor(clock, "time_view");
        float marginTop = -1f;
        for (Object comp : new ArrayList<>(COMPONENTS)) {
            if (comp == null) continue;
            boolean matches = false;
            if (timeView != null) {
                View tv = viewField(comp, "timeView", View.class);
                View tvDof = viewField(comp, "timeViewDof", View.class);
                matches = timeView == tv || timeView == tvDof;
            }
            if (!matches) {
                matches = clock == AnalogClock.primaryView(comp, false)
                        || clock == AnalogClock.primaryView(comp, true);
            }
            if (!matches) continue;
            Field f = PluginHooks.findField(comp.getClass(), "timeViewMarginTop");
            if (f != null) {
                try {
                    Object v = f.get(comp);
                    if (v instanceof Number) {
                        float mt = ((Number) v).floatValue();
                        if (mt >= 0f) {
                            marginTop = mt;
                            break;
                        }
                    }
                } catch (IllegalAccessException | RuntimeException ignored) { }
            }
        }
        if (marginTop < 0f && timeView != null) {
            int[] saved = BIG_CLOCK_MARGINS.get(timeView);
            if (saved != null && saved.length > 3 && saved[3] > 0) {
                marginTop = saved[3];
            } else if (timeView.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                int mt = ((ViewGroup.MarginLayoutParams) timeView.getLayoutParams()).topMargin;
                if (mt > 0) marginTop = mt;
            }
        }
        if (marginTop < 0f) return -1f;
        View parent = timeView != null ? parent(timeView) : null;
        if (parent != null && parent != host) {
            RectF origin = new RectF(0f, 0f, 1f, 1f);
            if (mapToRoot(host, parent, origin, false)) {
                return origin.top + marginTop;
            }
        }
        return marginTop;
    }

    private static HyperBigClockHook.BigClockSpan getBigClockSpan(TextView tv) {
        CharSequence raw = tv != null ? tv.getText() : null;
        if (!(raw instanceof Spanned)) return null;
        HyperBigClockHook.BigClockSpan[] spans =
                ((Spanned) raw).getSpans(0, raw.length(), HyperBigClockHook.BigClockSpan.class);
        return spans.length > 0 ? spans[0] : null;
    }

    private static CompactClockHook.CompactClockSpan getCompactClockSpan(TextView tv) {
        CharSequence raw = tv != null ? tv.getText() : null;
        if (!(raw instanceof Spanned)) return null;
        CompactClockHook.CompactClockSpan[] spans =
                ((Spanned) raw).getSpans(0, raw.length(), CompactClockHook.CompactClockSpan.class);
        return spans.length > 0 ? spans[0] : null;
    }

    private static boolean compactClockSpanBox(TextView view, CompactClockHook.CompactClockSpan span, RectF out) {
        Layout layout = view.getLayout();
        if (layout == null || layout.getLineCount() == 0) return false;
        int padTop = view.getExtendedPaddingTop();
        int avail = view.getHeight() - padTop - view.getExtendedPaddingBottom();
        int vg = view.getGravity() & Gravity.VERTICAL_GRAVITY_MASK;
        int vOff = vg == Gravity.BOTTOM ? avail - layout.getHeight()
                : vg == Gravity.CENTER_VERTICAL ? (avail - layout.getHeight()) / 2 : 0;
        float origin = padTop + Math.max(0, vOff) - view.getScrollY() - layout.getLineTop(0);
        float baseline = origin + layout.getLineBaseline(0);
        float left = view.getCompoundPaddingLeft() + layout.getLineLeft(0);
        float boxTop = baseline - (span.height - span.padBottom);
        out.set(left + span.padX, boxTop + span.padTop,
                left + span.width - span.padX, boxTop + span.height - span.padBottom);
        return out.width() > 0f && out.height() > 0f;
    }

    private static boolean bigClockSpanBox(TextView view, HyperBigClockHook.BigClockSpan span, RectF out) {
        Layout layout = view.getLayout();
        if (layout == null || layout.getLineCount() == 0) return false;
        int padTop = view.getExtendedPaddingTop();
        int avail = view.getHeight() - padTop - view.getExtendedPaddingBottom();
        int vg = view.getGravity() & Gravity.VERTICAL_GRAVITY_MASK;
        int vOff = vg == Gravity.BOTTOM ? avail - layout.getHeight()
                : vg == Gravity.CENTER_VERTICAL ? (avail - layout.getHeight()) / 2 : 0;
        float origin = padTop + Math.max(0, vOff) - view.getScrollY() - layout.getLineTop(0);
        float baseline = origin + layout.getLineBaseline(0);
        float left = view.getCompoundPaddingLeft() + layout.getLineLeft(0);
        float boxTop = baseline - (span.height - span.padBottom);
        // Align on the visible ink area inside the span's bleed padding.
        out.set(left + span.padX, boxTop + span.padTop,
                left + span.width - span.padX, boxTop + span.height - span.padBottom);
        return out.width() > 0f && out.height() > 0f;
    }

    private static float ancestorScaleX(View v, View host) {
        float s = 1f;
        for (View cur = parent(v); cur != null && cur != host; cur = parent(cur)) {
            float sx = cur.getScaleX();
            if (sx > 0.05f) s *= sx;
        }
        return s;
    }

    private static float ancestorScaleY(View v, View host) {
        float s = 1f;
        for (View cur = parent(v); cur != null && cur != host; cur = parent(cur)) {
            float sy = cur.getScaleY();
            if (sy > 0.05f) s *= sy;
        }
        return s;
    }

    private static void unclipAncestors(View v, View host) {
        for (View cur = parent(v); cur != null && cur != host; cur = parent(cur)) {
            if (!(cur instanceof ViewGroup)) continue;
            ViewGroup g = (ViewGroup) cur;
            if (!BIG_CLOCK_CLIP.containsKey(g)) {
                BIG_CLOCK_CLIP.put(g, new boolean[]{g.getClipChildren(), g.getClipToPadding()});
            }
            if (g.getClipChildren()) g.setClipChildren(false);
            if (g.getClipToPadding()) g.setClipToPadding(false);
        }
    }

    private static void hideBigClockClutter(View v, int depth) {
        if (v == null || depth > 24 || v.getVisibility() == View.GONE || isNotificationSubtree(v)) return;
        String entry = entryName(v);
        boolean infoWidget = isInfoWidget(v, entry);
        if (!infoWidget && isFullscreenWidget(v, entry)) return;
        boolean clutter = infoWidget
                || "tv_date_and_week".equals(entry)
                || "tv_chinese_date".equals(entry)
                || "battery_gradient_frame_layout".equals(entry)
                || "battery_layout_inside".equals(entry)
                || "battery_layout_outside".equals(entry)
                || "ll_fulltype_charge".equals(entry);
        if (clutter) {
            if (v.getVisibility() == View.VISIBLE) {
                BIG_CLOCK_HIDDEN.add(v);
                v.setVisibility(View.INVISIBLE);
            }
            return;
        }
        // Never hide bottom shortcuts, notifications, or wallpaper layers.
        if ("tools_view".equals(entry) || "quick_tools_view".equals(entry)) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                hideBigClockClutter(g.getChildAt(i), depth + 1);
            }
        }
    }

    private static void enforceBigClockClutterHidden() {
        if (BIG_CLOCK_HIDDEN.isEmpty()) return;
        for (View v : BIG_CLOCK_HIDDEN) {
            if (v != null && v.getVisibility() == View.VISIBLE) {
                v.setVisibility(View.INVISIBLE);
            }
        }
    }

    private static boolean isLockIconView(View v, String entry) {
        if ("vivo_password_unlock_icon_container".equals(entry)
                || "vivo_password_unlock_icon".equals(entry)
                || "vivo_smart_unlock_container".equals(entry)
                || "vivo_smart_unlock_icon".equals(entry)
                || "vivo_face_unlock_container".equals(entry)
                || "vivo_face_unlock_icon".equals(entry)
                || "lock_icon_view".equals(entry)
                || "device_entry_icon_view".equals(entry)) {
            return true;
        }
        String simple = v.getClass().getSimpleName();
        return "PasswordUnlockView".equals(simple)
                || "VivoSmartUnlockView".equals(simple)
                || "VivoFaceUnlockView".equals(simple)
                || "VivoFaceUnlockImageButton".equals(simple)
                || "UnlockIconBaseView".equals(simple)
                || "LockIconView".equals(simple)
                || "DeviceEntryIconView".equals(simple);
    }

    private static void hideLockIcons(View v, int depth) {
        if (v == null || depth > 24 || isNotificationSubtree(v)) return;
        String entry = entryName(v);
        if (isLockIconView(v, entry)) {
            LOCK_ICON_VIEWS.add(v);
            if (v.getVisibility() == View.VISIBLE) {
                LOCK_ICON_HIDDEN.add(v);
                v.setVisibility(View.INVISIBLE);
            }
            return;
        }
        if (v.getVisibility() == View.GONE) return;
        if ("tools_view".equals(entry) || "quick_tools_view".equals(entry)) return;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                hideLockIcons(g.getChildAt(i), depth + 1);
            }
        }
    }

    /** O(1) check on already-discovered lock icon views so they never flash during 120Hz AOD/wake animations. */
    static void enforceLockIconsHidden() {
        if (!lockIconHidden || LOCK_ICON_VIEWS.isEmpty()) return;
        for (View v : LOCK_ICON_VIEWS) {
            if (v != null && v.getVisibility() == View.VISIBLE) {
                LOCK_ICON_HIDDEN.add(v);
                v.setVisibility(View.INVISIBLE);
            }
        }
    }

    private static void releaseLockIconHidden() {
        LOCK_ICON_VIEWS.clear();
        if (LOCK_ICON_HIDDEN.isEmpty()) return;
        for (View v : new ArrayList<>(LOCK_ICON_HIDDEN)) {
            try {
                if (v != null && v.getVisibility() == View.INVISIBLE) v.setVisibility(View.VISIBLE);
            } catch (Throwable t) { HookEntry.log("restore lock icon", t); }
        }
        LOCK_ICON_HIDDEN.clear();
    }

    private static String entryName(View v) {
        int id = v.getId();
        if (id == View.NO_ID || (id >>> 24) == 0) return null;
        Resources res = v.getResources();
        Map<Integer, String> cache = ENTRY_NAMES.get(res);
        if (cache == null) {
            cache = new HashMap<>();
            ENTRY_NAMES.put(res, cache);
        }
        if (cache.containsKey(id)) return cache.get(id);
        String name = null;
        try {
            name = res.getResourceEntryName(id);
        } catch (Resources.NotFoundException ignored) { }
        cache.put(id, name);
        return name;
    }

    private static void releaseBigClock() {
        releaseFullscreenWidgets();
        releaseBigClockFraming();
    }

    private static void releaseBigClockFraming() {
        if (!BIG_CLOCK_SHIFT.isEmpty()) {
            for (Map.Entry<TextView, float[]> e : new ArrayList<>(BIG_CLOCK_SHIFT.entrySet())) {
                TextView c = e.getKey();
                float[] s = e.getValue();
                if (c != null && s != null) {
                    try {
                        c.setTranslationX(s[0]);
                        c.setTranslationY(s[1]);
                        c.setScaleX(s[2]);
                        c.setScaleY(s[3]);
                    } catch (Throwable t) { HookEntry.log("restore big clock pos", t); }
                }
            }
            BIG_CLOCK_SHIFT.clear();
        }
        if (!BIG_CLOCK_TIMEVIEW_TRANSFORM.isEmpty()) {
            for (Map.Entry<View, float[]> e : new ArrayList<>(BIG_CLOCK_TIMEVIEW_TRANSFORM.entrySet())) {
                View v = e.getKey();
                float[] s = e.getValue();
                if (v != null && s != null && s.length >= 4) {
                    try {
                        v.setTranslationX(s[0]);
                        v.setTranslationY(s[1]);
                        v.setScaleX(s[2]);
                        v.setScaleY(s[3]);
                    } catch (Throwable t) { HookEntry.log("restore big clock timeview transform", t); }
                }
            }
            BIG_CLOCK_TIMEVIEW_TRANSFORM.clear();
        }
        if (!BIG_CLOCK_NON_OVERLAPPING.isEmpty()) {
            for (View v : new ArrayList<>(BIG_CLOCK_NON_OVERLAPPING)) {
                if (v != null) {
                    try { v.forceHasOverlappingRendering(true); } catch (Throwable ignored) { }
                }
            }
            BIG_CLOCK_NON_OVERLAPPING.clear();
        }
        if (!BIG_CLOCK_MARGINS.isEmpty()) {
            for (Map.Entry<View, int[]> e : new ArrayList<>(BIG_CLOCK_MARGINS.entrySet())) {
                View v = e.getKey();
                int[] orig = e.getValue();
                if (v != null && orig != null && orig.length >= 10
                        && v.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                    try {
                        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
                        lp.width = orig[0];
                        lp.height = orig[1];
                        lp.leftMargin = orig[2];
                        lp.topMargin = orig[3];
                        lp.rightMargin = orig[4];
                        lp.bottomMargin = orig[5];
                        v.setLayoutParams(lp);
                        v.setPadding(orig[6], orig[7], orig[8], orig[9]);
                    } catch (Throwable t) { HookEntry.log("restore big clock margins", t); }
                }
            }
            BIG_CLOCK_MARGINS.clear();
        }
        BIG_CLOCK_TIMEVIEW_LP.clear();
        if (!BIG_CLOCK_CONTAINER.isEmpty()) {
            for (Map.Entry<View, int[]> e : new ArrayList<>(BIG_CLOCK_CONTAINER.entrySet())) {
                View v = e.getKey();
                int[] orig = e.getValue();
                if (v != null && orig != null && orig.length >= 4 && v.getLayoutParams() != null) {
                    try {
                        ViewGroup.LayoutParams lp = v.getLayoutParams();
                        lp.width = orig[0];
                        lp.height = orig[1];
                        if (lp instanceof android.widget.RelativeLayout.LayoutParams && orig[2] != 0) {
                            ((android.widget.RelativeLayout.LayoutParams) lp)
                                    .addRule(android.widget.RelativeLayout.ABOVE, orig[2]);
                        }
                        if (lp instanceof ViewGroup.MarginLayoutParams) {
                            ((ViewGroup.MarginLayoutParams) lp).bottomMargin = orig[3];
                        }
                        v.setLayoutParams(lp);
                    } catch (Throwable t) { HookEntry.log("restore big clock container", t); }
                }
            }
            BIG_CLOCK_CONTAINER.clear();
        }
        if (!BIG_CLOCK_CLIP.isEmpty()) {
            for (Map.Entry<ViewGroup, boolean[]> e : new ArrayList<>(BIG_CLOCK_CLIP.entrySet())) {
                ViewGroup g = e.getKey();
                boolean[] orig = e.getValue();
                if (g != null && orig != null) {
                    try {
                        g.setClipChildren(orig[0]);
                        g.setClipToPadding(orig[1]);
                    } catch (Throwable t) { HookEntry.log("restore big clock clip", t); }
                }
            }
            BIG_CLOCK_CLIP.clear();
        }
        if (!BIG_CLOCK_HIDDEN.isEmpty()) {
            for (View v : new ArrayList<>(BIG_CLOCK_HIDDEN)) {
                try {
                    if (v != null && v.getVisibility() == View.INVISIBLE) v.setVisibility(View.VISIBLE);
                } catch (Throwable t) { HookEntry.log("restore big clock clutter", t); }
            }
            BIG_CLOCK_HIDDEN.clear();
        }
    }

    // ------------------------------------------------------------------ reversible date changes

    private static final class FontState {
        Typeface original, applied, wanted;
        String originalAxes, appliedAxes, wantedAxes;

        FontState(TextView text) {
            original = applied = text.getTypeface();
            originalAxes = appliedAxes = text.getFontVariationSettings();
        }
    }

    private static void font(TextView text, TextView clock, Typeface want, String axes) {
        if (text == clock || want == null) return;
        Typeface current = text.getTypeface();
        String currentAxes = text.getFontVariationSettings();
        FontState state = FONTS.get(text);
        if (state == null) {
            if (current == want && Objects.equals(currentAxes, axes)) return;
            state = new FontState(text);
            FONTS.put(text, state);
        } else if (current != state.applied || !Objects.equals(currentAxes, state.appliedAxes)) {
            // A new plugin style becomes the restoration target; our own previous font never does.
            state.original = current;
            state.originalAxes = currentAxes;
            state.wanted = null;
        }
        if (state.wanted == want && Objects.equals(state.wantedAxes, axes)) return;
        if (current != want) text.setTypeface(want);
        if (!Objects.equals(text.getFontVariationSettings(), axes)) {
            try { text.setFontVariationSettings(axes); } catch (RuntimeException ignored) { }
        }
        // Record the actual result: setting axes can create another Typeface or reject unsupported axes.
        // Retry only when the source or plugin style changes, rather than reparsing a rejected setting every frame.
        state.wanted = want;
        state.wantedAxes = axes;
        state.applied = text.getTypeface();
        state.appliedAxes = text.getFontVariationSettings();
    }

    private static void restoreUnused(Set<View> hidden, Set<TextView> fonts, Set<TextView> scaledClocks) {
        for (View view : new ArrayList<>(HIDDEN)) {
            if (hidden.contains(view)) continue;
            HIDDEN.remove(view);
            try {
                if (view.getVisibility() == View.INVISIBLE) view.setVisibility(View.VISIBLE);
            } catch (Throwable t) { HookEntry.log("restore date", t); }
        }
        for (TextView text : new ArrayList<>(FONTS.keySet())) {
            if (fonts.contains(text)) continue;
            FontState state = FONTS.remove(text);
            if (state == null) continue;
            try {
                if (text.getTypeface() != state.applied
                        || !Objects.equals(text.getFontVariationSettings(), state.appliedAxes)) continue;
                text.setTypeface(state.original);
                if (!Objects.equals(text.getFontVariationSettings(), state.originalAxes)) {
                    try { text.setFontVariationSettings(state.originalAxes); } catch (RuntimeException ignored) { }
                }
            } catch (Throwable t) { HookEntry.log("restore date font", t); }
        }
        for (TextView clock : new ArrayList<>(CLOCK_SIZES.keySet())) {
            if (scaledClocks.contains(clock)) continue;
            try {
                restoreClockSize(clock);
            } catch (Throwable t) { HookEntry.log("restore clock size", t); }
        }
    }

    // ------------------------------------------------------------------ plugin names

    static boolean isWidget(View v) {
        if (v instanceof AppWidgetHostView) return true;
        String id = vivoId(v);
        if (id != null && isWidgetName(words(id))) return true;
        Class<?> c = v.getClass();
        return c.getName().startsWith(VIVO) && isWidgetName(words(c.getSimpleName()));
    }

    static boolean isDate(View v) {
        String id = vivoId(v);
        if (id != null && isDateName(words(id))) return true;
        Class<?> c = v.getClass();
        return c.getName().startsWith(VIVO) && isDateName(words(c.getSimpleName()));
    }

    static boolean isDateName(List<String> w) {
        return !isWidgetName(w) && (w.contains("date") || w.contains("lunar") || w.contains("week") || w.contains("weekday"));
    }

    static boolean isAodView(View v) {
        String className = v.getClass().getName().toLowerCase(Locale.ROOT);
        if (className.contains("aod") || className.contains("nightpearl")) return true;
        String id = vivoId(v);
        if (id != null && words(id).contains("aod")) return true;
        int resId = v.getId();
        if (resId != View.NO_ID && (resId >>> 24) != 0) {
            try {
                Resources res = v.getResources();
                if (res != null) {
                    String pkg = res.getResourcePackageName(resId);
                    if (pkg != null && pkg.toLowerCase(Locale.ROOT).contains("aod")) return true;
                    String entry = res.getResourceEntryName(resId);
                    if (entry != null && words(entry).contains("aod")) return true;
                }
            } catch (Resources.NotFoundException ignored) { }
        }
        return false;
    }

    private static boolean isWidgetName(List<String> w) {
        return w.contains("widget") || w.contains("widgets");
    }

    /**
     * OriginOS 7's Custom/Individuation ("Пользовательский") art clock styles ({@code style_type == 1},
     * {@code S4TimeComponent}..{@code S12TimeComponent}) have native drag-to-resize frames and per-digit
     * variable-height layout. They must never be rescaled by the Classic digital size slider or have their
     * minute row shifted by {@link #updateVerticalClockGap(Frame)}.
     */
    static boolean isNativeResizableComponent(Object component) {
        if (component == null) return false;
        String simple = component.getClass().getSimpleName();
        if (simple.startsWith("S") && simple.endsWith("TimeComponent") && simple.length() > "STimeComponent".length()) {
            String num = simple.substring(1, simple.length() - "TimeComponent".length());
            try {
                if (Integer.parseInt(num) >= 4) return true;
            } catch (NumberFormatException ignored) { }
        }
        for (String fieldName : new String[]{"styleData", "mStyleData", "timeStyleData"}) {
            try {
                Field f = PluginHooks.findField(component.getClass(), fieldName);
                Object data = f != null ? f.get(component) : null;
                if (data != null) {
                    Object type = data.getClass().getMethod("getStyleType").invoke(data);
                    if (type instanceof Integer && (Integer) type == 1) return true;
                }
            } catch (Throwable ignored) { }
        }
        return false;
    }

    private static boolean isClockName(List<String> w) {
        return w.contains("hour") || w.contains("hours") || w.contains("minute") || w.contains("minutes")
                || w.contains("time") || w.contains("colon") || w.contains("ampm");
    }

    private static String vivoId(View v) {
        int id = v.getId();
        if (id == View.NO_ID || (id >>> 24) == 0) return null;
        Resources res = v.getResources();
        Map<Integer, String> names = NAMES.get(res);
        if (names == null) {
            names = new HashMap<>();
            NAMES.put(res, names);
        }
        if (names.containsKey(id)) return names.get(id);
        String name = null;
        try {
            if (res.getResourcePackageName(id).startsWith(VIVO)) name = res.getResourceEntryName(id);
        } catch (Resources.NotFoundException ignored) { }
        names.put(id, name);
        return name;
    }

    /** "mHourViewDof" -> [m, hour, view, dof]; "tv_lunar_date" -> [tv, lunar, date]; "TVDate" -> [tv, date]. */
    static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char ch = s.charAt(i);
            if (!Character.isLetter(ch)) {
                flush(b, out);
                continue;
            }
            if (Character.isUpperCase(ch) && b.length() > 0) {
                boolean lowerNext = i + 1 < n && Character.isLowerCase(s.charAt(i + 1));
                if (!Character.isUpperCase(s.charAt(i - 1)) || lowerNext) flush(b, out);
            }
            b.append(ch);
        }
        flush(b, out);
        return out;
    }

    private static void flush(StringBuilder b, List<String> out) {
        if (b.length() == 0) return;
        out.add(b.toString().toLowerCase(Locale.ROOT));
        b.setLength(0);
    }

    private static final class Fields {
        final List<Field> clocks = new ArrayList<>(), dates = new ArrayList<>();
        final List<Boolean> primary = new ArrayList<>();
    }

    private static Fields fields(Class<?> type) {
        WeakReference<Fields> ref = FIELDS.get(type);
        Fields cached = ref != null ? ref.get() : null;
        if (cached != null) return cached;
        Fields out = new Fields();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !View.class.isAssignableFrom(f.getType())) continue;
                List<String> w = words(f.getName());
                boolean date = isDateName(w), clock = !date && isClockName(w);
                if (!date && !clock) continue;
                try { f.setAccessible(true); } catch (RuntimeException ignored) { continue; }
                if (date) out.dates.add(f);
                else {
                    out.clocks.add(f);
                    out.primary.add(!w.contains("dof"));
                }
            }
        }
        FIELDS.put(type, new WeakReference<>(out));
        return out;
    }

    private static <T> Set<T> weakSet() {
        return Collections.newSetFromMap(new WeakHashMap<>());
    }

    private static <T> Set<T> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static boolean onMain() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private static Handler main() { return Main.HANDLER; }
}
