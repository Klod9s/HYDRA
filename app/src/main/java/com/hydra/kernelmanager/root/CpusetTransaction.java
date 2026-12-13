// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.SchedulingPresentation;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** Manual edits of known leaf Android v1 cpusets only; never moves tasks. */
public final class CpusetTransaction {
    public static final String ROOT = "/dev/cpuset";
    public static final String TOPOLOGY = "/sys/devices/system/cpu";
    interface Io extends KernelReadIo {
        boolean writable(String path) throws IOException;
        boolean leaf(String path) throws IOException;
        boolean write(String path, String mask) throws IOException;
    }
    private CpusetTransaction() {}
    public static boolean supported(String path) {
        return unified(path)||(path != null && path.matches("/dev/cpuset/(top-app|foreground|background|system-background|restricted)"));
    }
    public static boolean unified(String path){return com.hydra.kernelmanager.hardware.CgroupV2.cpusetGroup(path);}
    public static String node(String path){return unified(path)?"cpuset.cpus":"cpus";}
    public static String effectiveNode(String path){return unified(path)?"cpuset.cpus.effective":"effective_cpus";}
    public static String parent(String path){return unified(path)?com.hydra.kernelmanager.hardware.CgroupV2.ROOT:ROOT;}
    public static String canonical(List<Integer> cpus) {
        if (cpus == null || cpus.isEmpty()) return "";
        TreeSet<Integer> sorted = new TreeSet<>();
        for (Integer n : cpus) {
            if (n == null || n < 0 || n > 1023) return "";
            sorted.add(n);
        }
        StringBuilder out = new StringBuilder();
        int start = -1, end = -1;
        for (int n : sorted) {
            if (start < 0) { start = end = n; continue; }
            if (n == end+1) { end = n; continue; }
            append(out,start,end); start = end = n;
        }
        append(out,start,end);
        return out.toString();
    }
    private static void append(StringBuilder out,int start,int end) {
        if (out.length()>0) out.append(',');
        out.append(start);
        if (end!=start) out.append('-').append(end);
    }
    public static String normalize(String raw) {
        return canonical(SchedulingPresentation.cpuList(raw));
    }
    public static boolean validMask(String mask) {
        return mask != null && !mask.isEmpty() && mask.equals(normalize(mask));
    }
    public static HardwareSnapshot.Device find(HardwareSnapshot snapshot,String path) {
        if (snapshot != null) for (HardwareSnapshot.Device d : snapshot.scheduling)
            if (path.equals(d.path)) return d;
        return null;
    }
    private static List<Integer> intersection(String possible,String online,String parent,String effective) {
        List<Integer> result = new ArrayList<>(SchedulingPresentation.cpuList(possible));
        result.retainAll(SchedulingPresentation.cpuList(online));
        result.retainAll(SchedulingPresentation.cpuList(parent));
        result.retainAll(SchedulingPresentation.cpuList(effective));
        return Collections.unmodifiableList(result);
    }
    public static List<Integer> allowed(HardwareSnapshot snapshot,HardwareSnapshot.Device group) {
        if (group == null || !supported(group.path) || !"yes".equals(group.value(node(group.path)+"_writable"))
                || !"yes".equals(group.value("leaf"))) return Collections.emptyList();
        if(unified(group.path)&&!"yes".equals(group.value("cpuset2_verified")))return Collections.emptyList();
        HardwareSnapshot.Device topology = find(snapshot,TOPOLOGY), parent = find(snapshot,parent(group.path));
        if (topology == null || parent == null) return Collections.emptyList();
        List<Integer> allowed = intersection(topology.value("possible"),topology.value("online"),
                parent.value(unified(group.path)?effectiveNode(group.path):node(group.path)),parent.value(effectiveNode(group.path)));
        String current = normalize(group.value(node(group.path)));
        if (current.isEmpty() || !current.equals(normalize(group.value(effectiveNode(group.path))))
                || !permits(group.path,allowed,current)) return Collections.emptyList();
        return allowed;
    }
    public static boolean permits(String path,List<Integer> allowed,String requested) {
        return supported(path) && allowed != null && validMask(requested)
                && allowed.containsAll(SchedulingPresentation.cpuList(requested));
    }
    private static final class Live {
        final String possible, online, parent, parentEffective, current, effective;
        final List<Integer> allowed;
        Live(Io io,String path) throws IOException {
            String root=parent(path),effectiveNode=effectiveNode(path);
            String[] values=io.readMany(TOPOLOGY+"/possible",TOPOLOGY+"/online",root+"/"+(unified(path)?effectiveNode:node(path)),
                    root+"/"+effectiveNode,path+"/"+node(path),path+"/"+effectiveNode);
            possible=normalize(values[0]); online=normalize(values[1]);
            parent=normalize(values[2]); parentEffective=normalize(values[3]);
            current=normalize(values[4]); effective=normalize(values[5]);
            allowed = intersection(possible,online,parent,parentEffective);
        }
        boolean matches(Live other) {
            return possible.equals(other.possible) && online.equals(other.online)
                    && parent.equals(other.parent) && parentEffective.equals(other.parentEffective);
        }
        boolean ready(String expected,String path,String requested,List<Integer> offered) {
            return expected.equals(current) && coherent(path,requested,offered);
        }
        boolean coherent(String path,String requested,List<Integer> offered){
            return current.equals(effective)
                    && !current.isEmpty() && allowed.equals(offered)
                    && permits(path,allowed,current)
                    && permits(path,allowed,requested);
        }
    }
    static SystemTuningTransaction.Result run(Io io,String path,String expected,String requested,List<Integer> offered) {
        return run(io,path,expected,requested,offered,false,()->true);
    }
    static SystemTuningTransaction.Result run(Io io,String path,String expected,String requested,List<Integer> offered,
            boolean automatic,java.util.function.BooleanSupplier stillCurrent){
        if (!supported(path) || (automatic&&unified(path)) || !validMask(expected) || !permits(path,offered,requested))
            return result(CpuLimitTransaction.Status.REJECTED,"Invalid cpuset request.",null,requested,null);
        String original = null;
        boolean attempted = false;
        try {
            Live first = new Live(io,path); original = first.current;
            if(automatic && !expected.equals(first.current) && first.coherent(path,requested,offered)
                    && io.leaf(path) && io.writable(path+"/"+node(path)))
                return conflict("Cpuset changed before write; fresh review required.",original,requested,first.current);
            if (!first.ready(expected,path,requested,offered) || !io.leaf(path) || !io.writable(path+"/"+node(path)))
                return result(CpuLimitTransaction.Status.REJECTED,"Current mask, topology, leaf or node access changed. Rescan.",original,requested,original,
                        !first.current.equals(first.effective));
            if (expected.equals(requested))
                return result(CpuLimitTransaction.Status.UNCHANGED,"Already selected.",original,requested,original);
            Live fresh = new Live(io,path);
            if(automatic && first.matches(fresh) && fresh.coherent(path,requested,offered)
                    && !expected.equals(fresh.current) && io.leaf(path))
                return conflict("Cpuset changed during validation; fresh review required.",original,requested,fresh.current);
            if (!first.matches(fresh) || !fresh.ready(expected,path,requested,offered) || !io.leaf(path))
                return result(CpuLimitTransaction.Status.REJECTED,"Cpuset state changed during validation.",original,requested,fresh.current,
                        !first.matches(fresh) || !fresh.current.equals(fresh.effective));
            if(automatic && !stillCurrent.getAsBoolean())
                return conflict("Foreground changed before cpuset write; obsolete target cancelled.",original,requested,fresh.current);
            attempted = true;
            boolean written = io.write(path+"/"+node(path),requested);
            Live after = new Live(io,path);
            boolean stable = fresh.matches(after) && io.leaf(path);
            if (written && stable && requested.equals(after.current) && requested.equals(after.effective))
                return result(CpuLimitTransaction.Status.APPLIED,"Configured and effective masks verified.",original,requested,after.current);
            // An acknowledged write plus stable topology and matching configured/effective
            // masks is a known conflict, not a lost reply or unknown state. Never report APPLIED.
            if(automatic && written && stable && after.coherent(path,requested,offered))
                return conflict("Cpuset write accepted; coherent read-back differs from request.",original,requested,after.current);
            if (!written && stable && original.equals(after.current) && original.equals(after.effective))
                return result(CpuLimitTransaction.Status.REJECTED,"Kernel rejected cpuset change.",original,requested,after.current);
            return result(CpuLimitTransaction.Status.UNCERTAIN,"Cpuset outcome differs from request. Rescan; no retry.",original,requested,after.current);
        } catch (IOException | RuntimeException e) {
            return result(attempted ? CpuLimitTransaction.Status.UNCERTAIN : CpuLimitTransaction.Status.REJECTED,
                    attempted ? "Cpuset outcome unknown. Rescan." : "Unable to validate cpuset.",original,requested,null);
        }
    }
    private static SystemTuningTransaction.Result conflict(String detail,String original,String requested,String observed){
        return new SystemTuningTransaction.Result(CpuLimitTransaction.Status.REJECTED,detail,original,requested,observed,false,true);
    }
    private static SystemTuningTransaction.Result result(CpuLimitTransaction.Status status,String detail,
            String original,String requested,String observed) {
        return result(status,detail,original,requested,observed,false);
    }
    private static SystemTuningTransaction.Result result(CpuLimitTransaction.Status status,String detail,
            String original,String requested,String observed,boolean companionChanged) {
        return new SystemTuningTransaction.Result(status,detail,original,requested,observed,companionChanged);
    }
}
