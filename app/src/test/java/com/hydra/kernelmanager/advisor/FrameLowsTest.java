// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class FrameLowsTest {
    @Test public void overallMatchesFullSortBitForBit() {
        Random random = new Random(49123);
        for (int count : new int[]{999, 1000, 1001, 1099, 1100, 1101, 8193, 60000}) {
            for (int shape = 0; shape < 6; shape++) {
                double[] frames = new double[count + 1];
                for (int i = 0; i < count; i++) {
                    switch (shape) {
                        case 0: frames[i] = 8.333; break;
                        case 1: frames[i] = 0.001 + i * 0.1; break;
                        case 2: frames[i] = (count - i) * 0.1; break;
                        case 3: frames[i] = i % 200 == 0 ? 42.75 : 16.666; break;
                        case 4: frames[i] = random.nextInt(8) + 8.1; break;
                        default: frames[i] = 0.001 + random.nextDouble() * 9999;
                    }
                }
                frames[count] = 10000; // Spare capacity must never participate.
                double[] sorted = Arrays.copyOf(frames, count);
                Arrays.sort(sorted);
                int k = (int) Math.ceil(count * 0.01);
                double elapsed = 0;
                for (int i = count - 1; i >= count - k; i--) elapsed += sorted[i];
                double expected = count < 1000 ? Double.NaN : 1000.0 * k / elapsed;
                assertEquals("count=" + count + " shape=" + shape,
                        Double.doubleToLongBits(expected), Double.doubleToLongBits(FrameLows.overall(frames, count)));
                assertEquals(10000, frames[count], 0);
            }
        }
    }
}
