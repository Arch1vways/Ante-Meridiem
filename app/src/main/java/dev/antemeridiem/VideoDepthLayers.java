package dev.antemeridiem;

import android.view.TextureView;
import android.view.View;
import android.view.ViewTreeObserver;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Keeps the real video foreground between the base clock and the optional front clock. */
final class VideoDepthLayers implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private static final String CONTROLLER = "com.vivo.systemuiplugin.keyguard.wallpaper.video.VideoDOFController";
    private static final Set<TextureView> ACTIVE = Collections.newSetFromMap(new WeakHashMap<>());

    private final TextureView video;
    private final View baseClock;
    private final View frontClock;
    private final View staticCutout;
    private final ViewTreeObserver observer;
    private Float frontAlpha;
    private Float cutoutAlpha;

    private VideoDepthLayers(TextureView video, View baseClock, View frontClock, View staticCutout) {
        this.video = video;
        this.baseClock = baseClock;
        this.frontClock = frontClock;
        this.staticCutout = staticCutout;
        observer = video.getViewTreeObserver();
        observer.addOnPreDrawListener(this);
        video.addOnAttachStateChangeListener(this);
        onPreDraw();
    }

    static void install(ClassLoader loader) {
        try {
            Class<?> type = Class.forName(CONTROLLER, false, loader);
            Field texture = PluginHooks.findField(type, "fgVideoTextureView");
            if (texture == null) return;
            HookEntry.interceptMethods(type, "onFgUpdated", chain -> {
                Object result = chain.proceed();
                try {
                    if (texture.get(chain.getThisObject()) instanceof TextureView video) start(video);
                } catch (RuntimeException | IllegalAccessException e) {
                    HookEntry.log("video foreground", e);
                }
                return result;
            });
        } catch (ClassNotFoundException ignored) {
            // Builds without the native video depth controller still use their static cutout.
        } catch (Throwable t) {
            HookEntry.log("video depth layers", t);
        }
    }

    private static void start(TextureView video) {
        if (ACTIVE.contains(video) || !video.isAttachedToWindow()
                || !(video.getParent() instanceof View foreground)
                || !(foreground.getParent() instanceof View mainContent)
                || !(mainContent.getParent() instanceof View host)) return;
        String plugin = foreground.getResources().getResourcePackageName(foreground.getId());
        View base = find(mainContent, plugin, "time_container");
        View front = find(mainContent, plugin, "time_container_deep");
        if (base == null || front == null) return;
        View cutout = find(host, plugin, "live_template_wallpaper_deep_of_field_container");
        new VideoDepthLayers(video, base, front, cutout);
        ACTIVE.add(video);
    }

    private static View find(View root, String pkg, String name) {
        int id = root.getResources().getIdentifier(name, "id", pkg);
        return id != 0 ? root.findViewById(id) : null;
    }

    @Override public boolean onPreDraw() {
        boolean playing = video.isAvailable() && video.isShown() && video.getAlpha() > 0f;
        boolean frontRequested = !AnalogClock.analog && !CompactClock.enabled
                && (HyperBigClock.frontHour || HyperBigClock.frontMinute);
        boolean keyguard = !AdaptiveClock.isInAodMode(video.getRootView());
        frontAlpha = suppress(frontClock, frontAlpha, playing && keyguard && !frontRequested
                && baseClock.isShown() && baseClock.getAlpha() > 0f);
        cutoutAlpha = suppress(staticCutout, cutoutAlpha, playing && keyguard);
        return true;
    }

    private static Float suppress(View view, Float original, boolean hide) {
        if (view == null) return null;
        float current = view.getTransitionAlpha();
        if (!hide) {
            if (original != null && current == 0f) view.setTransitionAlpha(original);
            return null;
        }
        if (current != 0f) {
            view.setTransitionAlpha(0f);
            return current;
        }
        return original;
    }

    @Override public void onViewAttachedToWindow(View view) { }

    @Override public void onViewDetachedFromWindow(View view) {
        ACTIVE.remove(video);
        video.removeOnAttachStateChangeListener(this);
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        frontAlpha = suppress(frontClock, frontAlpha, false);
        cutoutAlpha = suppress(staticCutout, cutoutAlpha, false);
    }
}
