package dev.antemeridiem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.appwidget.AppWidgetHostView;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Arrays;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "w360dp-h800dp-mdpi")
public class ClockLayoutTest {
    private ActivityController<Activity> controller;
    private Activity activity;
    private LinearLayout root;

    @Before public void setup() {
        controller = Robolectric.buildActivity(Activity.class).setup().visible();
        activity = controller.get();
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        activity.setContentView(root);
    }

    @After public void cleanup() {
        ClockLayout.update(false, false);
        ClockLayout.applyNow();
        AnalogClock.update(false, true, AnalogClock.DEFAULT_SCALE);
        controller.pause().stop().destroy();
    }

    @Test public void splitsNames() {
        assertEquals(Arrays.asList("m", "hour", "view", "dof"), ClockLayout.words("mHourViewDof"));
        assertEquals(Arrays.asList("tv", "lunar", "date"), ClockLayout.words("tv_lunar_date"));
        assertEquals(Arrays.asList("tv", "date"), ClockLayout.words("TVDate"));
        assertTrue(ClockLayout.isDateName(ClockLayout.words("keyguard_date_view")));
        assertTrue(!ClockLayout.isDateName(ClockLayout.words("update_view")));
        assertTrue(!ClockLayout.isDateName(ClockLayout.words("date_widget")));
    }

    @Test public void analogSizeNeverChangesDigitalViewGeometry() {
        Component c = addComponent(Typeface.MONOSPACE);
        c.hourView.setScaleX(0.8f);
        c.hourView.setScaleY(0.9f);
        c.hourView.setTranslationX(12f);
        c.hourView.setTranslationY(24f);
        c.hourView.setPivotX(7f);
        c.hourView.setPivotY(9f);
        float textSize = c.hourView.getTextSize();
        ViewGroup.LayoutParams params = c.hourView.getLayoutParams();
        ClockLayout.update(false, true);
        for (int size : new int[]{50, 100, 150}) {
            AnalogClock.update(false, true, size);
            ClockLayout.applyNow();
            drawFrame();
            assertEquals(0.8f, c.hourView.getScaleX(), 0f);
            assertEquals(0.9f, c.hourView.getScaleY(), 0f);
            assertEquals(12f, c.hourView.getTranslationX(), 0f);
            assertEquals(24f, c.hourView.getTranslationY(), 0f);
            assertEquals(7f, c.hourView.getPivotX(), 0f);
            assertEquals(9f, c.hourView.getPivotY(), 0f);
            assertEquals(textSize, c.hourView.getTextSize(), 0f);
            assertSame(params, c.hourView.getLayoutParams());
        }
    }

    @Test public void changingClockFontDoesNotOverwriteTheOriginalDateFont() {
        Component c = addComponent(Typeface.MONOSPACE);
        Typeface original = c.dateView.getTypeface();
        ClockLayout.update(false, true);
        ClockLayout.applyNow();
        assertSame(c.hourView.getTypeface(), c.dateView.getTypeface());
        c.hourView.setTypeface(Typeface.SERIF);
        drawFrame();
        assertSame(Typeface.SERIF, c.dateView.getTypeface());
        ClockLayout.update(false, false);
        ClockLayout.applyNow();
        assertSame(original, c.dateView.getTypeface());
    }

    @Test public void pluginDateRestylingBecomesTheNewRestorationTarget() {
        Component c = addComponent(Typeface.MONOSPACE);
        ClockLayout.update(false, true);
        ClockLayout.applyNow();
        Typeface newer = Typeface.create(Typeface.SERIF, Typeface.BOLD);
        c.dateView.setTypeface(newer);
        drawFrame();
        assertSame(c.hourView.getTypeface(), c.dateView.getTypeface());
        ClockLayout.update(false, false);
        ClockLayout.applyNow();
        assertSame(newer, c.dateView.getTypeface());
    }

    @Test public void eachComponentInTheSameWindowKeepsItsOwnFontSource() {
        Component lock = addComponent(Typeface.MONOSPACE);
        Component aod = addComponent(Typeface.SERIF);
        ClockLayout.update(false, true);
        ClockLayout.applyNow();
        for (int i = 0; i < 3; i++) {
            drawFrame();
            assertSame(lock.hourView.getTypeface(), lock.dateView.getTypeface());
            assertSame(aod.hourView.getTypeface(), aod.dateView.getTypeface());
        }
    }

    @Test public void removedDatesAreRestoredEvenThoughTheScanCannotFindThem() {
        Component c = addComponent(Typeface.MONOSPACE);
        TextView old = c.dateView;
        Typeface original = old.getTypeface();
        ClockLayout.update(true, true);
        ClockLayout.applyNow();
        assertEquals(View.INVISIBLE, old.getVisibility());
        c.container.removeView(old);
        c.dateView = null;
        ClockLayout.applyNow();
        assertEquals(View.VISIBLE, old.getVisibility());
        assertSame(original, old.getTypeface());
    }

    @Test public void datesCanBeHiddenWithoutAnyClockView() {
        DateOnly c = new DateOnly();
        c.dateView = text("Friday", Typeface.DEFAULT);
        root.addView(c.dateView);
        ClockLayout.component(c);
        ClockLayout.update(true, false);
        ClockLayout.applyNow();
        assertEquals(View.INVISIBLE, c.dateView.getVisibility());
        ClockLayout.update(false, false);
        ClockLayout.applyNow();
        assertEquals(View.VISIBLE, c.dateView.getVisibility());
    }

    @Test public void originallyGoneDatesStayGoneWhenHidingIsDisabled() {
        Component c = addComponent(Typeface.MONOSPACE);
        c.dateView.setVisibility(View.GONE);
        ClockLayout.update(true, false);
        ClockLayout.applyNow();
        ClockLayout.update(false, false);
        ClockLayout.applyNow();
        assertEquals(View.GONE, c.dateView.getVisibility());
    }

    @Test public void firstAttachmentAppliesSettingsWithoutARefreshTimer() {
        Component c = new Component();
        c.hourView = text("10:08", Typeface.MONOSPACE);
        c.dateView = text("Friday", Typeface.DEFAULT);
        ClockLayout.component(c);
        ClockLayout.update(true, true);
        ClockLayout.applyNow();
        root.addView(c.hourView);
        root.addView(c.dateView);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(View.INVISIBLE, c.dateView.getVisibility());
        assertSame(c.hourView.getTypeface(), c.dateView.getTypeface());
    }

    @Test public void layoutRebuildFindsAReplacementDate() {
        Component c = addComponent(Typeface.MONOSPACE);
        ClockLayout.update(true, true);
        ClockLayout.applyNow();
        c.container.removeView(c.dateView);
        c.dateView = text("Saturday", Typeface.DEFAULT);
        c.container.addView(c.dateView);
        root.getViewTreeObserver().dispatchOnGlobalLayout();
        drawFrame();
        assertEquals(View.INVISIBLE, c.dateView.getVisibility());
        assertSame(c.hourView.getTypeface(), c.dateView.getTypeface());
    }

    @Test public void unchangedFramesDoNotResetTheDateTypeface() {
        Component c = addComponent(Typeface.MONOSPACE);
        CountingTextView date = new CountingTextView(activity);
        c.container.removeView(c.dateView);
        c.dateView = date;
        c.container.addView(date);
        ClockLayout.update(false, true);
        ClockLayout.applyNow();
        int writes = date.writes;
        for (int i = 0; i < 100; i++) drawFrame();
        assertEquals(writes, date.writes);
    }

    @Test public void isAodViewDetectsNightPearlAndAodSubtrees() {
        View aodView = new FakeAodKeyguardContainer(activity);
        View normalView = new View(activity);
        assertTrue(ClockLayout.isAodView(aodView));
        assertFalse(ClockLayout.isAodView(normalView));
    }

    @Test public void trimAodTimeRectStripsWidgetsBelowS3Clock() {
        TextView hour = text("10", Typeface.SANS_SERIF);
        hour.layout(0, 100, 300, 320);
        TextView minute = text("08", Typeface.SANS_SERIF);
        minute.layout(0, 320, 300, 540);
        FakeS3Component s3 = new FakeS3Component(hour, minute, 0.97f);

        // S3 reports timeView.height - hour.top = 740px (clock block 440px + 300px widgets) scaled by 0.97.
        android.graphics.Rect reported = new android.graphics.Rect(100, 200, 400, 200 + Math.round(740 * 0.97f));
        android.graphics.Rect trimmed = AdaptiveClock.trimAodTimeRect(reported, s3);
        assertNotNull(trimmed);
        assertEquals(200 + Math.round(440 * 0.97f), trimmed.bottom);
    }

    @Test public void adaptiveDigitalClockPushesOriginOs7WidgetContainerWithTranslatedCells() throws Exception {
        KeyguardOsView host = new KeyguardOsView(activity);
        activity.setContentView(host);
        Typeface adaptiveTf = Typeface.create("sans-serif-condensed", Typeface.BOLD);

        Component c = new Component();
        c.container = new LinearLayout(activity);
        c.container.setOrientation(LinearLayout.VERTICAL);
        c.hourView = text("10:08", adaptiveTf);
        c.hourView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 86f);
        c.dateView = text("Friday", Typeface.SANS_SERIF);
        c.container.addView(c.dateView);
        c.container.addView(c.hourView);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = 40;
        clp.topMargin = 100;
        host.addView(c.container, clp);

        // OriginOS 7 WidgetContainer has height=70 at top=0 with inner blurLayer translated down into the clock's bottom.
        WidgetContainer wrapper = new WidgetContainer(activity);
        wrapper.setClipChildren(false);
        FrameLayout blurLayer = new FrameLayout(activity);
        AppWidgetHostView cell = new AppWidgetHostView(activity);
        blurLayer.addView(cell, new FrameLayout.LayoutParams(160, 80));
        blurLayer.setTranslationY(180f);
        wrapper.addView(blurLayer, new FrameLayout.LayoutParams(160, 80));
        host.addView(wrapper, new FrameLayout.LayoutParams(360, 70));

        host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 360, 800);

        java.lang.reflect.Field activeField = AdaptiveClock.class.getDeclaredField("active");
        activeField.setAccessible(true);
        boolean prevActive = activeField.getBoolean(null);
        try {
            // Activate AdaptiveClock on c.hourView (scaled 1.5x -> large digits reaching past y=180).
            AdaptiveClock.rememberTypeface(adaptiveTf, AdaptiveClock.KEY_HOZT, 400);
            ClockLayout.component(c);
            ClockLayout.applyNow();
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
            host.getViewTreeObserver().dispatchOnPreDraw();

            float widgetVisualTop = wrapper.getY() + blurLayer.getY() + cell.getY();
            assertTrue("OriginOS 7 WidgetContainer must be pushed down via translationY (got "
                    + wrapper.getTranslationY() + ", hourSize=" + c.hourView.getTextSize()
                    + ", hourTop=" + (c.container.getTop() + c.hourView.getTop())
                    + ", hourBottom=" + (c.container.getTop() + c.hourView.getBottom())
                    + ", widgetTop=" + widgetVisualTop + ")",
                    wrapper.getTranslationY() > 0f);
            assertTrue("Widget visual top (" + widgetVisualTop + ") must be pushed cleanly below 180",
                    widgetVisualTop > 200f);

            // Simulate widget placed far below clock: must NOT be pulled upward toward the clock!
            blurLayer.setTranslationY(500f);
            host.getViewTreeObserver().dispatchOnPreDraw();
            assertEquals("Widget far below clock stays at natural position", 0f, wrapper.getTranslationY(), 0.01f);
        } finally {
            activeField.setBoolean(null, prevActive);
            ClockLayout.applyNow();
        }
    }

    @Test public void infoWidgetAboveClockIsNotPushedOrHiddenOnOriginOs7() {
        KeyguardOsView host = new KeyguardOsView(activity);
        activity.setContentView(host);

        OriginOs7Component c = new OriginOs7Component();
        c.timeView = new FrameLayout(activity);
        c.dateGroup = new LinearLayout(activity);
        c.dateGroup.setOrientation(LinearLayout.HORIZONTAL);
        c.dateView = text("Fri, Dec 25", Typeface.SANS_SERIF);
        c.infoView = new InfoWidgetContainer(activity);
        TextView countdown = text("12 days left", Typeface.SANS_SERIF);
        c.infoView.addView(countdown, new FrameLayout.LayoutParams(120, 40));
        c.dateGroup.addView(c.dateView, new LinearLayout.LayoutParams(100, 40));
        c.dateGroup.addView(c.infoView, new LinearLayout.LayoutParams(120, 40));

        // OriginOS 7 dateGroup (top=100..155) overlaps hourView top (148..250) by 7px.
        FrameLayout.LayoutParams dateLp = new FrameLayout.LayoutParams(300, 55);
        dateLp.topMargin = 100;
        c.timeView.addView(c.dateGroup, dateLp);

        c.hourView = text("10:08", Typeface.SANS_SERIF);
        c.hourView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 80f);
        FrameLayout.LayoutParams hourLp = new FrameLayout.LayoutParams(300, 120);
        hourLp.topMargin = 148;
        c.timeView.addView(c.hourView, hourLp);

        host.addView(c.timeView, new FrameLayout.LayoutParams(360, 400));
        host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 360, 800);

        try {
            ClockLayout.component(c);
            ClockLayout.update(true, false, 140);
            ClockLayout.applyNow();
            host.getViewTreeObserver().dispatchOnPreDraw();

            assertEquals("dateGroup container must remain visible so CountDownWidget stays visible",
                    View.VISIBLE, c.dateGroup.getVisibility());
            assertEquals("InfoWidgetContainer (CountDownWidget) must remain visible when hiding date",
                    View.VISIBLE, c.infoView.getVisibility());
            assertEquals("InfoWidgetContainer above clock must NOT be pushed down",
                    0f, c.infoView.getTranslationY(), 0.01f);
            assertEquals("Date TextView inside dateGroup must be hidden",
                    View.INVISIBLE, c.dateView.getVisibility());

            // Switching to HyperOS Big Clock must hide the entire stock header including CountDownWidget.
            HyperBigClock.enabled = true;
            ClockLayout.applyNow();
            host.getViewTreeObserver().dispatchOnPreDraw();
            assertEquals("dateGroup must be hidden when HyperOS Big Clock is active",
                    View.INVISIBLE, c.dateGroup.getVisibility());

            // Turning HyperOS Big Clock back off restores dateGroup + CountDownWidget cleanly.
            HyperBigClock.enabled = false;
            ClockLayout.applyNow();
            host.getViewTreeObserver().dispatchOnPreDraw();
            assertEquals("dateGroup must be restored when leaving HyperOS Big Clock",
                    View.VISIBLE, c.dateGroup.getVisibility());
            assertEquals("InfoWidgetContainer must stay visible after leaving HyperOS Big Clock",
                    View.VISIBLE, c.infoView.getVisibility());
        } finally {
            HyperBigClock.enabled = false;
            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE);
            ClockLayout.applyNow();
        }
    }

    @Test public void goingToSleepFreezesWidgetPositionBeforeAodStateFlips() {
        KeyguardOsView host = new KeyguardOsView(activity);
        activity.setContentView(host);

        Component c = new Component();
        c.container = new LinearLayout(activity);
        c.container.setOrientation(LinearLayout.VERTICAL);
        c.hourView = text("10:08", Typeface.SANS_SERIF);
        c.hourView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 86f);
        c.dateView = text("Friday", Typeface.SANS_SERIF);
        c.container.addView(c.dateView);
        c.container.addView(c.hourView);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = 100;
        host.addView(c.container, clp);

        WidgetContainer wrapper = new WidgetContainer(activity);
        wrapper.setClipChildren(false);
        FrameLayout blurLayer = new FrameLayout(activity);
        AppWidgetHostView cell = new AppWidgetHostView(activity);
        blurLayer.addView(cell, new FrameLayout.LayoutParams(160, 80));
        blurLayer.setTranslationY(210f);
        wrapper.addView(blurLayer, new FrameLayout.LayoutParams(160, 80));
        host.addView(wrapper, new FrameLayout.LayoutParams(360, 70));

        host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 360, 800);

        try {
            ClockLayout.component(c);
            ClockLayout.update(false, false, 145);
            ClockLayout.applyNow();
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
            host.getViewTreeObserver().dispatchOnPreDraw();

            float pushedY = wrapper.getTranslationY();
            float pushedVisualTop = wrapper.getY() + blurLayer.getY() + cell.getY();
            assertTrue("Widget must be pushed below enlarged digital clock (got " + pushedY + ")", pushedY > 0f);

            // Simulate frame 0 of power-button press: goingToSleep fires before inAod flips,
            // while OriginOS begins translating timeView and animating blurLayer upward.
            AdaptiveClock.onGoingToSleep();
            c.container.setTranslationY(-80f);
            blurLayer.setTranslationY(100f);
            host.getViewTreeObserver().dispatchOnPreDraw();

            assertEquals("Widget visual top must stay pinned during sleep",
                    pushedVisualTop, wrapper.getY() + blurLayer.getY() + cell.getY(), 1f);

            // Simulate AOD -> Keyguard wake transition while blurLayer & timeView animate back.
            AdaptiveClock.inAod = false;
            AdaptiveClock.onWakeTransitionStarted();
            c.container.setTranslationY(-30f);
            blurLayer.setTranslationY(160f);
            host.getViewTreeObserver().dispatchOnPreDraw();

            assertEquals("Widget visual top must stay pinned during AOD -> Keyguard wake transition",
                    pushedVisualTop, wrapper.getY() + blurLayer.getY() + cell.getY(), 1f);

            // Wake transition settles at Keyguard: blurLayer & timeView are back at rest.
            AdaptiveClock.inWakeTransition = false;
            c.container.setTranslationY(0f);
            blurLayer.setTranslationY(210f);
            host.getViewTreeObserver().dispatchOnPreDraw();

            assertEquals("Widget visual top must stay pinned once Keyguard settles (zero twitch)",
                    pushedVisualTop, wrapper.getY() + blurLayer.getY() + cell.getY(), 1f);
            assertEquals("WidgetContainer.translationY must return to original pushedY once settled",
                    pushedY, wrapper.getTranslationY(), 1f);
        } finally {
            AdaptiveClock.goingToSleep = false;
            AdaptiveClock.inWakeTransition = false;
            AdaptiveClock.inAod = false;
            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE);
            ClockLayout.applyNow();
        }
    }

    @Test public void adjustAodPositionRectAndToRectFollowDialSpanOnOriginOs7() {
        KeyguardOsView host = new KeyguardOsView(activity);
        activity.setContentView(host);

        FrameLayout timeView = new FrameLayout(activity);
        TextView hour = text("10:08", Typeface.SANS_SERIF);
        hour.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 80f);
        hour.setGravity(android.view.Gravity.CENTER);
        android.text.SpannableString spanned = new android.text.SpannableString("10:08");
        AnalogClock.DialSpan dial = new AnalogClock.DialSpan("10:08", 280, 10, 8, false, null, hour.getPaint(), 100f);
        spanned.setSpan(dial, 0, spanned.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        hour.setText(spanned, TextView.BufferType.SPANNABLE);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(320, 300);
        hlp.topMargin = 50;
        timeView.addView(hour, hlp);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(320, 400);
        tlp.topMargin = 100;
        host.addView(timeView, tlp);

        host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 360, 800);

        FakeOs7Component comp = new FakeOs7Component(hour, timeView, 0.90f);
        android.graphics.Rect stock = new android.graphics.Rect(100, 260, 220, 320);
        android.graphics.Rect adjusted = AdaptiveClock.adjustAodPositionRect(stock, comp);
        assertNotNull("DialSpan must adjust OriginOS 7 getAodPositionRect", adjusted);
        assertEquals("Adjusted rect height must match DialSpan.size", dial.size, adjusted.height(), 2);

        FakeOs7Animator anim = new FakeOs7Animator(comp, 0.90f, 0f, 40f);
        android.graphics.Rect toRect = new android.graphics.Rect(100, 300, 220, 360);
        assertTrue("DialSpan must adjust OriginOS 7 calculateToRect",
                AdaptiveClock.adjustAodToRect(toRect, anim));
        assertEquals("Adjusted toRect height must match scaled DialSpan.size",
                Math.round(dial.size * 0.90f), toRect.height(), 2);
    }

    @Test public void adjustAodPositionRectLeavesStockDigitalClockUntouched() {
        KeyguardOsView host = new KeyguardOsView(activity);
        activity.setContentView(host);
        FrameLayout timeView = new FrameLayout(activity);
        TextView hour = text("10:08", Typeface.SANS_SERIF);
        timeView.addView(hour, new FrameLayout.LayoutParams(300, 120));
        host.addView(timeView, new FrameLayout.LayoutParams(300, 200));
        host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
        host.layout(0, 0, 360, 800);

        FakeOs7Component comp = new FakeOs7Component(hour, timeView, 0.97f);
        android.graphics.Rect stock = new android.graphics.Rect(100, 200, 220, 280);
        assertEquals(null, AdaptiveClock.adjustAodPositionRect(stock, comp));
    }

    @Test public void originOs7NativeBlurContainerUsesTopMarginNotTranslationY() {
        KeyguardOsView host = new KeyguardOsView(activity);
        activity.setContentView(host);

        Component c = new Component();
        c.container = new LinearLayout(activity);
        c.container.setOrientation(LinearLayout.VERTICAL);
        c.hourView = text("10:08", Typeface.SANS_SERIF);
        c.hourView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 140f);
        c.dateView = text("Friday", Typeface.SANS_SERIF);
        c.container.addView(c.hourView, new LinearLayout.LayoutParams(320, 240));
        c.container.addView(c.dateView, new LinearLayout.LayoutParams(200, 40));
        host.addView(c.container, new FrameLayout.LayoutParams(360, 320));

        Os7Holder.WidgetContainer wrapper = new Os7Holder.WidgetContainer(activity);
        WidgetBlurContainer blurContainer = new WidgetBlurContainer(activity);
        FrameLayout.LayoutParams blurLp = new FrameLayout.LayoutParams(320, 120);
        blurLp.topMargin = 200;
        wrapper.blurContainer = blurContainer;
        wrapper.addView(blurContainer, blurLp);

        FrameLayout fbeLayout = new FrameLayout(activity);
        FrameLayout.LayoutParams fbeLp = new FrameLayout.LayoutParams(320, 120);
        fbeLp.topMargin = 200;
        wrapper.fbeLayout = fbeLayout;
        wrapper.addView(fbeLayout, fbeLp);

        android.appwidget.AppWidgetHostView cell = new android.appwidget.AppWidgetHostView(activity);
        blurContainer.addView(cell, new FrameLayout.LayoutParams(280, 100));
        host.addView(wrapper, new FrameLayout.LayoutParams(360, 800));

        Runnable layoutHost = () -> {
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
        };
        layoutHost.run();

        ClockLayout.component(c);
        try {
            ClockLayout.update(false, false, 150);
            ClockLayout.applyNow();
            layoutHost.run();
            host.getViewTreeObserver().dispatchOnPreDraw();
            layoutHost.run();

            int pushedTopMargin = ((FrameLayout.LayoutParams) blurContainer.getLayoutParams()).topMargin;
            assertTrue("OriginOS 7 blurContainer.topMargin must move below scaled clock (was " + pushedTopMargin + ")",
                    pushedTopMargin > 200);
            assertEquals("fbeLayout.topMargin must stay in sync with blurContainer.topMargin",
                    pushedTopMargin, ((FrameLayout.LayoutParams) fbeLayout.getLayoutParams()).topMargin);
            assertEquals("WidgetContainer.translationY must remain 0 on OriginOS 7",
                    0f, wrapper.getTranslationY(), 0.01f);
            assertEquals("blurContainer.translationY must remain untouched at rest",
                    0f, blurContainer.getTranslationY(), 0.01f);

            // Simulate sleep / AOD animation driven by WidgetStateAnimator: must NOT be fought.
            AdaptiveClock.onGoingToSleep();
            blurContainer.setTranslationY(-95f);
            blurContainer.setScaleY(0.86f);
            host.getViewTreeObserver().dispatchOnPreDraw();

            assertEquals("blurContainer.topMargin must stay fixed during sleep",
                    pushedTopMargin, ((FrameLayout.LayoutParams) blurContainer.getLayoutParams()).topMargin);
            assertEquals("WidgetContainer.translationY must stay 0 during sleep",
                    0f, wrapper.getTranslationY(), 0.01f);
            assertEquals("blurContainer.translationY must remain owned by WidgetStateAnimator",
                    -95f, blurContainer.getTranslationY(), 0.01f);
            assertEquals("blurContainer.scaleY must remain owned by WidgetStateAnimator",
                    0.86f, blurContainer.getScaleY(), 0.001f);

            // Simulate wake + notification avoid animation: rest-space clock bounds keep topMargin rock-steady.
            AdaptiveClock.onWakeTransitionStarted();
            c.container.setTranslationY(-140f);
            blurContainer.setTranslationY(-60f);
            blurContainer.setScaleY(0.95f);
            host.getViewTreeObserver().dispatchOnPreDraw();

            assertEquals("blurContainer.topMargin must ignore transient timeView/blurContainer animations",
                    pushedTopMargin, ((FrameLayout.LayoutParams) blurContainer.getLayoutParams()).topMargin);
            assertEquals("WidgetContainer.translationY must stay 0 during wake/avoid",
                    0f, wrapper.getTranslationY(), 0.01f);
            assertEquals("blurContainer.translationY must remain owned by WidgetStateAnimator on wake",
                    -60f, blurContainer.getTranslationY(), 0.01f);

            // Simulate OriginOS calling WidgetContainer.updateUI(...) with a fresh stock topAnchor = 225.
            AdaptiveClock.inWakeTransition = false;
            c.container.setTranslationY(0f);
            blurContainer.setTranslationY(0f);
            blurContainer.setScaleY(1f);
            ((FrameLayout.LayoutParams) blurContainer.getLayoutParams()).topMargin = 225;
            ((FrameLayout.LayoutParams) fbeLayout.getLayoutParams()).topMargin = 225;
            ClockLayout.onNativeWidgetContainerUpdated(wrapper);

            assertEquals("updateUI post-hook must immediately re-apply active topMargin with zero 1-frame flash",
                    pushedTopMargin, ((FrameLayout.LayoutParams) blurContainer.getLayoutParams()).topMargin);
            assertEquals("updateUI post-hook must sync fbeLayout.topMargin",
                    pushedTopMargin, ((FrameLayout.LayoutParams) fbeLayout.getLayoutParams()).topMargin);

            // Turning scaling off must restore blurContainer.topMargin to the fresh stock anchor (225).
            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE);
            ClockLayout.applyNow();
            assertEquals("Disabling scaling must restore fresh stock topMargin",
                    225, ((FrameLayout.LayoutParams) blurContainer.getLayoutParams()).topMargin);
            assertEquals("Disabling scaling must restore fbeLayout topMargin",
                    225, ((FrameLayout.LayoutParams) fbeLayout.getLayoutParams()).topMargin);
        } finally {
            AdaptiveClock.goingToSleep = false;
            AdaptiveClock.inWakeTransition = false;
            AdaptiveClock.inAod = false;
            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE);
            ClockLayout.applyNow();
        }
    }

    @Test public void notificationSubtreeIsPrunedFromTreeWalks() {
        View notifStack = new FakeNotificationStackScrollLayout(activity);
        View shadeWindow = new NotificationShadeWindowView(activity);
        View panelView = new NotificationPanelView(activity);
        assertTrue(ClockLayout.isNotificationSubtree(notifStack));
        assertFalse("NotificationShadeWindowView must NOT be pruned", ClockLayout.isNotificationSubtree(shadeWindow));
        assertFalse("NotificationPanelView must NOT be pruned", ClockLayout.isNotificationSubtree(panelView));
    }

    @Test public void hideLockIconWorksInsideNotificationShadeWindowOnOriginOs7() {
        NotificationShadeWindowView shade = new NotificationShadeWindowView(activity);
        NotificationPanelView panel = new NotificationPanelView(activity);
        KeyguardOsView host = new KeyguardOsView(activity);
        shade.addView(panel);
        panel.addView(host);
        activity.setContentView(shade);

        Component c = new Component();
        c.container = new LinearLayout(activity);
        c.hourView = text("10:08", Typeface.SANS_SERIF);
        c.dateView = text("Monday", Typeface.SANS_SERIF);
        c.container.addView(c.hourView);
        c.container.addView(c.dateView);
        host.addView(c.container);

        PasswordUnlockView pwdLock = new PasswordUnlockView(activity);
        VivoFaceUnlockView faceLock = new VivoFaceUnlockView(activity);
        host.addView(pwdLock);
        host.addView(faceLock);
        ClockLayout.component(c);
        try {
            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE, true);
            ClockLayout.applyNow();
            assertEquals(View.INVISIBLE, pwdLock.getVisibility());
            assertEquals(View.INVISIBLE, faceLock.getVisibility());

            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE, false);
            ClockLayout.applyNow();
            assertEquals(View.VISIBLE, pwdLock.getVisibility());
            assertEquals(View.VISIBLE, faceLock.getVisibility());
        } finally {
            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE, false);
            ClockLayout.applyNow();
        }
    }

    @Test public void bigClockSuppressesNotificationAnimationsOnAwakeKeyguardOnly() {
        FakeNotificationAnimator anim = new FakeNotificationAnimator();
        try {
            HyperBigClock.enabled = false;
            assertFalse(AdaptiveClock.shouldSuppressBigClockNotificationAnim(anim));

            HyperBigClock.enabled = true;
            AdaptiveClock.inAod = false;
            AdaptiveClock.goingToSleep = false;
            AdaptiveClock.inWakeTransition = false;
            anim.transitionState.keyguard = true;
            anim.isMusicExpandOrCloseAnim = false;
            assertTrue("Big Clock on awake Keyguard must suppress notification-avoid animations",
                    AdaptiveClock.shouldSuppressBigClockNotificationAnim(anim));

            anim.transitionState.keyguard = false;
            assertFalse("AOD / transition states must NOT be suppressed",
                    AdaptiveClock.shouldSuppressBigClockNotificationAnim(anim));

            anim.transitionState.keyguard = true;
            anim.isMusicExpandOrCloseAnim = true;
            assertFalse("Music expand animation must NOT be suppressed",
                    AdaptiveClock.shouldSuppressBigClockNotificationAnim(anim));

            anim.isMusicExpandOrCloseAnim = false;
            AdaptiveClock.goingToSleep = true;
            assertFalse("Going to sleep must NOT be suppressed",
                    AdaptiveClock.shouldSuppressBigClockNotificationAnim(anim));
        } finally {
            HyperBigClock.enabled = false;
            AdaptiveClock.inAod = false;
            AdaptiveClock.goingToSleep = false;
            AdaptiveClock.inWakeTransition = false;
        }
    }

    @Test public void originOsIndividuationClocksIgnoreDigitalScaleAndGapPush() {
        S9TimeComponent s9 = new S9TimeComponent();
        FrameLayout box = new FrameLayout(activity);
        s9.mHourFirstView = text("2", Typeface.SERIF);
        s9.mHourSecondView = text("0", Typeface.SERIF);
        s9.mMinuteFirstView = text("5", Typeface.SERIF);
        s9.mMinuteSecondView = text("5", Typeface.SERIF);
        float basePx = 120f;
        for (TextView tv : new TextView[]{s9.mHourFirstView, s9.mHourSecondView, s9.mMinuteFirstView, s9.mMinuteSecondView}) {
            tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, basePx);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(200, 200);
            if (tv == s9.mMinuteFirstView || tv == s9.mMinuteSecondView) lp.topMargin = 140;
            box.addView(tv, lp);
        }
        root.addView(box, new LinearLayout.LayoutParams(600, 600));
        box.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        box.layout(0, 0, 600, 600);
        s9.mHourFirstView.layout(0, 0, 200, 200);
        s9.mHourSecondView.layout(200, 0, 400, 200);
        s9.mMinuteFirstView.layout(0, 140, 200, 340);
        s9.mMinuteSecondView.layout(200, 140, 400, 340);

        assertTrue(ClockLayout.isNativeResizableComponent(s9));
        assertFalse(ClockLayout.isNativeResizableComponent(new Component()));

        ClockLayout.component(s9);
        ClockLayout.update(false, false, 150, false);
        drawFrame();

        assertEquals(basePx, s9.mHourFirstView.getTextSize(), 0.5f);
        assertEquals(basePx, s9.mMinuteFirstView.getTextSize(), 0.5f);
        assertEquals(140, ((ViewGroup.MarginLayoutParams) s9.mMinuteFirstView.getLayoutParams()).topMargin);
        assertEquals(140, ((ViewGroup.MarginLayoutParams) s9.mMinuteSecondView.getLayoutParams()).topMargin);

        android.graphics.Rect stockAod = new android.graphics.Rect(100, 200, 900, 1200);
        org.junit.Assert.assertNull(AdaptiveClock.trimAodTimeRect(new android.graphics.Rect(stockAod), s9));
        org.junit.Assert.assertNull(AdaptiveClock.adjustAodPositionRect(new android.graphics.Rect(stockAod), s9));
        FakeOs7Animator s9Anim = new FakeOs7Animator(s9, 0.9f, 0f, 0f);
        android.graphics.Rect toRect = new android.graphics.Rect(stockAod);
        assertFalse(AdaptiveClock.adjustAodToRect(toRect, s9Anim));
        assertEquals(stockAod, toRect);
    }

    private Component addComponent(Typeface clockFont) {
        Component c = new Component();
        c.container = new LinearLayout(activity);
        c.container.setOrientation(LinearLayout.VERTICAL);
        c.hourView = text("10:08", clockFont);
        c.dateView = text("Friday", Typeface.SANS_SERIF);
        c.container.addView(c.hourView);
        c.container.addView(c.dateView);
        root.addView(c.container);
        ClockLayout.component(c);
        return c;
    }

    private TextView text(String value, Typeface font) {
        TextView text = new TextView(activity);
        text.setText(value);
        text.setTypeface(font);
        return text;
    }

    private void drawFrame() { root.getViewTreeObserver().dispatchOnPreDraw(); }

    private static final class Component {
        LinearLayout container;
        TextView hourView, dateView;
    }

    private static final class DateOnly { TextView dateView; }

    private static final class CountingTextView extends TextView {
        int writes;
        CountingTextView(Activity activity) { super(activity); }
        @Override public void setTypeface(Typeface typeface) {
            writes++;
            super.setTypeface(typeface);
        }
    }

    private static final class FakeAodKeyguardContainer extends View {
        FakeAodKeyguardContainer(Activity activity) { super(activity); }
    }

    private static final class FakeNotificationStackScrollLayout extends FrameLayout {
        FakeNotificationStackScrollLayout(Activity activity) { super(activity); }
    }

    private static final class NotificationShadeWindowView extends FrameLayout {
        NotificationShadeWindowView(Activity activity) { super(activity); }
    }

    private static final class NotificationPanelView extends FrameLayout {
        NotificationPanelView(Activity activity) { super(activity); }
    }

    private static final class PasswordUnlockView extends FrameLayout {
        PasswordUnlockView(Activity activity) { super(activity); }
    }

    private static final class VivoFaceUnlockView extends FrameLayout {
        VivoFaceUnlockView(Activity activity) { super(activity); }
    }

    private static final class KeyguardOsView extends FrameLayout {
        KeyguardOsView(Activity activity) { super(activity); }
    }

    private static final class WidgetContainer extends FrameLayout {
        WidgetContainer(Activity activity) { super(activity); }
    }

    private static final class WidgetBlurContainer extends FrameLayout {
        WidgetBlurContainer(Activity activity) { super(activity); }
    }

    private static final class Os7Holder {
        static final class WidgetContainer extends FrameLayout {
            WidgetBlurContainer blurContainer;
            FrameLayout fbeLayout;
            WidgetContainer(Activity activity) { super(activity); }
        }
    }

    private static final class InfoWidgetContainer extends FrameLayout {
        InfoWidgetContainer(Activity activity) { super(activity); }
    }

    private static final class OriginOs7Component {
        FrameLayout timeView;
        LinearLayout dateGroup;
        TextView dateView;
        InfoWidgetContainer infoView;
        TextView hourView;
    }

    public static final class FakeOs7Component {
        private final TextView hourView;
        private final View timeView;
        private final float scale;

        FakeOs7Component(TextView hourView, View timeView, float scale) {
            this.hourView = hourView;
            this.timeView = timeView;
            this.scale = scale;
        }

        public TextView getHourView() { return hourView; }
        public View getTimeView() { return timeView; }
        public float getAodScaleFactor() { return scale; }
    }

    public static final class FakeOs7TimeConfig {
        public float toScaleX;
        public float toTranslationX;
        public float toTranslationY;

        FakeOs7TimeConfig(float s, float tx, float ty) {
            toScaleX = s;
            toTranslationX = tx;
            toTranslationY = ty;
        }
    }

    public static final class FakeOs7TargetConfig {
        public FakeOs7TimeConfig timeConfig;

        FakeOs7TargetConfig(FakeOs7TimeConfig tc) { timeConfig = tc; }
    }

    public static final class FakeOs7Animator {
        public Object timeComponent;
        public FakeOs7TargetConfig targetConfig;

        FakeOs7Animator(Object comp, float s, float tx, float ty) {
            timeComponent = comp;
            targetConfig = new FakeOs7TargetConfig(new FakeOs7TimeConfig(s, tx, ty));
        }
    }

    public static final class FakeS3Component {
        private final TextView hourView, minuteView;
        private final float scale;

        FakeS3Component(TextView hourView, TextView minuteView, float scale) {
            this.hourView = hourView;
            this.minuteView = minuteView;
            this.scale = scale;
        }

        public TextView getHourView() { return hourView; }
        public TextView getMinuteView() { return minuteView; }
        public float getAodScaleFactor() { return scale; }
    }

    public static final class FakeTransitionState {
        boolean keyguard = true;
        public boolean inKeyguard() { return keyguard; }
    }

    public static final class FakeNotificationAnimator {
        public FakeTransitionState transitionState = new FakeTransitionState();
        public boolean isMusicExpandOrCloseAnim = false;
    }

    private static final class S9TimeComponent {
        TextView mHourFirstView, mHourSecondView, mMinuteFirstView, mMinuteSecondView;
    }
}
