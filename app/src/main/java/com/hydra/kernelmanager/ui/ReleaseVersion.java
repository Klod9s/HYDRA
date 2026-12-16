// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.ui;

// Adapted from Klod9s/ION and Klod9s/ONYX.

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Numeric semantic versions, including numbered beta/RC identifiers. */
final class ReleaseVersion implements Comparable<ReleaseVersion> {
    private static final Pattern FORMAT = Pattern.compile(
            "^[vV]?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?$");
    private final String[] core, pre;
    private ReleaseVersion(String[] core, String[] pre) {
        this.core = core; this.pre = pre;
    }

    static ReleaseVersion parse(String value) {
        if (value == null || value.length() > 100) return null;
        Matcher m = FORMAT.matcher(value);
        if (!m.matches()) return null;
        String[] pre = m.group(4) == null ? new String[0] : m.group(4).split("\\.");
        for (String id : pre) {
            if (numeric(id) && id.length() > 1 && id.charAt(0) == '0') return null;
        }
        return new ReleaseVersion(new String[]{m.group(1), m.group(2), m.group(3)}, pre);
    }

    boolean isPrerelease() { return pre.length != 0; }

    private static boolean numeric(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }

    private static int numberCompare(String a, String b) {
        return a.length() == b.length() ? a.compareTo(b) : Integer.compare(a.length(), b.length());
    }

    @Override public int compareTo(ReleaseVersion other) {
        for (int i = 0; i < 3; i++) {
            int c = numberCompare(core[i], other.core[i]);
            if (c != 0) return c;
        }
        if (pre.length == 0 || other.pre.length == 0)
            return pre.length == other.pre.length ? 0 : pre.length == 0 ? 1 : -1;
        for (int i = 0; i < Math.min(pre.length, other.pre.length); i++) {
            String a = pre[i], b = other.pre[i];
            boolean na = numeric(a), nb = numeric(b);
            int c = na && nb ? numberCompare(a, b) : na != nb ? (na ? -1 : 1) : a.compareTo(b);
            if (c != 0) return c;
        }
        return Integer.compare(pre.length, other.pre.length);
    }

    static boolean eligible(String tag, boolean prerelease, String installed) {
        ReleaseVersion local = parse(installed), remote = parse(tag);
        return local != null && remote != null
                && (local.isPrerelease() || (!prerelease && !remote.isPrerelease()))
                && remote.compareTo(local) > 0;
    }
}
