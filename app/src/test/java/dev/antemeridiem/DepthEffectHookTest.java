package dev.antemeridiem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "w405dp-h880dp-notnight-xxhdpi")
public class DepthEffectHookTest {
    private Context context;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        DepthEffectHook.resetForTest();
        HyperBigClockHook.update(false, HyperBigClock.DEFAULT_STYLE, HyperBigClock.DEFAULT_SCALE);
        AnalogClock.update(false, true, AnalogClock.DEFAULT_SCALE);
        ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE);
    }

    @After public void tearDown() {
        DepthEffectHook.resetForTest();
        HyperBigClockHook.update(false, HyperBigClock.DEFAULT_STYLE, HyperBigClock.DEFAULT_SCALE);
        AnalogClock.update(false, true, AnalogClock.DEFAULT_SCALE);
        ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE);
        ClockLayout.applyNow();
    }

    @Test public void bigClockDofRectCoversEntireFontAcrossAllStyles() {
        int w = context.getResources().getDisplayMetrics().widthPixels;
        int h = context.getResources().getDisplayMetrics().heightPixels;
        // OriginOS stock S1_time_proto is a narrow box at the very top (~232dp x 102dp).
        RectF stock = new RectF(w * 0.22f, h * 0.12f, w * 0.78f, h * 0.24f);

        for (int style = 0; style < HyperBigClock.STYLE_COUNT; style++) {
            DepthEffectHook.resetForTest();
            HyperBigClockHook.update(true, style, 100);
            RectF resolved = DepthEffectHook.resolveClockDofRectF(context, stock, false);
            assertNotNull("style " + style, resolved);
            assertTrue("style " + style + " width should cover edge-to-edge digits: " + resolved,
                    resolved.width() > w * 0.88f);
            assertTrue("style " + style + " must stay inside screen: " + resolved,
                    resolved.left >= 0f && resolved.top >= 0f
                            && resolved.right <= w + 0.5f && resolved.bottom <= h + 0.5f);
            if (style == HyperBigClock.STYLE_STACKED) {
                assertTrue("Stacked Big Clock DOF rect must reach lower screen (under fingerprint): " + resolved,
                        resolved.bottom > h * 0.80f);
            } else {
                assertTrue("style " + style + " DOF rect must extend well below stock zone: " + resolved,
                        resolved.bottom > stock.bottom + h * 0.08f);
            }
        }
    }

    @Test public void analogClockDofRectExpandsToFullDialBounds() {
        int w = context.getResources().getDisplayMetrics().widthPixels;
        int h = context.getResources().getDisplayMetrics().heightPixels;
        RectF stock = new RectF(w * 0.22f, h * 0.12f, w * 0.78f, h * 0.24f);

        AnalogClock.update(true, true, 100);
        RectF resolved = DepthEffectHook.resolveClockDofRectF(context, stock, false);
        assertNotNull(resolved);
        float expectedDial = w * AnalogClock.DIAL;
        assertTrue("Analog DOF width should match dial: " + resolved + " vs " + expectedDial,
                resolved.width() >= expectedDial * 0.95f);
        assertTrue("Analog DOF height should match dial: " + resolved + " vs " + expectedDial,
                resolved.height() >= expectedDial * 0.95f);
    }

    @Test public void scaledDigitalClockDofRectExpandsProportionally() {
        int w = context.getResources().getDisplayMetrics().widthPixels;
        int h = context.getResources().getDisplayMetrics().heightPixels;
        RectF stock = new RectF(w * 0.25f, h * 0.12f, w * 0.75f, h * 0.22f);

        ClockLayout.update(false, false, 150);
        RectF resolved = DepthEffectHook.resolveClockDofRectF(context, stock, false);
        assertNotNull(resolved);
        assertTrue("150% digital DOF width should expand: " + resolved + " vs stock " + stock,
                resolved.width() > stock.width() * 1.4f);
        assertTrue("150% digital DOF height should expand: " + resolved + " vs stock " + stock,
                resolved.height() > stock.height() * 1.4f);
    }

    @Test public void liveClockBoundsOverrideStockZoneAndInvalidateOnModeSwitch() {
        int w = context.getResources().getDisplayMetrics().widthPixels;
        int h = context.getResources().getDisplayMetrics().heightPixels;
        RectF stock = new RectF(w * 0.25f, h * 0.12f, w * 0.75f, h * 0.22f);

        // Simulate a custom font rendered lower & wider than stock.
        RectF liveCustom = new RectF(w * 0.10f, h * 0.18f, w * 0.90f, h * 0.45f);
        DepthEffectHook.recordLiveClockBounds(liveCustom);

        RectF resolved = DepthEffectHook.resolveClockDofRectF(context, stock, false);
        assertNotNull(resolved);
        assertTrue("should use live left: " + resolved, resolved.left <= liveCustom.left);
        assertTrue("should use live right: " + resolved, resolved.right >= liveCustom.right);
        assertTrue("should use live bottom: " + resolved, resolved.bottom >= liveCustom.bottom);

        // Switching to Big Clock Stacked must invalidate stale digital live bounds immediately.
        HyperBigClockHook.update(true, HyperBigClock.STYLE_STACKED, 100);
        DepthEffectHook.onClockSettingsChanged();
        RectF stacked = DepthEffectHook.resolveClockDofRectF(context, stock, false);
        assertNotNull(stacked);
        assertTrue("switching to Stacked must use Stacked rect, not stale digital rect: " + stacked,
                stacked.bottom > h * 0.80f);
    }

    @Test public void digitalClockInkBoxTrimsEmptyMatchParentMargins() {
        TextView tv = new TextView(context);
        tv.setText("12:34");
        tv.setTextSize(64f);
        tv.setGravity(Gravity.CENTER);
        tv.measure(
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY));
        tv.layout(0, 0, 1000, 300);

        RectF ink = new RectF();
        assertTrue(ClockLayout.clockInkBox(tv, ink));
        assertTrue("horizontal ink should be narrower than full 1000px view: " + ink,
                ink.left > 100f && ink.right < 900f);
        assertTrue("vertical ink should be tighter than full 300px view: " + ink,
                ink.height() > 20f && ink.height() < 260f);
    }

    @Test public void bigClockFramesInsideEditorPreviewContainerToo() {
        int w = 900, h = 1950;
        KeyguardPreviewContainer preview = new KeyguardPreviewContainer(context);
        FrameLayout timeView = new FrameLayout(context);
        TextView hour = new TextView(context);
        hour.setText("05:36");
        timeView.addView(hour, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        preview.addView(timeView, new FrameLayout.LayoutParams(w, h));
        preview.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        preview.layout(0, 0, w, h);

        int boxW = HyperBigClock.boxWidth(hour, false, HyperBigClock.STYLE_STACKED, 100);
        assertEquals("boxWidth should scale to KeyguardPreviewContainer host width",
                Math.round(w * HyperBigClock.LOCK_WIDTH_SHARE), boxW, 2);

        Rect rect = DepthEffectHook.resolveClockDofRect(context, new Rect(200, 200, 600, 400));
        assertNotNull(rect);
        assertTrue(rect.width() > 0 && rect.height() > 0);
    }

    private static final class KeyguardPreviewContainer extends FrameLayout {
        KeyguardPreviewContainer(Context c) { super(c); }
    }
}
