// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;

/** Presentation only. SessionComparison supplies the eligible deltas and TuningVerdict owns the result. */
final class ComparisonDisplay {
    private ComparisonDisplay() {}

    enum Tone { BETTER, WORSE, NEUTRAL, UNCERTAIN }

    enum Metric {
        FPS("Avg FPS", "", TuningVerdict.FPS_THRESHOLD, true),
        LOW("1% low", "", TuningVerdict.LOW_THRESHOLD, true),
        WORST_LOW("Worst 1%", "", TuningVerdict.WORST_LOW_THRESHOLD, true),
        POWER("Power", " W", TuningVerdict.ENERGY_THRESHOLD, false),
        EFFICIENCY("FPS/W", "", TuningVerdict.ENERGY_THRESHOLD, true),
        ENERGY("Energy/frame", " mJ", TuningVerdict.ENERGY_THRESHOLD, false);

        final String label, unit;
        final double threshold;
        final boolean higherIsBetter;

        Metric(String label, String unit, double threshold, boolean higherIsBetter) {
            this.label = label;
            this.unit = unit;
            this.threshold = threshold;
            this.higherIsBetter = higherIsBetter;
        }

        Tone tone(double change, boolean pacing) {
            if (!Double.isFinite(change) || (!pacing && (this == LOW || this == WORST_LOW)))
                return Tone.UNCERTAIN;
            if (Math.abs(change) < threshold) return Tone.NEUTRAL;
            return (change > 0) == higherIsBetter ? Tone.BETTER : Tone.WORSE;
        }
    }

    static String change(double value) {
        if (!Double.isFinite(value)) return "—";
        return Math.abs(value) < 0.05 ? "0.0%" : String.format(Locale.US, "%+.1f%%", value);
    }

    static String value(double number, String unit) {
        return Double.isFinite(number) ? String.format(Locale.US, "%.1f", number) + unit : "—";
    }

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter
            .ofPattern("'session_'uuuu-MM-dd_HH-mm-ss'.csv'", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);

    static String sessionTitle(String title) {
        try {
            LocalDateTime time = LocalDateTime.parse(title, FILE_TIME);
            return time.format(DateTimeFormatter.ofPattern("MMM d, uuuu · h:mm:ss a", Locale.getDefault()));
        } catch (DateTimeParseException e) {
            return title; // Keep aliases and imported filenames intact.
        }
    }

    private static String duration(double seconds) {
        long total = Math.round(seconds);
        return String.format(Locale.US, "%dm %02ds", total / 60, total % 60);
    }

    static String durationWarning(SessionComparison c, SessionStatistics a, SessionStatistics b) {
        if (!c.performanceComparable || c.durationMatch == SessionComparison.DurationMatch.HIGH) return "";
        String level = c.durationMatch == SessionComparison.DurationMatch.LOW ? "Low" : "Moderate";
        return level + " confidence · Unequal lengths (" + duration(a.session.durationSeconds)
                + " vs " + duration(b.session.durationSeconds) + ")";
    }

    static String summary(SessionComparison c, SessionStatistics a, SessionStatistics b) {
        if (!c.performanceComparable)
            return c.blockers.get(0);
        if (c.verdict.status != TuningVerdict.Status.INCONCLUSIVE) return c.verdict.detail;
        String reason;
        if (TuningVerdict.thermalConcern(a) || TuningVerdict.thermalConcern(b))
            reason = "Thermal pressure may have affected the results.";
        else if (!c.powerComparable) reason = "Power data is incomplete.";
        else if (!TuningVerdict.hasPacing(c,a,b)) reason = "Frame pacing data is incomplete.";
        else if (!TuningVerdict.thermalAvailable(a) || !TuningVerdict.thermalAvailable(b))
            reason = "Thermal data is incomplete.";
        else return c.verdict.detail;
        if (c.powerComparable && Math.abs(c.fpsChange) < TuningVerdict.FPS_THRESHOLD
                && Math.abs(c.powerChange) >= TuningVerdict.ENERGY_THRESHOLD)
            return (c.powerChange < 0 ? "Power fell" : "Power rose") + " with similar average FPS. " + reason;
        return reason;
    }
}
