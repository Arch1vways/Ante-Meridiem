package dev.antemeridiem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import java.util.Calendar;
import java.util.Locale;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35)
public final class CompactClockTest {
    @After public void tearDown() {
        CompactClockHook.update(false, CompactClock.DEFAULT_SCALE);
        HyperBigClockHook.update(false, HyperBigClock.DEFAULT_STYLE, HyperBigClock.DEFAULT_SCALE);
        AnalogClock.update(false, true, AnalogClock.DEFAULT_SCALE);
    }

    @Test public void formatsTimeAndDateLikeReference() {
        assertEquals("9:41", CompactClock.formatTime(9, 41));
        assertEquals("21:05", CompactClock.formatTime(21, 5));
        Calendar cal = Calendar.getInstance(Locale.ENGLISH);
        cal.set(2024, Calendar.JANUARY, 9, 9, 41, 0);
        assertEquals("Tue 9 Jan", CompactClock.formatDate(cal, Locale.ENGLISH));
    }

    @Test public void rendersCleanlyAcrossScalesWithoutEdgeClipping() {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        for (int scale : new int[]{50, 100, 150}) {
            CompactClock.Metrics m = CompactClock.measure(720, scale, true, "Tue 9 Jan");
            assertTrue(m.width > 0 && m.height > 0);
            Bitmap bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888);
            CompactClock.draw(new Canvas(bmp), p, m, 0f, 0f, 9, 41, true, "Tue 9 Jan");
            int ink = 0;
            for (int y = 0; y < m.height; y++) {
                for (int x = 0; x < m.width; x++) {
                    if (Color.alpha(bmp.getPixel(x, y)) > 30) ink++;
                }
            }
            assertTrue("scale=" + scale + " drew visible pixels: " + ink, ink > 100);
        }
    }

    @Test public void compactLayoutIsMutuallyExclusiveInFontStore() {
        Context ctx = RuntimeEnvironment.getApplication();
        FontStore store = new FontStore(ctx);
        store.setCompactClockLayout(true);
        assertTrue(store.compactClockLayout());
        assertFalse(store.analogLayout());
        assertFalse(store.bigClockLayout());

        store.setCompactClockScale(120);
        assertEquals(120, store.compactClockScale());

        store.setBigClockLayout(true);
        assertTrue(store.bigClockLayout());
        assertFalse(store.compactClockLayout());

        store.setCompactClockLayout(true);
        assertTrue(store.compactClockLayout());
        store.setAnalogLayout(true);
        assertTrue(store.analogLayout());
        assertFalse(store.compactClockLayout());
    }
}
