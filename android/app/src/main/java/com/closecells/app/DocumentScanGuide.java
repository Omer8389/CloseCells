package com.closecells.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.SurfaceView;
import android.view.View;

final class DocumentScanGuide extends View {
    private final SurfaceView preview;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outline = new Path();
    private DocumentCorners.Quad corners;
    private int rotation;
    private boolean steady;

    DocumentScanGuide(Context context, SurfaceView preview) {
        super(context);
        this.preview = preview;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void show(DocumentCorners.Quad corners, int rotation, boolean steady) {
        this.corners = corners;
        this.rotation = rotation;
        this.steady = steady;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (corners == null) return;
        outline.rewind();
        for (int i = 0; i < 4; i++) {
            float x = preview.getLeft() + corners.x(i, rotation) * preview.getWidth();
            float y = preview.getTop() + corners.y(i, rotation) * preview.getHeight();
            if (i == 0) outline.moveTo(x, y);
            else outline.lineTo(x, y);
        }
        outline.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x1464E8D1);
        canvas.drawPath(outline, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(2.5f * getResources().getDisplayMetrics().density);
        paint.setColor(steady ? 0xFF61EDAC : 0xFF79DDFC);
        canvas.drawPath(outline, paint);
    }
}
