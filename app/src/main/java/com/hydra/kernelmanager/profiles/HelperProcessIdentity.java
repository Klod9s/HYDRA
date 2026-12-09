package com.hydra.kernelmanager.profiles;

import java.io.BufferedReader;
import java.io.FileReader;

/** PID plus Linux process start ticks, never PID alone. */
final class HelperProcessIdentity {
    private HelperProcessIdentity() {}

    static long readStartTime(int pid) {
        if (pid <= 0) return -1;
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/" + pid + "/stat"))) {
            return parseStartTime(reader.readLine(), pid);
        } catch (Exception unavailable) {
            return -1;
        }
    }

    static boolean matches(int pid, long expectedStart) {
        return expectedStart >= 0 && readStartTime(pid) == expectedStart;
    }

    static long parseStartTime(String stat, int expectedPid) {
        if (stat == null || expectedPid <= 0 || !stat.startsWith(expectedPid + " (")) return -1;
        // comm can contain whitespace and ')' so use the final delimiter.
        int end = stat.lastIndexOf(')');
        if (end < 0 || end + 2 >= stat.length() || stat.charAt(end + 1) != ' ') return -1;
        String[] fields = stat.substring(end + 2).trim().split("\\s+");
        // State is field 3, starttime is field 22.
        if (fields.length < 20 || fields[0].length() != 1
                || "ZXx".contains(fields[0])) return -1;
        try {
            long ticks = Long.parseLong(fields[19]);
            return ticks >= 0 ? ticks : -1;
        } catch (NumberFormatException malformed) {
            return -1;
        }
    }
}
