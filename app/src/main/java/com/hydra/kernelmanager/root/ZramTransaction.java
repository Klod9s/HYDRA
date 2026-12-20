// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Non-destructive setup only. Never resets a device or starts/stops swap. */
public final class ZramTransaction {
    public enum Setting {
        ALGORITHM("comp_algorithm"), SIZE("disksize");
        public final String node;
        Setting(String node) { this.node = node; }
    }
    public enum SwapState { ACTIVE, INACTIVE, UNKNOWN }
    public static final long MIB = 1048576L;
    private static final String HEADER = "Filename Type Size Used Priority";
    private static final String SWAPS = "/proc/swaps";
    private static final String MEMINFO = "/proc/meminfo";

    interface Io {
        String read(String path) throws IOException;
        boolean writable(String path) throws IOException;
        boolean write(String path, String value) throws IOException;
    }

    private ZramTransaction() {}
    public static boolean validPath(String path) {
        return path != null && path.matches("/sys/block/zram[0-9]+");
    }
    private static long number(String raw) {
        if (raw == null || !raw.trim().matches("[0-9]{1,19}")) return -1;
        try { return Long.parseLong(raw.trim()); } catch (NumberFormatException e) { return -1; }
    }
    public static boolean validRequest(Setting s, String value) {
        if (s == Setting.ALGORITHM)
            return CpuGovernorTransaction.validName(value) && !"Unavailable".equals(value);
        if (s != Setting.SIZE) return false;
        for (long mib : new long[]{256,512,1024,2048,4096})
            if (Long.toString(mib*MIB).equals(value)) return true;
        return false;
    }

    public static SwapState swapState(String path, String raw) {
        if (!validPath(path) || raw == null) return SwapState.UNKNOWN;
        String[] lines = raw.trim().split("\\r?\\n");
        if (lines.length == 0 || !HEADER.equals(lines[0].trim().replaceAll("\\s+", " ")))
            return SwapState.UNKNOWN;
        String name = path.substring(path.lastIndexOf('/')+1);
        boolean unknown = false;
        for (int i=1; i<lines.length; i++) {
            if (lines[i].trim().isEmpty()) continue;
            String[] row = lines[i].trim().split("\\s+");
            if (row.length != 5 || !("partition".equals(row[1]) || "file".equals(row[1]))
                    || number(row[2]) <= 0 || number(row[3]) < 0 || number(row[3]) > number(row[2])
                    || !row[4].matches("-?[0-9]+")) { unknown = true; continue; }
            if (row[0].equals("/dev/block/"+name) || row[0].equals("/dev/"+name))
                return SwapState.ACTIVE;
            // An unknown alias may refer to this device. Fail closed.
            if (!row[0].matches("/dev/(block/)?zram[0-9]+")) unknown = true;
        }
        return unknown ? SwapState.UNKNOWN : SwapState.INACTIVE;
    }

    public static String swapTable(HardwareSnapshot snapshot) {
        if (snapshot == null) return null;
        for (HardwareSnapshot.Device d : snapshot.memory) {
            if (!SWAPS.equals(d.path) || !"yes".equals(d.value("complete"))) continue;
            long count = number(d.value("row_count"));
            if (count < 1 || count > 128) return null;
            StringBuilder out = new StringBuilder();
            for (int i=0; i<count; i++) {
                String row = d.fields.get("row_"+i);
                if (row == null || row.trim().isEmpty()) return null;
                out.append(row).append('\n');
            }
            if (d.fields.containsKey("row_"+count)) return null;
            return out.toString();
        }
        return null;
    }
    public static long memTotalKiB(String raw) {
        return memoryKiB(raw,"MemTotal");
    }
    static long memoryKiB(String raw,String key) {
        if (raw == null) return -1;
        for (String line : raw.split("\\r?\\n")) {
            String[] tokens = line.trim().split("\\s+");
            if (tokens.length == 3 && (key+":").equals(tokens[0]) && "kB".equals(tokens[2]))
                return number(tokens[1]);
        }
        return -1;
    }
    private static long snapshotRam(HardwareSnapshot snapshot) {
        if (snapshot == null) return -1;
        for (HardwareSnapshot.Device d : snapshot.memory)
            if (MEMINFO.equals(d.path)) return memTotalKiB("MemTotal: "+d.value("MemTotal"));
        return -1;
    }
    private static boolean unconfigured(String size, String init) {
        return "0".equals(size) && "0".equals(init);
    }
    public static List<String> choices(HardwareSnapshot snapshot, HardwareSnapshot.Device d, Setting s) {
        if (d == null || s == null || !validPath(d.path) ||
                swapState(d.path,swapTable(snapshot)) != SwapState.INACTIVE ||
                !unconfigured(d.value("disksize"),d.value("initstate")) ||
                !"yes".equals(d.value(s.node+"_writable"))) return Collections.emptyList();
        if (s == Setting.ALGORITHM) {
            SystemTuningTransaction.Scheduler algorithms = SystemTuningTransaction.scheduler(d.value(s.node));
            return algorithms.current == null ? Collections.emptyList() : algorithms.choices;
        }
        return sizes(snapshotRam(snapshot));
    }
    private static List<String> sizes(long ramKiB) {
        List<String> result = new ArrayList<>();
        for (long mib : new long[]{256,512,1024,2048,4096})
            if (ramKiB >= mib*1024) result.add(Long.toString(mib*MIB));
        return Collections.unmodifiableList(result);
    }
    public static String current(HardwareSnapshot.Device d, Setting s) {
        if (d == null || s == null) return null;
        return s == Setting.SIZE ? d.value(s.node) : SystemTuningTransaction.scheduler(d.value(s.node)).current;
    }
    private static boolean eligible(Io io, String path, Setting s, String expected, String requested) throws IOException {
        if (swapState(path,io.read(SWAPS)) != SwapState.INACTIVE ||
                !unconfigured(io.read(path+"/disksize").trim(),io.read(path+"/initstate").trim())) return false;
        if (s == Setting.SIZE)
            return "0".equals(expected) && sizes(memTotalKiB(io.read(MEMINFO))).contains(requested);
        SystemTuningTransaction.Scheduler a = SystemTuningTransaction.scheduler(io.read(path+"/comp_algorithm"));
        return expected.equals(a.current) && a.choices.contains(requested);
    }
    static SystemTuningTransaction.Result run(Io io, String path, Setting s, String expected, String requested) {
        if (!validPath(path) || !validRequest(s,requested) ||
                !(s == Setting.SIZE ? "0".equals(expected) : validRequest(s,expected)))
            return result(CpuLimitTransaction.Status.REJECTED,"Invalid ZRAM request.",expected,requested,null);
        boolean attempted = false;
        try {
            String target = path+"/"+s.node;
            if (!eligible(io,path,s,expected,requested) || !io.writable(target) ||
                    !eligible(io,path,s,expected,requested))
                return result(CpuLimitTransaction.Status.REJECTED,"ZRAM is not confirmed inactive and uninitialized, or the choice changed.",expected,requested,null);
            if (expected.equals(requested))
                return result(CpuLimitTransaction.Status.UNCHANGED,"Already selected.",expected,requested,expected);
            attempted = true;
            boolean written = io.write(target,requested);
            String raw = io.read(target).trim();
            String observed = s == Setting.SIZE ? raw : SystemTuningTransaction.scheduler(raw).current;
            String size = io.read(path+"/disksize").trim();
            String init = io.read(path+"/initstate").trim();
            boolean inactive = swapState(path,io.read(SWAPS)) == SwapState.INACTIVE;
            boolean stateMatches = inactive && (s == Setting.SIZE ?
                    requested.equals(size) && "1".equals(init) : unconfigured(size,init));
            if (written && requested.equals(observed) && stateMatches)
                return result(CpuLimitTransaction.Status.APPLIED,"ZRAM configuration verified. Swap was not activated.",expected,requested,observed);
            if (!written && expected.equals(observed) && inactive && unconfigured(size,init))
                return result(CpuLimitTransaction.Status.REJECTED,"Kernel rejected ZRAM configuration.",expected,requested,observed);
            return result(CpuLimitTransaction.Status.UNCERTAIN,"ZRAM state changed or read-back differs. Rescan; no retry or reset.",expected,requested,observed);
        } catch (IOException | RuntimeException e) {
            return result(attempted ? CpuLimitTransaction.Status.UNCERTAIN : CpuLimitTransaction.Status.REJECTED,
                    attempted ? "ZRAM outcome unknown. Rescan." : "Unable to validate ZRAM state.",expected,requested,null);
        }
    }
    private static SystemTuningTransaction.Result result(CpuLimitTransaction.Status status, String detail,
            String original, String requested, String observed) {
        return new SystemTuningTransaction.Result(status,detail,original,requested,observed);
    }
}
