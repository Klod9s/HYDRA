package com.hydra.kernelmanager.profiles;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Preserve the original grep ordering and root window-focus vs Shizuku resumed-activity choice. */
final class ForegroundDumpParser {
    private static final Pattern COMPONENT = Pattern.compile(
            "([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)/[A-Za-z0-9_.$]+");
    private static final Pattern ROOT_FOCUS = Pattern.compile(
            "mCurrentFocus=Window[^\\r\\n]*?\\s+u[0-9]+\\s+([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)/");

    private static final Pattern DISPLAY_HEADER = Pattern.compile("^\\s*Display:\\s*mDisplayId=(\\d+)\\b.*");
    // Preserve display headers when filtering the shell fallback; never grep
    // component names alone (that would lose the display association).
    static final String DISPLAY_DUMP_COMMAND = "dumpsys window displays 2>/dev/null | "
            + "grep -E '^[[:space:]]*Display:[[:space:]]*mDisplayId=|^[[:space:]]*mCurrentFocus=|^[[:space:]]*mFocusedApp='";
    private ForegroundDumpParser() {}

    static String parseTopResumed(String raw) {
        if (raw==null) return "";
        String top="", resumed="";
        boolean ambiguous=false;
        for (int start=0;start<raw.length();) {
            int end=raw.indexOf('\n',start);
            if(end<0)end=raw.length();
            String s=raw.substring(start,end).trim();
            start=end+1;
            boolean isTop=s.startsWith("topResumedActivity=") || s.startsWith("mTopResumedActivity=");
            boolean isResumed=s.startsWith("mResumedActivity:") || s.startsWith("mResumedActivity=")
                    || s.startsWith("ResumedActivity:");
            if (!isTop && !isResumed) continue;
            Matcher m=COMPONENT.matcher(s);
            if (!m.find()) continue;
            String pkg=m.group(1);
            if ("com.android.systemui".equals(pkg)) continue;
            if (isTop) {
                if (!top.isEmpty() && !top.equals(pkg)) return "";
                top=pkg;
            } else {
                if (!resumed.isEmpty() && !resumed.equals(pkg)) ambiguous=true;
                resumed=pkg;
            }
        }
        return !top.isEmpty()?top:ambiguous?"":resumed;
    }


    /** Only inspect the requested WindowManager display section. */
    static String parseDisplay(String dump, int displayId) {
        if (dump == null || displayId < 0) return "";
        boolean target = false;
        String focusedApp = "", focusedWindow = "";
        for (String line : dump.split("\\r?\\n")) {
            Matcher header = DISPLAY_HEADER.matcher(line);
            if (header.matches()) {
                if (target) break;
                target = Integer.toString(displayId).equals(header.group(1));
            } else if (target) {
                String value = line.trim();
                if (value.startsWith("mCurrentFocus=")) {
                    Matcher m = COMPONENT.matcher(value);
                    if (m.find()) focusedWindow = m.group(1);
                } else if (value.startsWith("mFocusedApp=")) {
                    Matcher m = COMPONENT.matcher(value);
                    if (m.find()) focusedApp = m.group(1);
                }
            }
        }
        if (!focusedWindow.isEmpty() && !"com.android.systemui".equals(focusedWindow)) return focusedWindow;
        return !"com.android.systemui".equals(focusedApp) ? focusedApp : "";
    }

    static String parse(String dump, boolean rootFocus) {
        if (dump == null || dump.isEmpty()) return "";
        int length = dump.length();
        for (int start = 0; start < length;) {
            int end = dump.indexOf('\n', start);
            if (end < 0) end = length;
            if (rootFocus) {
                String line = dump.substring(start, end);
                if (line.contains("mCurrentFocus=Window")) {
                    Matcher matcher = ROOT_FOCUS.matcher(line);
                    // Match grep -m 1: don't skip a malformed first focus line.
                    return matcher.find() ? matcher.group(1) : "";
                }
            } else {
                String line = dump.substring(start, end);
                if (line.contains("ResumedActivity") || line.contains("mFocusedApp")) {
                    Matcher matcher = COMPONENT.matcher(line);
                    if (matcher.find() && !"com.android.systemui".equals(matcher.group(1))) return matcher.group(1);
                }
            }
            start = end + 1;
        }
        return "";
    }

}
