package dev.antemeridiem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Spanned;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "ru-w360dp-h800dp-notnight-mdpi")
public class HyperBigClockTest {
    @After public void tearDown() {
        HyperBigClockHook.updateFrontLayers(false, false);
        AdaptiveClock.inAod = false;
        HyperBigClock.setAodImmediate(false);
        HyperBigClockHook.update(false, HyperBigClock.DEFAULT_STYLE, HyperBigClock.DEFAULT_SCALE);
        AnalogClock.update(false, true, AnalogClock.DEFAULT_SCALE);
        ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE, false);
        ClockLayout.applyNow();
    }

    @Test public void bundledHyperOsFontsLoadAndMatchStockMetrics() throws Exception {
        for (String id : new String[]{HyperBigClock.FONT_NEUMATIC_ID, HyperBigClock.FONT_HEADING_ID}) {
            FontSpec spec = BuiltinFonts.byId(id);
            assertNotNull("missing spec " + id, spec);
            assertEquals(BuiltinFonts.XIAOMI, spec.category);
            File f = BuiltinFontsTest.asset(spec);
            assertTrue("missing asset " + spec.asset, f.isFile());
            FontInfo info = FontInfo.read(f);
            assertNotNull(id, info.family);
            FontStore.checkRenders(f);
            FontNormalizer.Digits d = FontNormalizer.measure(f);
            float h = FontNormalizer.height(d.top, d.bottom);
            assertEquals(id + " digit height", FontNormalizer.TARGET_DIGIT_HEIGHT, h, 0.03f);
        }
    }

    @Test public void currentDateAlwaysUsesEnglishLabels() {
        HyperBigClock.DateParts d = HyperBigClock.currentDate();
        assertTrue(d.weekdayFull, d.weekdayFull.matches("[A-Z][a-z]+day"));
        assertTrue(d.weekdayUpper, d.weekdayUpper.matches("[A-Z]+DAY"));
        assertTrue(d.weekdayShort, d.weekdayShort.matches("[A-Z]{3}"));
        assertTrue(d.slashDate, d.slashDate.matches("\\d{1,2}/\\d{1,2}"));
    }

    @Test public void allFourStylesRenderAndStripCleanly() {
        HyperBigClock.enabled = true;
        AnalogClock.analog = false;

        for (int style = 0; style < HyperBigClock.STYLE_COUNT; style++) {
            HyperBigClock.style = style;
            TextView hour = clockView("05");
            TextView minute = clockView("36");

            AnalogClock.apply(hour, new AnalogClock.Role(true, false, minute, null), true);
            AnalogClock.apply(minute, new AnalogClock.Role(false, false, hour, null), true);

            assertTrue("style " + style, AnalogClock.hasOwn(hour.getText()));
            HyperBigClockHook.BigClockSpan[] spans = ((Spanned) hour.getText())
                    .getSpans(0, hour.getText().length(), HyperBigClockHook.BigClockSpan.class);
            assertEquals("style " + style, 1, spans.length);
            assertEquals(5, spans[0].hour);
            assertEquals(36, spans[0].minute);
            assertTrue("width > 0", spans[0].width > 100);
            assertTrue("height > 0", spans[0].height > 80);

            int any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            minute.measure(any, any);
            assertEquals(0, minute.getMeasuredWidth());

            Bitmap bmp = draw(hour, spans[0].width, spans[0].height);
            int totalInk = countInk(bmp, 0f, 0f, 1f, 1f, 30);
            assertTrue("style " + style + " drew too little ink: " + totalInk, totalInk > 500);

            if (style == HyperBigClock.STYLE_TALL) {
                // Left half ("05") is full solid white; right half ("36") is semi-transparent gray (~48% alpha)
                float leftAlpha = meanAlpha(bmp, 0f, 0f, 0.48f, 0.85f);
                float rightAlpha = meanAlpha(bmp, 0.52f, 0f, 1f, 0.85f);
                assertTrue("tall left solid > right dimmed: " + leftAlpha + " vs " + rightAlpha,
                        leftAlpha > 200f && rightAlpha > 70f && rightAlpha < leftAlpha * 0.72f);
                // Bottom date left edge must sit flush with first digit's left edge (never stick out left of '0')
                int digitLeftX = firstInkX(bmp, 0.2f, 0.7f);
                int dateLeftX = firstInkX(bmp, 0.90f, 1.0f);
                assertTrue("date left x=" + dateLeftX + " flush with digit left x=" + digitLeftX,
                        dateLeftX >= digitLeftX - 2 && dateLeftX <= digitLeftX + 3);
            } else if (style == HyperBigClock.STYLE_OUTLINE) {
                // Verify swapping outline between hours and minutes works independently
                HyperBigClock.outlineHour = false;
                HyperBigClock.outlineMinute = true;
                AnalogClock.apply(hour, new AnalogClock.Role(true, false, minute, null), true);
                HyperBigClockHook.BigClockSpan s1 = ((Spanned) hour.getText())
                        .getSpans(0, hour.getText().length(), HyperBigClockHook.BigClockSpan.class)[0];
                Bitmap b1 = draw(hour, s1.width, s1.height);
                int leftFilled = countInk(b1, 0f, 0f, 0.48f, 0.80f, 120);
                int rightOutline = countInk(b1, 0.52f, 0f, 1f, 0.80f, 120);
                assertTrue("minutes outline has stroke ink: " + rightOutline, rightOutline > 100);
                assertTrue("hours filled > minutes outline: " + leftFilled + " vs " + rightOutline,
                        leftFilled > rightOutline * 1.4);

                HyperBigClock.outlineHour = true;
                HyperBigClock.outlineMinute = false;
                AnalogClock.apply(hour, new AnalogClock.Role(true, false, minute, null), true);
                HyperBigClockHook.BigClockSpan s2 = ((Spanned) hour.getText())
                        .getSpans(0, hour.getText().length(), HyperBigClockHook.BigClockSpan.class)[0];
                Bitmap b2 = draw(hour, s2.width, s2.height);
                int leftOutline = countInk(b2, 0f, 0f, 0.48f, 0.80f, 120);
                int rightFilled = countInk(b2, 0.52f, 0f, 1f, 0.80f, 120);
                assertTrue("hours outline has stroke ink: " + leftOutline, leftOutline > 100);
                assertTrue("minutes filled > hours outline: " + rightFilled + " vs " + leftOutline,
                        rightFilled > leftOutline * 1.4);
                HyperBigClock.outlineHour = false;
                HyperBigClock.outlineMinute = false;
            }

            AnalogClock.strip(hour);
            AnalogClock.strip(minute);
            assertEquals("05", hour.getText().toString());
            assertEquals("36", minute.getText().toString());
            assertFalse(AnalogClock.hasOwn(hour.getText()));
        }
    }

    @Test public void tallOutlineDigitOneHasNoInternalSeamAtBase() {
        ClockLayout.update(true, false);
        HyperBigClock.enabled = true;
        AnalogClock.analog = false;
        HyperBigClock.style = HyperBigClock.STYLE_TALL;
        HyperBigClock.scale = 100;
        HyperBigClock.outlineHour = true;
        HyperBigClock.outlineMinute = true;
        TextView hour = clockView("11");
        TextView minute = clockView("11");
        AnalogClock.apply(hour, new AnalogClock.Role(true, false, minute, null), true);
        HyperBigClockHook.BigClockSpan span = ((Spanned) hour.getText())
                .getSpans(0, hour.getText().length(), HyperBigClockHook.BigClockSpan.class)[0];
        Bitmap bmp = draw(hour, span.width, span.height);
        // Locate exact horizontal center of the first '1' vertical stem at mid-height
        int midY = bmp.getHeight() / 2;
        int stemLeft = -1, stemRight = -1;
        for (int x = 0; x < bmp.getWidth() / 4; x++) {
            if (Color.alpha(bmp.getPixel(x, midY)) > 150) {
                if (stemLeft < 0) stemLeft = x;
                stemRight = x;
            }
        }
        assertTrue("found stem of '1'", stemLeft >= 0 && stemRight > stemLeft + 6);
        int stemCenterX = (stemLeft + stemRight) / 2;
        int bottomY = -1;
        for (int y = midY; y < bmp.getHeight(); y++) {
            if (Color.alpha(bmp.getPixel(stemCenterX, y)) > 150) {
                bottomY = y;
            }
        }
        assertTrue("found bottom of '1'", bottomY > midY);
        // Every pixel along the vertical centerline from just above the bottom stroke up to mid-height
        // must be completely hollow (no horizontal crossing line at y=51/744 where the base bar meets the stem).
        int crossingPixels = 0;
        for (int y = bottomY - 10; y > midY; y--) {
            if (Color.alpha(bmp.getPixel(stemCenterX, y)) > 40) crossingPixels++;
        }
        assertEquals("outlined '1' must have no internal crossing seam at base", 0, crossingPixels);
    }

    @Test public void noEdgeClippingAcrossAllStylesAndSizes() {
        HyperBigClock.enabled = true;
        AnalogClock.analog = false;
        HyperBigClock.outlineHour = true;
        HyperBigClock.outlineMinute = true;
        for (int scale : new int[]{50, 100, 150}) {
            HyperBigClock.scale = scale;
            for (int style = 0; style < HyperBigClock.STYLE_COUNT; style++) {
                HyperBigClock.style = style;
                TextView hour = clockView("23");
                TextView minute = clockView("59");
                AnalogClock.apply(hour, new AnalogClock.Role(true, false, minute, null), true);
                HyperBigClockHook.BigClockSpan span = ((Spanned) hour.getText())
                        .getSpans(0, hour.getText().length(), HyperBigClockHook.BigClockSpan.class)[0];
                Bitmap bmp = draw(hour, span.width, span.height);
                int w = bmp.getWidth(), h = bmp.getHeight();
                // Verify 1px outer frame has zero clipped opaque pixels on top, bottom, left, and right
                int topEdge = 0, bottomEdge = 0, leftEdge = 0, rightEdge = 0;
                for (int x = 0; x < w; x++) {
                    if (Color.alpha(bmp.getPixel(x, 0)) > 20) topEdge++;
                    if (Color.alpha(bmp.getPixel(x, h - 1)) > 20) bottomEdge++;
                }
                for (int y = 0; y < h; y++) {
                    if (Color.alpha(bmp.getPixel(0, y)) > 20) leftEdge++;
                    if (Color.alpha(bmp.getPixel(w - 1, y)) > 20) rightEdge++;
                }
                String tag = "style=" + style + " scale=" + scale + " (" + w + "x" + h + ")";
                assertEquals(tag + " top clipped", 0, topEdge);
                assertEquals(tag + " bottom clipped", 0, bottomEdge);
                assertEquals(tag + " left clipped", 0, leftEdge);
                assertEquals(tag + " right clipped", 0, rightEdge);
                RectF ink = new RectF();
                assertTrue(ClockLayout.fullscreenWidgetInkBox(hour, ink));
                assertEquals(tag + " reported bottom follows rendered glyphs", renderedInkBottom(bmp), ink.bottom, 2f);
            }
        }
    }

    @Test public void bigClockHidesAndRestoresStockDate() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        try {
            LinearLayout root = new LinearLayout(activity);
            root.setOrientation(LinearLayout.VERTICAL);
            activity.setContentView(root);

            FakeComponent c = new FakeComponent();
            c.hourView = clockView("05");
            c.dateView = new TextView(activity);
            c.dateView.setText("Sunday, Apr 6");
            c.dateView.setTypeface(Typeface.SANS_SERIF);
            root.addView(c.hourView);
            root.addView(c.dateView);
            ClockLayout.component(c);

            assertEquals(View.VISIBLE, c.dateView.getVisibility());
            HyperBigClockHook.update(true, HyperBigClock.STYLE_TALL, 100);
            ClockLayout.applyNow();
            assertEquals(View.INVISIBLE, c.dateView.getVisibility());

            HyperBigClockHook.update(false, HyperBigClock.STYLE_TALL, 100);
            ClockLayout.applyNow();
            assertEquals(View.VISIBLE, c.dateView.getVisibility());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void bigClockCentersFullScreenInKeyguardHostAndRestores() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        try {
            KeyguardOsView host = new KeyguardOsView(activity);
            host.setOrientation(LinearLayout.VERTICAL);
            LinearLayout timeWrap = new LinearLayout(activity);
            timeWrap.setOrientation(LinearLayout.VERTICAL);
            timeWrap.setPadding(60, 220, 10, 0); // intentionally asymmetric & low like OriginOS
            FakeComponent c = new FakeComponent();
            c.hourView = clockView("05");
            c.minuteView = clockView("36");
            c.dateView = new TextView(activity);
            c.dateView.setText("Thursday");
            timeWrap.addView(c.dateView);
            timeWrap.addView(c.hourView);
            timeWrap.addView(c.minuteView);
            host.addView(timeWrap);
            activity.setContentView(host);

            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);

            HyperBigClockHook.update(true, HyperBigClock.STYLE_TALL, 100);
            AnalogClock.apply(c.hourView, new AnalogClock.Role(true, false, c.minuteView, c), true);
            AnalogClock.apply(c.minuteView, new AnalogClock.Role(false, false, c.hourView, c), true);
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);

            ClockLayout.component(c);
            ClockLayout.applyNow();

            // Must have shifted horizontally & vertically to center inside 360x800 host
            assertTrue("centered horizontally", Math.abs(c.hourView.getTranslationX()) > 1f);
            assertTrue("moved up near top", c.hourView.getTranslationY() < -20f);
            assertFalse("ancestors unclipped", timeWrap.getClipChildren());

            // Simulate AOD shifting & shrinking the parent container: Big Clock must cancel both so
            // total visual scale stays 1.0 and screen Y stays locked in place!
            float lockTy = c.hourView.getTranslationY();
            timeWrap.setTranslationY(90f);
            timeWrap.setScaleX(0.90f);
            timeWrap.setScaleY(0.90f);
            host.getViewTreeObserver().dispatchOnPreDraw();
            assertEquals("visual scale locked at 1.0 in AOD", 1f, timeWrap.getScaleX() * c.hourView.getScaleX(), 0.01f);
            assertEquals("visual scaleY locked at 1.0 in AOD", 1f, timeWrap.getScaleY() * c.hourView.getScaleY(), 0.01f);
            assertTrue("compensated downward AOD shift", c.hourView.getTranslationY() < lockTy - 50f);

            // Switching back to Digital restores translations, scale, and clipping
            timeWrap.setTranslationY(0f);
            timeWrap.setScaleX(1f);
            timeWrap.setScaleY(1f);
            HyperBigClockHook.update(false, HyperBigClock.STYLE_TALL, 100);
            ClockLayout.applyNow();
            assertEquals(0f, c.hourView.getTranslationX(), 0.01f);
            assertEquals(0f, c.hourView.getTranslationY(), 0.01f);
            assertEquals(1f, c.hourView.getScaleX(), 0.01f);
            assertEquals(1f, c.hourView.getScaleY(), 0.01f);
            assertTrue("clipChildren restored", timeWrap.getClipChildren());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void fullscreenClocksAlignWidgetsToGlyphsAndKeepOffsetDuringScreenOff() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        try {
            WidgetHostFixture fixture = new WidgetHostFixture(activity);
            for (boolean compact : new boolean[]{false, true}) {
                if (compact) CompactClockHook.update(true, 100);
                else HyperBigClockHook.update(true, HyperBigClock.STYLE_STACKED, 65);
                AnalogClock.apply(fixture.component.hourView,
                        new AnalogClock.Role(true, false, null, fixture.component), true);
                fixture.layout();
                ClockLayout.component(fixture.component);
                ClockLayout.applyNow();
                fixture.layout();

                RectF ink = new RectF();
                TextView clock = fixture.component.hourView;
                assertTrue(ClockLayout.fullscreenWidgetInkBox(clock, ink));
                Bitmap bitmap = Bitmap.createBitmap(clock.getWidth(), clock.getHeight(), Bitmap.Config.ARGB_8888);
                clock.draw(new Canvas(bitmap));
                assertEquals(renderedInkBottom(bitmap), ink.bottom, 2f);
                float clockBottom = clock.getY() + ink.bottom * clock.getScaleY();
                assertEquals(View.VISIBLE, fixture.widget.getVisibility());
                assertEquals(1f, clock.getScaleX(), 0.01f);
                assertEquals(1f, clock.getScaleY(), 0.01f);

                fixture.placeWidgets(Math.round(clockBottom + 32f));
                assertEquals("A widget too far below the clock moves up to the normal gap",
                        clockBottom + 8f, fixture.row.getTop() + fixture.widget.getY(), 2f);

                fixture.placeWidgets(Math.round(clockBottom - 12f));
                assertEquals("8dp under the clock, compact=" + compact, clockBottom + 8f,
                        fixture.row.getTop() + fixture.widget.getY(), 2f);
                assertEquals("The charging label below the widget retains its stock layout",
                        fixture.widget.getBottom(), fixture.charging.getY(), 0.01f);
                assertEquals("The clock remains at its selected size during overlap", 1f, clock.getScaleY(), 0.01f);

                float offset = fixture.widget.getTranslationY();
                AdaptiveClock.inAod = true;
                fixture.layout();
                assertEquals("Visible during AOD entry with the same offset", offset,
                        fixture.widget.getTranslationY(), 0.01f);
                fixture.widget.setVisibility(View.INVISIBLE);
                fixture.layout();
                AdaptiveClock.inAod = false;
                fixture.widget.setVisibility(View.VISIBLE);
                fixture.layout();
                assertEquals("Same offset when the widgets reappear", offset,
                        fixture.widget.getTranslationY(), 0.01f);

                if (compact) CompactClockHook.update(false, 100);
                else HyperBigClockHook.update(false, HyperBigClock.STYLE_STACKED, 65);
                fixture.layout();
                assertEquals("Stock widget position restored", 0f, fixture.widget.getTranslationY(), 0.01f);
            }
        } finally {
            AdaptiveClock.inAod = false;
            CompactClockHook.update(false, CompactClock.DEFAULT_SCALE);
            controller.pause().stop().destroy();
        }
    }

    private static int renderedInkBottom(Bitmap bitmap) {
        for (int y = bitmap.getHeight() - 1; y >= 0; y--) {
            for (int x = 0; x < bitmap.getWidth(); x++) {
                if (Color.alpha(bitmap.getPixel(x, y)) > 20) return y + 1;
            }
        }
        return 0;
    }

    @Test public void originOsWidgetWrapperAlignsItsTranslatedCellsInsteadOfItsOwnBounds() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        try {
            WidgetHostFixture fixture = new WidgetHostFixture(activity);
            fixture.host.removeView(fixture.row);
            WidgetContainer wrapper = new WidgetContainer(activity);
            wrapper.setClipChildren(false);
            FrameLayout blurLayer = new FrameLayout(activity);
            AppWidgetHostView left = new AppWidgetHostView(activity);
            left.setPadding(4, 6, 4, 6);
            AppWidgetHostView right = new AppWidgetHostView(activity);
            FrameLayout.LayoutParams rightParams = new FrameLayout.LayoutParams(48, 48);
            rightParams.leftMargin = 65;
            rightParams.topMargin = 18;
            blurLayer.addView(left, new FrameLayout.LayoutParams(48, 48));
            blurLayer.addView(right, rightParams);
            FrameLayout.LayoutParams layerParams = new FrameLayout.LayoutParams(114, 66);
            layerParams.leftMargin = 120;
            wrapper.addView(blurLayer, layerParams);
            fixture.host.addView(wrapper, new FrameLayout.LayoutParams(360, 70));

            CompactClockHook.update(true, 100);
            TextView clock = fixture.component.hourView;
            AnalogClock.apply(clock, new AnalogClock.Role(true, false, null, fixture.component), true);
            fixture.layout();
            ClockLayout.component(fixture.component);
            ClockLayout.applyNow();
            fixture.layout();

            RectF ink = new RectF();
            assertTrue(ClockLayout.fullscreenWidgetInkBox(clock, ink));
            float clockBottom = clock.getY() + ink.bottom * clock.getScaleY();
            float nativeOffset = clockBottom + 100f;
            blurLayer.setTranslationY(nativeOffset);
            fixture.layout();
            float firstContentTop = wrapper.getY() + blurLayer.getY() + left.getY() + left.getPaddingTop();
            assertEquals(clockBottom + 8f, firstContentTop, 2f);
            assertEquals("OriginOS retains control of its inner animation", nativeOffset, blurLayer.getTranslationY(), 0.01f);
            assertEquals(18f, right.getY() - left.getY(), 0.01f);

            AdaptiveClock.inAod = true;
            wrapper.setTranslationY(0f);
            blurLayer.setTranslationY(nativeOffset - 100f);
            fixture.layout();
            assertEquals("Cells stay put while OriginOS resets both translations on screen-off",
                    firstContentTop, wrapper.getY() + blurLayer.getY() + left.getY() + left.getPaddingTop(), 2f);
        } finally {
            AdaptiveClock.inAod = false;
            CompactClockHook.update(false, CompactClock.DEFAULT_SCALE);
            controller.pause().stop().destroy();
        }
    }

    private static final class WidgetContainer extends FrameLayout {
        WidgetContainer(Context context) { super(context); }
    }

    @Test public void mainActivityBigClockSelectionPersistsAndIsMutuallyExclusive() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup().visible();
        MainActivity activity = controller.get();
        try {
            View screen = activity.getWindow().getDecorView();
            screen.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            screen.layout(0, 0, 360, 800);

            assertEquals("HyperOS", activity.getString(R.string.layout_big_clock));
            View bigTab = findText(screen, activity.getString(R.string.layout_big_clock));
            assertNotNull(bigTab);
            bigTab.performClick();

            FontStore store = new FontStore(activity);
            assertTrue(store.bigClockLayout());
            assertFalse(store.analogLayout());

            View size = findContentDesc(screen, activity.getString(R.string.analog_size), true);
            assertNotNull(size);
            View stackedStyle = findContentDesc(screen, activity.getString(R.string.big_clock_style_stacked), true);
            View posterStyle = findContentDesc(screen, activity.getString(R.string.big_clock_style_poster), true);
            assertNotNull("visual style tile must be present in HyperOS options", stackedStyle);
            assertNotNull("poster visual style tile must be present in HyperOS options", posterStyle);
            assertFalse("style tiles are visual previews without text labels", posterStyle instanceof TextView);
            assertTrue(posterStyle.isShown());
            screen.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            screen.layout(0, 0, 360, 800);
            assertEquals("all HyperOS style tiles share equal width", stackedStyle.getWidth(), posterStyle.getWidth(), 1f);
            assertEquals("all HyperOS style tiles share equal height", stackedStyle.getHeight(), posterStyle.getHeight());
            Bitmap tileBmp = Bitmap.createBitmap(Math.max(1, posterStyle.getWidth()),
                    Math.max(1, posterStyle.getHeight()), Bitmap.Config.ARGB_8888);
            posterStyle.draw(new Canvas(tileBmp));
            assertTrue("style tile draws preview graphics", countInk(tileBmp, 0f, 0f, 1f, 1f, 30) > 200);

            posterStyle.performClick();
            assertEquals(HyperBigClock.STYLE_POSTER, store.bigClockStyle());
            View hourOutline = findText(screen, activity.getString(R.string.big_clock_outline_hour));
            View minuteOutline = findText(screen, activity.getString(R.string.big_clock_outline_minute));
            ((View) hourOutline.getParent()).performClick();
            ((View) minuteOutline.getParent()).performClick();
            ((View) findText(screen, activity.getString(R.string.clock_front_hour)).getParent()).performClick();
            ((View) findText(screen, activity.getString(R.string.clock_front_minute)).getParent()).performClick();
            ((View) findText(screen, activity.getString(R.string.date_hide)).getParent()).performClick();
            ((View) findText(screen, activity.getString(R.string.lock_icon_hide)).getParent()).performClick();

            FontsProvider provider = Robolectric.setupContentProvider(FontsProvider.class, FontsProvider.AUTHORITY);
            Bundle b = provider.call(FontsProvider.METHOD_CLOCK, null, null);
            assertNotNull(b);
            assertTrue(b.getBoolean(HyperBigClock.KEY_ENABLED));
            assertEquals(HyperBigClock.STYLE_POSTER, b.getInt(HyperBigClock.KEY_STYLE));
            assertTrue(b.getBoolean(HyperBigClock.KEY_OUTLINE_HOUR));
            assertTrue(b.getBoolean(HyperBigClock.KEY_OUTLINE_MINUTE));
            assertTrue(store.clockFrontHour());
            assertTrue(store.clockFrontMinute());
            assertTrue(store.dateHidden());
            assertTrue(store.lockIconHidden());
            assertTrue(b.getBoolean(ClockLayout.KEY_LOCK_ICON_HIDDEN));
            assertFalse(b.getBoolean(AnalogClock.KEY_ANALOG));
            assertEquals(HyperBigClock.DEFAULT_SCALE, b.getInt(HyperBigClock.KEY_SCALE));

            // Switching back to Analog turns off Big Clock
            findText(screen, activity.getString(R.string.layout_analog)).performClick();
            assertTrue(store.analogLayout());
            assertFalse(store.bigClockLayout());
            assertFalse(hourOutline.isShown());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private static TextView clockView(String text) {
        Context ctx = RuntimeEnvironment.getApplication();
        TextView v = new TextView(ctx);
        v.setTextSize(80);
        v.setTextColor(Color.WHITE);
        v.setIncludeFontPadding(false);
        v.setPadding(0, 0, 0, 0);
        v.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        v.setText(text);
        return v;
    }

    private static Bitmap draw(TextView v, int w, int h) {
        int any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        v.measure(any, any);
        int mw = Math.max(w, v.getMeasuredWidth());
        int mh = Math.max(h, v.getMeasuredHeight());
        v.layout(0, 0, mw, mh);
        Bitmap full = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888);
        v.draw(new Canvas(full));
        return full;
    }

    private static int countInk(Bitmap b, float l, float t, float r, float bottom, int minAlpha) {
        int n = 0;
        int w = b.getWidth(), h = b.getHeight();
        for (int y = (int) (t * h); y < Math.min(h, (int) (bottom * h)); y++) {
            for (int x = (int) (l * w); x < Math.min(w, (int) (r * w)); x++) {
                if (Color.alpha(b.getPixel(x, y)) >= minAlpha) n++;
            }
        }
        return n;
    }

    private static int firstInkX(Bitmap b, float topFrac, float bottomFrac) {
        int w = b.getWidth(), h = b.getHeight();
        int minX = w;
        for (int y = (int) (topFrac * h); y < Math.min(h, (int) (bottomFrac * h)); y++) {
            for (int x = 0; x < minX; x++) {
                if (Color.alpha(b.getPixel(x, y)) >= 120) {
                    minX = x;
                    break;
                }
            }
        }
        return minX;
    }

    private static float meanAlpha(Bitmap b, float l, float t, float r, float bottom) {
        long sum = 0;
        int n = 0;
        int w = b.getWidth(), h = b.getHeight();
        for (int y = (int) (t * h); y < Math.min(h, (int) (bottom * h)); y++) {
            for (int x = (int) (l * w); x < Math.min(w, (int) (r * w)); x++) {
                int a = Color.alpha(b.getPixel(x, y));
                if (a >= 30) {
                    sum += a;
                    n++;
                }
            }
        }
        return n == 0 ? 0f : (float) sum / n;
    }

    private static View findText(View view, String text) {
        if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findText(g.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View findContentDesc(View view, String desc, boolean shown) {
        if (shown && !view.isShown()) return null;
        if (desc.contentEquals(view.getContentDescription() != null ? view.getContentDescription() : "")) return view;
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findContentDesc(g.getChildAt(i), desc, shown);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void cutoutFrontLayerSplitsHoursAndMinutesCleanly() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        try {
            KeyguardOsView host = new KeyguardOsView(activity);
            host.setOrientation(LinearLayout.VERTICAL);

            LinearLayout timeView = new LinearLayout(activity);
            LinearLayout timeViewDof = new LinearLayout(activity);
            timeViewDof.setAlpha(0f);

            FakeDofComponent c = new FakeDofComponent();
            c.hourView = clockView("17");
            c.minuteView = clockView("33");
            c.hourViewDof = clockView("17");
            c.minuteViewDof = clockView("33");
            c.timeViewDof = timeViewDof;

            timeView.addView(c.hourView);
            timeView.addView(c.minuteView);
            timeViewDof.addView(c.hourViewDof);
            timeViewDof.addView(c.minuteViewDof);
            host.addView(timeView);
            host.addView(timeViewDof);
            activity.setContentView(host);

            HyperBigClockHook.update(true, HyperBigClock.STYLE_STACKED, 100);
            HyperBigClockHook.updateFrontLayers(true, false);
            AnalogClock.attach(c);
            AnalogClock.render(c);

            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
            ClockLayout.applyNow();

            assertTrue("DOF front layer active", ClockLayout.isDofFrontLayerReady(c));
            assertEquals("timeViewDof forced opaque on Lock Screen", 1f, timeViewDof.getAlpha(), 0.01f);

            HyperBigClockHook.BigClockSpan backSpan = ((Spanned) c.hourView.getText())
                    .getSpans(0, c.hourView.getText().length(), HyperBigClockHook.BigClockSpan.class)[0];
            HyperBigClockHook.BigClockSpan frontSpan = ((Spanned) c.hourViewDof.getText())
                    .getSpans(0, c.hourViewDof.getText().length(), HyperBigClockHook.BigClockSpan.class)[0];

            Bitmap backBmp = draw(c.hourView, backSpan.width, backSpan.height);
            Bitmap frontBmp = draw(c.hourViewDof, frontSpan.width, frontSpan.height);

            // Stacked layout: top half = hours ("17"), bottom half = minutes ("33").
            // With frontHour=true, frontMinute=false:
            // - front layer (above cutout) has hours in top half and ZERO ink in bottom half!
            // - back layer (behind cutout) has ZERO hours in centered digit column and minutes in bottom half!
            int frontTop = countInk(frontBmp, 0.15f, 0.0f, 0.85f, 0.48f, 30);
            int frontBottom = countInk(frontBmp, 0.15f, 0.52f, 0.85f, 1.0f, 30);
            int backTopDigits = countInk(backBmp, 0.15f, 0.0f, 0.80f, 0.48f, 30);
            int backBottom = countInk(backBmp, 0.15f, 0.52f, 0.85f, 1.0f, 30);

            assertTrue("front layer draws hours: " + frontTop, frontTop > 300);
            assertEquals("front layer skips minutes", 0, frontBottom);
            assertEquals("back layer skips hours", 0, backTopDigits);
            assertTrue("back layer draws minutes: " + backBottom, backBottom > 300);

            // Entering AOD must immediately draw BOTH hours and minutes on hourViewDof!
            AdaptiveClock.inAod = true;
            Bitmap aodBmp = draw(c.hourViewDof, frontSpan.width, frontSpan.height);
            assertTrue("AOD draws hours", countInk(aodBmp, 0.15f, 0.0f, 0.85f, 0.48f, 30) > 300);
            assertTrue("AOD draws minutes", countInk(aodBmp, 0.15f, 0.52f, 0.85f, 1.0f, 30) > 300);
            AdaptiveClock.inAod = false;

            // Turning both toggles off on Lock Screen restores timeViewDof alpha back to 0f.
            HyperBigClockHook.updateFrontLayers(false, false);
            ClockLayout.applyNow();
            assertFalse("DOF front layer cleared", ClockLayout.isDofFrontLayerReady(c));
            assertEquals("timeViewDof hidden again on Lock Screen", 0f, timeViewDof.getAlpha(), 0.01f);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void digitalPartMaskHidesOnlySelectedHalf() {
        TextView tv = clockView("12:34");
        ClockLayout.applyDigitalPartMask(tv, true, false);
        Spanned sp1 = (Spanned) tv.getText();
        android.text.style.ForegroundColorSpan[] spans1 =
                sp1.getSpans(0, sp1.length(), android.text.style.ForegroundColorSpan.class);
        assertEquals(1, spans1.length);
        assertEquals(2, sp1.getSpanStart(spans1[0]));
        assertEquals(5, sp1.getSpanEnd(spans1[0]));

        ClockLayout.applyDigitalPartMask(tv, false, true);
        Spanned sp2 = (Spanned) tv.getText();
        android.text.style.ForegroundColorSpan[] spans2 =
                sp2.getSpans(0, sp2.length(), android.text.style.ForegroundColorSpan.class);
        assertEquals(1, spans2.length);
        assertEquals(0, sp2.getSpanStart(spans2[0]));
        assertEquals(3, sp2.getSpanEnd(spans2[0]));

        ClockLayout.applyDigitalPartMask(tv, true, true);
        Spanned sp3 = (Spanned) tv.getText();
        assertEquals(0, sp3.getSpans(0, sp3.length(), android.text.style.ForegroundColorSpan.class).length);

        // Wake cross-fade: at excludedAlpha=1f no mask; at 0.5f semi-transparent; at 0f fully transparent.
        tv.setTextColor(Color.WHITE);
        ClockLayout.applyDigitalPartMask(tv, false, true, 1f);
        assertEquals(0, ((Spanned) tv.getText()).getSpans(0, tv.length(), android.text.style.ForegroundColorSpan.class).length);
        ClockLayout.applyDigitalPartMask(tv, false, true, 0.5f);
        android.text.style.ForegroundColorSpan[] mid =
                ((Spanned) tv.getText()).getSpans(0, tv.length(), android.text.style.ForegroundColorSpan.class);
        assertEquals(1, mid.length);
        assertTrue("mid-fade alpha ~128", Math.abs(Color.alpha(mid[0].getForegroundColor()) - 128) <= 2);
        ClockLayout.applyDigitalPartMask(tv, false, true, 0f);
        android.text.style.ForegroundColorSpan[] end =
                ((Spanned) tv.getText()).getSpans(0, tv.length(), android.text.style.ForegroundColorSpan.class);
        assertEquals(1, end.length);
        assertEquals(Color.TRANSPARENT, end[0].getForegroundColor());
    }

    @Test public void dimMinuteToggleControlsMinuteAlphaInTallAndPoster() {
        HyperBigClock.DateParts date = HyperBigClock.previewDate();
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        for (int style : new int[]{HyperBigClock.STYLE_TALL, HyperBigClock.STYLE_POSTER}) {
            HyperBigClock.Metrics m = HyperBigClock.measure(style, 260, 500, false, null, null);
            Bitmap dimmed = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888);
            HyperBigClock.drawStyle(new Canvas(dimmed), p, style, m, 0f, 0f, 12, 34, false, date,
                    null, null, false, false, true, false, true, false);
            Bitmap solid = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888);
            HyperBigClock.drawStyle(new Canvas(solid), p, style, m, 0f, 0f, 12, 34, false, date,
                    null, null, false, false, false, false, true, false);

            int maxDim = maxAlpha(dimmed);
            int maxSolid = maxAlpha(solid);
            assertTrue("style=" + style + " dimmed minute alpha ~122: " + maxDim, maxDim > 80 && maxDim < 160);
            assertTrue("style=" + style + " solid minute alpha ~255: " + maxSolid, maxSolid >= 240);
        }
    }

    private static int maxAlpha(Bitmap b) {
        int max = 0;
        for (int y = 0; y < b.getHeight(); y++) {
            for (int x = 0; x < b.getWidth(); x++) {
                int a = Color.alpha(b.getPixel(x, y));
                if (a > max) max = a;
            }
        }
        return max;
    }

    @Test public void bigClockAttachesAndParsesFourDigitAndModernComponents() {
        HyperBigClockHook.update(true, HyperBigClock.STYLE_STACKED, 100);
        FakeFourDigitComponent s9 = new FakeFourDigitComponent();
        s9.mHourFirstView = clockView("1");
        s9.mHourSecondView = clockView("7");
        s9.mMinuteFirstView = clockView("3");
        s9.mMinuteSecondView = clockView("9");
        s9.colonView = clockView(":");

        AnalogClock.attach(s9);
        AnalogClock.render(s9);

        HyperBigClockHook.BigClockSpan[] spans = ((Spanned) s9.mHourFirstView.getText())
                .getSpans(0, s9.mHourFirstView.getText().length(), HyperBigClockHook.BigClockSpan.class);
        assertEquals("S9/S11 primary digit gets BigClockSpan", 1, spans.length);
        assertEquals(17, spans[0].hour);
        assertEquals(39, spans[0].minute);

        int any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        for (TextView extra : new TextView[]{s9.mHourSecondView, s9.mMinuteFirstView, s9.mMinuteSecondView, s9.colonView}) {
            extra.measure(any, any);
            assertEquals("secondary digit/colon collapsed to 0 width", 0, extra.getMeasuredWidth());
        }

        FakeS7Component s7 = new FakeS7Component();
        s7.hourTextView = clockView("08:42");
        AnalogClock.attach(s7);
        AnalogClock.render(s7);
        HyperBigClockHook.BigClockSpan[] s7Spans = ((Spanned) s7.hourTextView.getText())
                .getSpans(0, s7.hourTextView.getText().length(), HyperBigClockHook.BigClockSpan.class);
        assertEquals("S7/S12 hourTextView gets BigClockSpan", 1, s7Spans.length);
        assertEquals(8, s7Spans[0].hour);
        assertEquals(42, s7Spans[0].minute);
    }

    @Test public void infoWidgetContainerAlignsBelowBigClockWithoutAppWidgetHostView() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        try {
            KeyguardPreviewContainer host = new KeyguardPreviewContainer(activity);
            FakeComponent comp = new FakeComponent();
            comp.hourView = clockView("15:36");
            InfoWidgetContainer info = new InfoWidgetContainer(activity);
            TextView weather = new TextView(activity);
            weather.setText("22° Cloudy");
            info.addView(weather, new FrameLayout.LayoutParams(240, 44));
            host.addView(comp.hourView, new FrameLayout.LayoutParams(360, -2));
            FrameLayout.LayoutParams infoLp = new FrameLayout.LayoutParams(240, 44);
            infoLp.leftMargin = 60;
            infoLp.topMargin = 150;
            host.addView(info, infoLp);
            activity.setContentView(host);

            HyperBigClockHook.update(true, HyperBigClock.STYLE_TALL, 80);
            AnalogClock.apply(comp.hourView, new AnalogClock.Role(true, false, null, comp), true);
            ClockLayout.component(comp);
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
            ClockLayout.applyNow();
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
            host.getViewTreeObserver().dispatchOnPreDraw();

            RectF ink = new RectF();
            assertTrue(ClockLayout.fullscreenWidgetInkBox(comp.hourView, ink));
            float clockBottom = comp.hourView.getY() + ink.bottom * comp.hourView.getScaleY();
            assertEquals("InfoWidgetContainer pushed cleanly below Big Clock", clockBottom + 8f, info.getY(), 2f);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void hyperOsAodMorphsAllFourStylesIntoHollowOledOutlines() {
        Context ctx = RuntimeEnvironment.getApplication();
        Typeface neumatic = HyperBigClock.typefaceFromAssets(ctx, HyperBigClock.FONT_NEUMATIC_ID);
        Typeface heading = HyperBigClock.typefaceFromAssets(ctx, HyperBigClock.FONT_HEADING_ID);
        HyperBigClock.DateParts date = HyperBigClock.previewDate();

        for (int style = 0; style < HyperBigClock.STYLE_COUNT; style++) {
            HyperBigClock.Metrics m = HyperBigClock.measure(style, 340, 680, true, neumatic, heading);
            boolean defOutlineM = style == HyperBigClock.STYLE_OUTLINE;

            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.rgb(255, 40, 40));

            Bitmap lockBmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888);
            HyperBigClock.drawStyle(new Canvas(lockBmp), null, p, style, m, 0f, 0f, 18, 38, true, date,
                    neumatic, heading, false, defOutlineM, true, true, true, true, null, 1f, 0f);

            Bitmap midBmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888);
            HyperBigClock.drawStyle(new Canvas(midBmp), null, p, style, m, 0f, 0f, 18, 38, true, date,
                    neumatic, heading, false, defOutlineM, true, true, true, true, null, 1f, 0.5f);

            Bitmap aodBmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888);
            HyperBigClock.drawStyle(new Canvas(aodBmp), null, p, style, m, 0f, 0f, 18, 38, true, date,
                    neumatic, heading, false, defOutlineM, true, true, true, true, null, 1f, 1f);

            int lockSolid = countInk(lockBmp, 0f, 0f, 1f, 1f, 100);
            int midInk = countInk(midBmp, 0f, 0f, 1f, 1f, 60);
            int aodOutline = countInk(aodBmp, 0f, 0f, 1f, 1f, 60);
            assertTrue("style=" + style + " AOD keeps crisp outline ink: " + aodOutline, aodOutline > 250);
            assertTrue("style=" + style + " AOD hollows out solid mass (" + aodOutline + " < " + lockSolid + ")",
                    aodOutline < lockSolid * 0.72);
            assertTrue("style=" + style + " mid-morph has visible ink: " + midInk, midInk > aodOutline);

            // Verify zero clipping at outer edges during AOD morph
            for (int x = 0; x < m.width; x++) {
                assertTrue("style=" + style + " AOD top clipped", Color.alpha(aodBmp.getPixel(x, 0)) <= 20);
                assertTrue("style=" + style + " AOD bottom clipped", Color.alpha(aodBmp.getPixel(x, m.height - 1)) <= 20);
            }
            for (int y = 0; y < m.height; y++) {
                assertTrue("style=" + style + " AOD left clipped", Color.alpha(aodBmp.getPixel(0, y)) <= 20);
                assertTrue("style=" + style + " AOD right clipped", Color.alpha(aodBmp.getPixel(m.width - 1, y)) <= 20);
            }

            // Bright red tint on lock screen softens toward monochrome white in AOD
            int bestBlue = 0;
            for (int y = 0; y < m.height; y++) {
                for (int x = 0; x < m.width; x++) {
                    int px = aodBmp.getPixel(x, y);
                    if (Color.alpha(px) > 120) bestBlue = Math.max(bestBlue, Color.blue(px));
                }
            }
            assertTrue("style=" + style + " AOD softens bright color toward white (blue=" + bestBlue + ")",
                    bestBlue > 170);
        }

        // Verify Tall dimmed minutes don't double-dim in AOD (target ~48% alpha, ~122/255)
        HyperBigClock.Metrics tallM = HyperBigClock.measure(HyperBigClock.STYLE_TALL, 340, 680, false, neumatic, heading);
        Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
        white.setColor(Color.WHITE);
        Bitmap tallMinAod = Bitmap.createBitmap(tallM.width, tallM.height, Bitmap.Config.ARGB_8888);
        HyperBigClock.drawStyle(new Canvas(tallMinAod), null, white, HyperBigClock.STYLE_TALL, tallM, 0f, 0f,
                18, 38, false, date, neumatic, heading, false, false, true, false, true, false, null, 1f, 1f);
        int minMaxAlpha = maxAlpha(tallMinAod);
        assertTrue("Tall AOD minute outline preserves ~48% alpha without double-dimming: " + minMaxAlpha,
                minMaxAlpha >= 100 && minMaxAlpha <= 145);
    }

    @Test public void aodProgressTransitionEasesSmoothlyAndResolvesOs7LauncherAodStates() {
        HyperBigClock.setAodImmediate(false);
        assertEquals(0f, HyperBigClock.currentAodProgress(false), 0.001f);
        assertEquals(1f, HyperBigClock.currentAodProgress(true), 0.001f);
        assertFalse(HyperBigClock.isAodAnimating());

        HyperBigClock.setAodTarget(true);
        assertTrue("starts animating toward AOD", HyperBigClock.isAodAnimating());
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(160));
        float mid = HyperBigClock.currentAodProgress(false);
        assertTrue("mid-transition eased between 0 and 1: " + mid, mid > 0.35f && mid < 0.95f);

        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(400));
        assertEquals("settled at full AOD", 1f, HyperBigClock.currentAodProgress(false), 0.001f);
        assertFalse("stopped animating once settled", HyperBigClock.isAodAnimating());

        HyperBigClock.setAodTarget(false);
        assertTrue("starts animating back to lock screen", HyperBigClock.isAodAnimating());
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(120));
        float wakeMid = HyperBigClock.currentAodProgress(false);
        assertTrue("wake mid-transition eased between 0 and 1: " + wakeMid, wakeMid > 0.05f && wakeMid < 0.70f);

        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(350));
        assertEquals("settled at lock screen", 0f, HyperBigClock.currentAodProgress(false), 0.001f);
        assertFalse(HyperBigClock.isAodAnimating());

        assertEquals(Boolean.TRUE, AdaptiveClock.resolveOs7AodState(1));
        assertEquals(Boolean.TRUE, AdaptiveClock.resolveOs7AodState(3));
        assertEquals(Boolean.TRUE, AdaptiveClock.resolveOs7AodState(6));
        assertEquals(Boolean.FALSE, AdaptiveClock.resolveOs7AodState(2));
        assertEquals(Boolean.FALSE, AdaptiveClock.resolveOs7AodState(4));
        assertEquals(Boolean.FALSE, AdaptiveClock.resolveOs7AodState(5));
        assertEquals(Boolean.FALSE, AdaptiveClock.resolveOs7AodState(7));
    }

    @Test public void hyperOsClockFollowsLowerVerticalPlacementFromOriginOs() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        try {
            KeyguardOsView host = new KeyguardOsView(activity);
            host.setOrientation(LinearLayout.VERTICAL);

            FakePlacedComponent comp = new FakePlacedComponent();
            comp.hourView = clockView("10:28");
            comp.timeViewMarginTop = 320f;
            host.addView(comp.hourView, new LinearLayout.LayoutParams(360, ViewGroup.LayoutParams.WRAP_CONTENT));
            activity.setContentView(host);

            HyperBigClockHook.update(true, HyperBigClock.STYLE_OUTLINE, 100);
            AnalogClock.apply(comp.hourView, new AnalogClock.Role(true, false, null, comp), true);
            ClockLayout.component(comp);

            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
            ClockLayout.applyNow();
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
            host.getViewTreeObserver().dispatchOnPreDraw();

            RectF ink = new RectF();
            assertTrue(ClockLayout.clockInkBox(comp.hourView, ink));
            assertTrue(ClockLayout.mapToRoot(host, comp.hourView, ink, false));
            assertEquals("HyperOS Outline style follows lowered clock placement", 320f, ink.top, 2f);

            // Moving clock back to top restores default top anchor.
            comp.timeViewMarginTop = 0f;
            host.getViewTreeObserver().dispatchOnPreDraw();
            assertTrue(ClockLayout.clockInkBox(comp.hourView, ink));
            assertTrue(ClockLayout.mapToRoot(host, comp.hourView, ink, false));
            float defaultTop = HyperBigClock.targetTopInHost(HyperBigClock.STYLE_OUTLINE, 800, Math.round(ink.height()));
            assertEquals("HyperOS Outline returns to default top when moved back up", defaultTop, ink.top, 2f);

            // Entering AOD always moves the clock to dead-center of the screen regardless of lock-screen placement.
            for (float marginTop : new float[]{0f, 320f, 520f}) {
                comp.timeViewMarginTop = marginTop;
                HyperBigClock.setAodImmediate(true);
                host.getViewTreeObserver().dispatchOnPreDraw();
                assertTrue(ClockLayout.clockInkBox(comp.hourView, ink));
                assertTrue(ClockLayout.mapToRoot(host, comp.hourView, ink, false));
                assertEquals("AOD X centered for marginTop=" + marginTop, 180f, ink.centerX(), 2f);
                assertEquals("AOD Y centered for marginTop=" + marginTop, 400f, ink.centerY(), 2f);
            }

            // Waking from AOD returns the clock back to its lock-screen position.
            comp.timeViewMarginTop = 320f;
            HyperBigClock.setAodImmediate(false);
            host.getViewTreeObserver().dispatchOnPreDraw();
            assertTrue(ClockLayout.clockInkBox(comp.hourView, ink));
            assertTrue(ClockLayout.mapToRoot(host, comp.hourView, ink, false));
            assertEquals("Lock screen placement restored after wake", 320f, ink.top, 2f);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private static final class FakePlacedComponent {
        TextView hourView;
        float timeViewMarginTop;
    }

    @Test public void hideLockIconToggleHidesAndRestoresPadlockViewsAcrossModes() {
        ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup().visible();
        Activity activity = controller.get();
        try {
            KeyguardOsView host = new KeyguardOsView(activity);
            host.setOrientation(LinearLayout.VERTICAL);

            FakeComponent comp = new FakeComponent();
            comp.hourView = clockView("10:28");
            PasswordUnlockView padlock = new PasswordUnlockView(activity);
            VivoSmartUnlockView smart = new VivoSmartUnlockView(activity);
            host.addView(padlock, new LinearLayout.LayoutParams(100, 100));
            host.addView(smart, new LinearLayout.LayoutParams(100, 100));
            host.addView(comp.hourView, new LinearLayout.LayoutParams(360, ViewGroup.LayoutParams.WRAP_CONTENT));
            activity.setContentView(host);
            ClockLayout.component(comp);

            assertEquals(View.VISIBLE, padlock.getVisibility());
            assertEquals(View.VISIBLE, smart.getVisibility());

            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE, true);
            ClockLayout.applyNow();
            assertEquals(View.INVISIBLE, padlock.getVisibility());
            assertEquals(View.INVISIBLE, smart.getVisibility());

            // Even if OriginOS tries to re-show the padlock before draw, pre-draw keeps it hidden.
            padlock.setVisibility(View.VISIBLE);
            host.getViewTreeObserver().dispatchOnPreDraw();
            assertEquals(View.INVISIBLE, padlock.getVisibility());

            ClockLayout.update(false, false, ClockLayout.DEFAULT_DIGITAL_SCALE, false);
            ClockLayout.applyNow();
            assertEquals(View.VISIBLE, padlock.getVisibility());
            assertEquals(View.VISIBLE, smart.getVisibility());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private static final class PasswordUnlockView extends FrameLayout {
        PasswordUnlockView(Context context) { super(context); }
    }

    private static final class VivoSmartUnlockView extends FrameLayout {
        VivoSmartUnlockView(Context context) { super(context); }
    }

    @Test public void inheritedOriginOsShadowLayerDoesNotBleedIntoHyperOrCompactClocks() {
        Context ctx = RuntimeEnvironment.getApplication();
        Typeface neumatic = HyperBigClock.typefaceFromAssets(ctx, HyperBigClock.FONT_NEUMATIC_ID);
        Typeface heading = HyperBigClock.typefaceFromAssets(ctx, HyperBigClock.FONT_HEADING_ID);
        HyperBigClock.DateParts date = HyperBigClock.previewDate();

        Paint clean = new Paint(Paint.ANTI_ALIAS_FLAG);
        clean.setColor(Color.WHITE);
        Paint shadowed = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadowed.setColor(Color.WHITE);
        shadowed.setShadowLayer(14f, 6f, 6f, Color.BLACK);

        for (int style = 0; style < HyperBigClock.STYLE_COUNT; style++) {
            HyperBigClock.Metrics m = HyperBigClock.measure(style, 300, 560, true, neumatic, heading);
            for (float aod : new float[]{0f, 0.5f, 1f}) {
                Bitmap bClean = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888);
                HyperBigClock.drawStyle(new Canvas(bClean), null, clean, style, m, 0f, 0f, 10, 28, true, date,
                        neumatic, heading, false, style == HyperBigClock.STYLE_OUTLINE, true,
                        true, true, true, null, 1f, aod);

                Bitmap bShadow = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888);
                HyperBigClock.drawStyle(new Canvas(bShadow), null, shadowed, style, m, 0f, 0f, 10, 28, true, date,
                        neumatic, heading, false, style == HyperBigClock.STYLE_OUTLINE, true,
                        true, true, true, null, 1f, aod);

                assertTrue("style=" + style + " aod=" + aod + " ignores inherited TextView shadow layer",
                        bClean.sameAs(bShadow));
            }
        }

        CompactClock.Metrics cm = CompactClock.measure(320, 100, true, CompactClock.previewDateText(), clean);
        Bitmap cClean = Bitmap.createBitmap(cm.width, cm.height, Bitmap.Config.ARGB_8888);
        CompactClock.draw(new Canvas(cClean), clean, cm, 0f, 0f, 10, 28, true, CompactClock.previewDateText());
        Bitmap cShadow = Bitmap.createBitmap(cm.width, cm.height, Bitmap.Config.ARGB_8888);
        CompactClock.draw(new Canvas(cShadow), shadowed, cm, 0f, 0f, 10, 28, true, CompactClock.previewDateText());
        assertTrue("CompactClock ignores inherited TextView shadow layer", cClean.sameAs(cShadow));
    }

    private static final class FakeFourDigitComponent {
        TextView mHourFirstView, mHourSecondView, mMinuteFirstView, mMinuteSecondView, colonView;
    }

    private static final class FakeS7Component {
        TextView hourTextView;
    }

    private static final class InfoWidgetContainer extends FrameLayout {
        InfoWidgetContainer(Context context) { super(context); }
    }

    private static final class FakeComponent {
        TextView hourView, minuteView, dateView;
    }

    private static final class FakeDofComponent {
        TextView hourView, minuteView, hourViewDof, minuteViewDof;
        View timeViewDof;
    }

    private static final class WidgetHostFixture {
        final KeyguardPreviewContainer host;
        final FakeComponent component = new FakeComponent();
        final LinearLayout row;
        final AppWidgetHostView widget;
        final TextView charging;

        WidgetHostFixture(Activity activity) {
            host = new KeyguardPreviewContainer(activity);
            component.hourView = clockView("15:36");
            widget = new AppWidgetHostView(activity);
            row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.VERTICAL);
            charging = new TextView(activity);
            charging.setText("Идет зарядка");
            host.addView(component.hourView, new FrameLayout.LayoutParams(360, -2));
            row.addView(widget, new LinearLayout.LayoutParams(300, 48));
            row.addView(charging, new LinearLayout.LayoutParams(300, 24));
            host.addView(row, new FrameLayout.LayoutParams(300, -2));
            activity.setContentView(host);
            placeWidgets(210);
        }

        void placeWidgets(int top) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) row.getLayoutParams();
            params.topMargin = top;
            row.setLayoutParams(params);
            layout();
        }

        void layout() {
            host.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            host.layout(0, 0, 360, 800);
            host.getViewTreeObserver().dispatchOnPreDraw();
        }
    }

    private static final class KeyguardPreviewContainer extends FrameLayout {
        KeyguardPreviewContainer(Context context) { super(context); }
    }

    private static final class KeyguardOsView extends LinearLayout {
        KeyguardOsView(Context context) { super(context); }
    }
}
