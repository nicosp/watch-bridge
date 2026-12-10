package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

/**
 * The waveform on ECG paper: 25 mm/s, 10 mm/mV, small squares 1 mm, large 5 mm; one row per
 * SECONDS_PER_ROW seconds. The same drawing goes into the PDF (draw()).
 */
final class EcgWaveView extends View {
    static final int SECONDS_PER_ROW = 5;
    static final float ROW_MM = 30;                                       // +-1.5 mV around the row's baseline
    private Recording rec;

    EcgWaveView(Context c) { super(c); setContentDescription(c.getString(R.string.ecg_wave_description)); }
    void show(Recording r) { rec = r; requestLayout(); invalidate(); }

    static int rows(Recording r, int secondsPerRow) {
        double s = r == null || r.sampleRate <= 0 ? 0 : r.samples.length / r.sampleRate;
        return Math.max(1, (int) Math.ceil(s / secondsPerRow));
    }
    @Override protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        float mm = width / (SECONDS_PER_ROW * 25f);
        setMeasuredDimension(width, (int) Math.ceil(rows(rec, SECONDS_PER_ROW) * ROW_MM * mm) + 1);
    }
    @Override protected void onDraw(Canvas c) {
        if (rec == null) return;
        draw(c, rec, 0, 0, getWidth() / (SECONDS_PER_ROW * 25f), SECONDS_PER_ROW, getResources().getDisplayMetrics().density);
    }

    /** Draw at (x, y) with mm pixels per millimetre; line widths scale with 'stroke' (density, or 1 for PDF points). */
    static void draw(Canvas c, Recording r, float x, float y, float mm, int secondsPerRow, float stroke) {
        int rows = rows(r, secondsPerRow);
        float w = secondsPerRow * 25 * mm, rowH = ROW_MM * mm;
        Paint bg = new Paint(); bg.setColor(Color.rgb(255, 247, 245));
        c.drawRect(x, y, x + w, y + rows * rowH, bg);
        Paint minor = new Paint(); minor.setColor(Color.rgb(250, 205, 200)); minor.setStrokeWidth(0.5f * stroke * 0.6f);
        Paint major = new Paint(); major.setColor(Color.rgb(235, 140, 130)); major.setStrokeWidth(0.9f * stroke);
        float h = rows * rowH;
        for (int i = 0; i <= secondsPerRow * 25; i++) c.drawLine(x + i * mm, y, x + i * mm, y + h, i % 5 == 0 ? major : minor);
        for (int i = 0; i <= rows * ROW_MM; i++) c.drawLine(x, y + i * mm, x + w, y + i * mm, i % 5 == 0 ? major : minor);
        if (r.sampleRate <= 0 || r.samples.length == 0) return;
        Paint trace = new Paint(Paint.ANTI_ALIAS_FLAG); trace.setColor(Color.rgb(20, 20, 20)); trace.setStyle(Paint.Style.STROKE);
        trace.setStrokeWidth(1.1f * stroke); trace.setStrokeJoin(Paint.Join.ROUND);
        int perRow = (int) Math.round(secondsPerRow * r.sampleRate);
        float dx = (float) (25 * mm / r.sampleRate), mv = 10 * mm;
        for (int row = 0; row < rows; row++) {
            float base = y + row * rowH + rowH / 2;
            Path p = new Path();
            int from = row * perRow, to = Math.min(r.samples.length, from + perRow);
            for (int i = from; i < to; i++) {
                float px = x + (i - from) * dx;
                float py = base - (float) r.samples[i] * mv;
                py = Math.max(y + row * rowH, Math.min(y + (row + 1) * rowH, py));   // keep inside its row
                if (i == from) p.moveTo(px, py); else p.lineTo(px, py);
            }
            c.drawPath(p, trace);
        }
    }
}
