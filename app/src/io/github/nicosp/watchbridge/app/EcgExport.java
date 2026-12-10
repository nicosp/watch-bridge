package io.github.nicosp.watchbridge.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.EcgProtocol;
import io.github.nicosp.watchbridge.services.EcgProtocol.Recording;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** A recording as CSV (EcgProtocol.csv) or as a PDF on ECG paper (A4 landscape, 25 mm/s, 10 mm/mV). */
final class EcgExport {
    private EcgExport() {}
    private static final float MM = 72f / 25.4f;                       // PDF points per millimetre
    private static final int PAGE_W = 842, PAGE_H = 595, SECONDS_PER_ROW = 10;

    static String fileName(Recording r, String ext) {
        return "ecg-" + EcgProtocol.isoTime(r.startTime, r.timeOffset).substring(0, 19).replace(':', '-') + "." + ext;
    }

    static void csv(Recording r, OutputStream o) throws Exception { o.write(EcgProtocol.csv(r).getBytes(StandardCharsets.UTF_8)); }

    static void pdf(Context c, Recording r, OutputStream o) throws Exception {
        PdfDocument doc = new PdfDocument();
        try {
            float stripW = SECONDS_PER_ROW * 25 * MM, left = (PAGE_W - stripW) / 2, top = 112;
            int rowsPerPage = (int) ((PAGE_H - top - 40) / (EcgWaveView.ROW_MM * MM));
            int perRow = (int) Math.round(SECONDS_PER_ROW * r.sampleRate);
            int total = EcgWaveView.rows(r, SECONDS_PER_ROW), pages = Math.max(1, (total + rowsPerPage - 1) / rowsPerPage);
            for (int pg = 0; pg < pages; pg++) {
                PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pg + 1).create());
                Canvas cv = page.getCanvas();
                header(c, cv, r, left, pg + 1, pages);
                Recording part = slice(r, pg * rowsPerPage * perRow, (pg + 1) * rowsPerPage * perRow);
                EcgWaveView.draw(cv, part, left, top, MM, SECONDS_PER_ROW, 0.6f);
                Paint small = new Paint(Paint.ANTI_ALIAS_FLAG); small.setTextSize(8); small.setColor(Color.DKGRAY);
                cv.drawText(c.getString(R.string.ecg_pdf_scale), left, PAGE_H - 24, small);
                cv.drawText(c.getString(R.string.ecg_disclaimer_short), left, PAGE_H - 12, small);
                doc.finishPage(page);
            }
            doc.writeTo(o);
        } finally { doc.close(); }
    }

    private static void header(Context c, Canvas cv, Recording r, float left, int page, int pages) {
        Paint title = new Paint(Paint.ANTI_ALIAS_FLAG); title.setTextSize(16); title.setTypeface(Typeface.DEFAULT_BOLD); title.setColor(Color.BLACK);
        Paint t = new Paint(Paint.ANTI_ALIAS_FLAG); t.setTextSize(10); t.setColor(Color.BLACK);
        cv.drawText(c.getString(R.string.ecg_pdf_title), left, 40, title);
        cv.drawText(c.getString(R.string.ecg_pdf_recorded, EcgProtocol.isoTime(r.startTime, r.timeOffset).replace('T', ' ')), left, 60, t);
        cv.drawText(c.getString(R.string.ecg_pdf_result, EcgProtocol.classificationName(r.classification)), left, 74, t);
        cv.drawText(c.getString(R.string.ecg_pdf_details, r.avgHeartRate, EcgProtocol.fmt(r.sampleRate), EcgProtocol.fmt(Math.round(EcgProtocol.durationSeconds(r) * 10) / 10.0)), left, 88, t);
        if (!r.symptoms.isEmpty()) cv.drawText(c.getString(R.string.ecg_pdf_symptoms, r.symptoms), left, 102, t);
        if (pages > 1) cv.drawText(page + " / " + pages, PAGE_W - left - 30, 40, t);
    }

    private static Recording slice(Recording r, int from, int to) {
        Recording s = new Recording();
        s.sampleRate = r.sampleRate;
        from = Math.min(from, r.samples.length); to = Math.min(to, r.samples.length);
        s.samples = Arrays.copyOfRange(r.samples, from, to);
        return s;
    }
}
