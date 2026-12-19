// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.Arrays;
import java.util.BitSet;

/** Same elapsed-time definition and window boundaries as ONYX. Inputs are valid intervals in ms. */
final class FrameLows {
    static final int WINDOW = 1000;
    private static final int STEP = WINDOW / 2;
    private FrameLows() {}

    /** Sorts in place. Call only after computing all time-ordered metrics. */
    static double overall(double[] intervals, int count) {
        if (count < WINDOW) return Double.NaN;
        Arrays.sort(intervals, 0, count);
        int k = (int) Math.ceil(count * 0.01);
        double elapsed = 0;
        for (int i = count - 1; i >= count - k; --i) elapsed += intervals[i];
        return 1000.0 * k / elapsed;
    }

    static double worst(double[] intervals, int count, BitSet breaks) {
        double[] slow = new double[WINDOW / 100];
        double worst = Double.POSITIVE_INFINITY;
        for (int start = 0; start < count;) {
            int end = breaks.nextSetBit(start + 1);
            if (end < 0 || end > count) end = count;
            int last = end - WINDOW;
            for (int offset = start; offset <= last; offset = Math.min(offset + STEP, last)) {
                worst = Math.min(worst, windowLow(intervals, offset, slow));
                if (offset == last) break; // Include a final partial stride exactly once.
            }
            start = end;
        }
        return Double.isFinite(worst) ? worst : Double.NaN;
    }

    private static double windowLow(double[] intervals, int offset, double[] slow) {
        // Maintain the ten longest intervals in descending order without allocating per window.
        Arrays.fill(slow, 0);
        for (int i = offset; i < offset + WINDOW; i++) {
            double ms = intervals[i];
            int j = slow.length - 1;
            if (ms <= slow[j]) continue;
            while (j > 0 && slow[j - 1] < ms) {
                slow[j] = slow[j - 1];
                j--;
            }
            slow[j] = ms;
        }
        double elapsed = 0;
        for (double ms : slow) elapsed += ms;
        return 1000.0 * slow.length / elapsed;
    }
}
