// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.Arrays;
import java.util.BitSet;

/** Same elapsed-time definition and window boundaries as ONYX. Inputs are valid intervals in ms. */
final class FrameLows {
    static final int WINDOW = 1000;
    private static final int STEP = WINDOW / 2;
    private FrameLows() {}

    /** Reorders valid intervals in place. Call only after computing all time-ordered metrics. */
    static double overall(double[] intervals, int count) {
        if (count < WINDOW) return Double.NaN;
        return lowForWindow(intervals, count);
    }

    // Short Advisor windows use the same calculation on a private scratch buffer.
    static double lowForWindow(double[] intervals, int count) {
        int k = (int) Math.ceil(count * 0.01);
        selectSlowest(intervals, count, count - k);
        // Keep the original descending addition order, including ties at the cutoff.
        Arrays.sort(intervals, count - k, count);
        double elapsed = 0;
        for (int i = count - 1; i >= count - k; --i) elapsed += intervals[i];
        return 1000.0 * k / elapsed;
    }

    /** Place the largest count - cutoff values in the tail without sorting the rest. */
    private static void selectSlowest(double[] a, int count, int cutoff) {
        int sorted = 1;
        while (sorted < count && a[sorted - 1] <= a[sorted]) sorted++;
        if (sorted == count) return;
        int lo = 0, hi = count - 1;
        // Fall back to sorting the remaining range after four full passes of work.
        long budget = 4L * count;
        while (lo < hi) {
            budget -= hi - lo + 1;
            if (budget < 0) {
                Arrays.sort(a, lo, hi + 1);
                return;
            }
            double pivot = a[(lo + hi) >>> 1];
            int left = lo, right = hi, i = lo;
            while (i <= right) {
                double value = a[i];
                if (value < pivot) {
                    a[i++] = a[left];
                    a[left++] = value;
                } else if (value > pivot) {
                    a[i] = a[right];
                    a[right--] = value;
                } else {
                    i++;
                }
            }
            // Values from left through right equal the pivot, including any cutoff ties.
            if (cutoff < left) hi = left - 1;
            else if (cutoff > right) lo = right + 1;
            else return;
        }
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
