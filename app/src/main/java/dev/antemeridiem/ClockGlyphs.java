package dev.antemeridiem;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

/** Shares text placement between clock drawing and widget alignment. */
final class ClockGlyphs {
    private ClockGlyphs() {}

    static void text(Canvas canvas, RectF ink, String text, float x, float baseline, Paint paint) {
        if (canvas != null) {
            canvas.drawText(text, x, baseline, paint);
            return;
        }
        Rect glyphs = new Rect();
        paint.getTextBounds(text, 0, text.length(), glyphs);
        if (glyphs.isEmpty()) return;
        if (paint.getTextAlign() == Paint.Align.CENTER) x -= paint.measureText(text) / 2f;
        else if (paint.getTextAlign() == Paint.Align.RIGHT) x -= paint.measureText(text);
        ink.union(x + glyphs.left, baseline + glyphs.top, x + glyphs.right, baseline + glyphs.bottom);
    }
}
