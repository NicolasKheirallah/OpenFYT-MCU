package org.openfyt.companion;

import static org.openfyt.companion.M3Tokens.*;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.TypedValue;
import android.view.View;

/** Activity session only. A discontinuity ends a segment even inside a single pixel. */
final class PowerChart extends View {
    private static final int N = 7200;
    private final long[] time = new long[N];
    private final int[] mv = new int[N], flags = new int[N];
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path marker = new Path();
    private int head, size, epoch = -1;
    long window = 300000;
    PowerChart(Context ctx) {
        super(ctx);
        setContentDescription("Measured supply in volts. Red triangle low supply, blue square crank, "
                              + "amber diamond ignition change. Gaps indicate missing samples.");
    }
    void gap() {
        epoch = -1;
    }
    void record(Power.Live l, long now, int generation) {
        int prev = (head + N - 1) % N;
        time[head] = now;
        mv[head] = l.cal && (l.flags & 16) == 0 ? l.mv : -1;
        boolean gap = epoch != generation || now - time[prev] > 3500;
        flags[head] = (gap ? 8 : 0) | (l.acc ? 4 : 0) | (l.flags & 3) | ((l.flags & 8) != 0 ? 1 : 0);
        epoch = generation;
        head = (head + 1) % N;
        size = Math.min(N, size + 1);
        invalidate();
    }
    private static String windowLabel(long w) {
        if (w <= 0) return "Session";
        long minutes = Math.max(1, w / 60000);
        return minutes >= 60 ? (minutes / 60) + " h" : minutes + " min";
    }
    private void updateDescription(int min, int max, boolean hasSamples,
                                   int low, int crank, int ignition) {
        StringBuilder d = new StringBuilder("Measured supply chart, ")
                .append(windowLabel(window)).append(" window. ");
        if (hasSamples) d.append("Min ").append(min).append(" mV, max ").append(max).append(" mV. ");
        else d.append("No calibrated samples in this window. ");
        d.append("Events: ").append(low).append(" low supply, ").append(crank).append(" crank, ")
                .append(ignition).append(" ignition changes. ")
                .append("Red triangle low supply, blue square crank, amber diamond ignition change. ")
                .append("Gaps indicate missing samples.");
        String text = d.toString();
        CharSequence old = getContentDescription();
        if (old == null || !text.contentEquals(old)) setContentDescription(text);
    }
    private void drawMarker(Canvas c, int bit, float x, float y, float r) {
        marker.reset();
        if (bit == 1) {
            pen.setColor(ERROR);
            marker.moveTo(x, y - r);
            marker.lineTo(x - r, y + r);
            marker.lineTo(x + r, y + r);
            marker.close();
            c.drawPath(marker, pen);
        } else if (bit == 2) {
            pen.setColor(PRIMARY_CONTAINER);
            c.drawRect(x - r, y - r, x + r, y + r, pen);
        } else {
            pen.setColor(WARNING);
            marker.moveTo(x, y - r);
            marker.lineTo(x + r, y);
            marker.lineTo(x, y + r);
            marker.lineTo(x - r, y);
            marker.close();
            c.drawPath(marker, pen);
        }
    }
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        float textPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f,
                getResources().getDisplayMetrics());
        int pad = (int) Math.max(dp(getContext(), 24), Math.ceil(textPx * 1.8f));
        pen.setStyle(Paint.Style.FILL);
        pen.setTextSize(textPx);
        pen.setStrokeWidth(dp(getContext(), 2));
        pen.setColor(ON_SURFACE_VARIANT);
        long end = android.os.SystemClock.elapsedRealtime(),
             start = window == 0 ? time[(head + N - size) % N] : end - window;
        int lo = 30001, hi = -1;
        int lowEvents = 0, crankEvents = 0, ignitionEvents = 0, prevValid = -1;
        for (int k = 0; k < size; k++) {
            int i = (head + N - size + k) % N;
            if (time[i] >= start && mv[i] >= 0) {
                lo = Math.min(lo, mv[i]);
                hi = Math.max(hi, mv[i]);
                if ((flags[i] & 1) != 0) lowEvents++;
                if ((flags[i] & 2) != 0) crankEvents++;
                if (prevValid >= 0 && (flags[i] & 8) == 0 && (flags[prevValid] & 8) == 0
                        && ((flags[i] ^ flags[prevValid]) & 4) != 0) ignitionEvents++;
                prevValid = i;
            } else {
                prevValid = -1;
            }
        }
        if (hi < 0) {
            updateDescription(0, 0, false, 0, 0, 0);
            c.drawText("No calibrated samples in this window", 4, pad, pen);
            return;
        }
        updateDescription(lo, hi, true, lowEvents, crankEvents, ignitionEvents);
        c.drawText("Min " + lo + " mV     Max " + hi + " mV", 4, pad - 4, pen);
        c.drawText((end - start) / 1000 + " s ago", 4, h - 4, pen);
        c.drawText("Now", w - 2 * pad, h - 4, pen);
        // Collapse samples into one min/max stroke per pixel. Never combine across a gap.
        int last = -1, previous = 0, events = 0;
        float y0 = 0, top = 0, bottom = 0;
        for (int k = 0; k <= size; k++) {
            int i = (head + N - size + k) % N;
            boolean valid = k < size && time[i] >= start && mv[i] >= 0;
            boolean gap = !valid || (flags[i] & 8) != 0;
            int x = valid ? (int) ((time[i] - start) * (w - 2) / Math.max(1, end - start)) : -1;
            float y = pad + (h - 2 * pad) * (hi - mv[i] + 50f) / (hi - lo + 100);
            if (last >= 0 && (gap || x != last)) {
                pen.setColor(PRIMARY);
                c.drawLine(last, top, last, bottom + 1, pen);
                if (!gap)
                    c.drawLine(last, y0, x, y, pen);
                if (events != 0) {
                    int count = Integer.bitCount(events & 7);
                    float r = dp(getContext(), 4);
                    float mx = last;
                    if (count > 1) mx -= r * 1.4f * (count - 1);
                    for (int bit : new int[]{1, 2, 4}) {
                        if ((events & bit) == 0) continue;
                        drawMarker(c, bit, mx, y0, r);
                        if (count > 1) mx += r * 2.8f;
                    }
                }
                events = 0;
            }
            if (!valid) {
                last = -1;
                continue;
            }
            if (gap || last != x)
                top = bottom = y;
            else {
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
            }
            if (!gap && last >= 0)
                events |= (flags[i] ^ previous) & 4;
            events |= flags[i] & 3;
            previous = flags[i];
            last = x;
            y0 = y;
        }
    }
}
