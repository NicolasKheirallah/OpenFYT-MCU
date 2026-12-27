package org.openfyt.companion;

import static org.openfyt.companion.M3Tokens.*;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Activity session only. A discontinuity ends a segment even inside a single pixel. */
final class PowerChart extends View {
    private static final int N = 7200;
    private final long[] time = new long[N];
    private final int[] mv = new int[N], flags = new int[N];
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int head, size, epoch = -1;
    long window = 300000;
    PowerChart(Context ctx) {
        super(ctx);
        setContentDescription("Measured supply in volts. Amber ignition changes, blue crank, red low supply. "
                              + "Gaps indicate missing samples.");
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
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight(), pad = dp(getContext(), 24);
        pen.setTextSize(dp(getContext(), 14));
        pen.setStrokeWidth(dp(getContext(), 2));
        pen.setColor(ON_SURFACE_VARIANT);
        long end = android.os.SystemClock.elapsedRealtime(),
             start = window == 0 ? time[(head + N - size) % N] : end - window;
        int lo = 30001, hi = -1;
        for (int k = 0; k < size; k++) {
            int i = (head + N - size + k) % N;
            if (time[i] >= start && mv[i] >= 0) {
                lo = Math.min(lo, mv[i]);
                hi = Math.max(hi, mv[i]);
            }
        }
        if (hi < 0) {
            c.drawText("No calibrated samples in this window", 4, pad, pen);
            return;
        }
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
                    pen.setColor((events & 1) != 0 ? ERROR : (events & 2) != 0 ? PRIMARY_CONTAINER : WARNING);
                    c.drawCircle(last, y0, dp(getContext(), 4), pen);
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
