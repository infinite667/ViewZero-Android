package io.github.infinite667.viewzero;

import android.graphics.*;
import android.view.View;

/** A small picture of a tab, as it looked last. It fills the width and starts at the top. */
final class Peek extends View {
    /** The height of a picture for each part of its width. */
    static final float TALL = 1.2f;
    private final Bitmap shot;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF at = new RectF();
    Peek(Main m, Bitmap shot) {
        super(m);
        this.shot = shot;
        setBackgroundColor(Ui.BG);
    }
    @Override protected void onMeasure(int w, int h) {
        int wide = MeasureSpec.getSize(w);
        setMeasuredDimension(wide, Math.round(wide * TALL));
    }
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (shot == null) return;
        at.set(0, 0, getWidth(), getWidth() * (float) shot.getHeight() / shot.getWidth());
        c.drawBitmap(shot, null, at, paint);
    }
}
