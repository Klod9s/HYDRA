// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.advisor.ComparisonDisplay.Metric.*;
import static com.hydra.kernelmanager.advisor.ComparisonDisplay.Tone.*;

public class ComparisonDisplayTest {
    @Test public void colorUsesTheMetricDirectionAndReversesOnSwap() {
        for (ComparisonDisplay.Metric m : ComparisonDisplay.Metric.values()) {
            boolean lowerWins = m == POWER || m == ENERGY;
            assertEquals(lowerWins ? BETTER : WORSE, m.tone(SessionComparison.change(120, 95), true));
            assertEquals(lowerWins ? WORSE : BETTER, m.tone(SessionComparison.change(95, 120), true));
            assertEquals(UNCERTAIN, m.tone(Double.NaN, true));
            assertEquals(NEUTRAL, m.tone(0, true));
        }
    }

    @Test public void thresholdsAndPacingGateAreAppliedBeforeRounding() {
        assertEquals(NEUTRAL, FPS.tone(0.1, false));
        assertEquals(WORSE, FPS.tone(-3, false));
        assertEquals(BETTER, POWER.tone(-7.7, false));
        assertEquals(BETTER, EFFICIENCY.tone(8.4, false));
        assertEquals(NEUTRAL, ENERGY.tone(4.99, true));
        assertEquals(UNCERTAIN, LOW.tone(9.3, false));
        assertEquals(UNCERTAIN, WORST_LOW.tone(32.9, false));
        assertEquals(BETTER, LOW.tone(5, true));
        assertEquals(NEUTRAL, WORST_LOW.tone(9.9, true));
        assertEquals(WORSE, WORST_LOW.tone(-10, true));
    }

    @Test public void missingDataAndNearZeroStayDistinct() {
        assertEquals("—", ComparisonDisplay.change(Double.NaN));
        assertEquals("—", ComparisonDisplay.value(Double.POSITIVE_INFINITY," W"));
        assertEquals("0.0%", ComparisonDisplay.change(-0.001));
        assertEquals("-7.7%", ComparisonDisplay.change(-7.7));
        assertEquals("+8.4%", ComparisonDisplay.change(8.4));
    }

    @Test public void onlyValidSessionNamesAreFormatted() {
        String name = "session_2026-12-18_13-07-25.csv";
        String invalid = "session_2026-02-30_13-07-25.csv";
        assertFalse(name.equals(ComparisonDisplay.sessionTitle(name)));
        assertEquals(invalid, ComparisonDisplay.sessionTitle(invalid));
        assertEquals("Ranked match", ComparisonDisplay.sessionTitle("Ranked match"));
    }
}
