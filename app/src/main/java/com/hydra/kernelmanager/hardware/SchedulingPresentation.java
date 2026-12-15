// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/** Read-only CPU-list parsing. Empty masks are not treated as CPU 0. */
public final class SchedulingPresentation {
    private SchedulingPresentation() {}
    private static final java.util.regex.Pattern POLICY_GOVERNOR =
            java.util.regex.Pattern.compile("/sys/devices/system/cpu/cpufreq/policy(0|[1-9][0-9]{0,5})/(walt|schedutil|conservative)");

    /** Stable UI order, independent of the order in which kernel paths reappear.
     * Shared schedutil has no single policy ID and follows the per-policy cards.
     * This is presentation only: discovery and transaction order are unchanged.
     */
    public static boolean configurableGovernor(String name){
        return "walt".equals(name)||"schedutil".equals(name)||"conservative".equals(name);
    }
    public static boolean sharedGovernorPath(String path){
        return SchedutilCatalog.GLOBAL.equals(path)||(SchedutilCatalog.ROOT+"conservative").equals(path);
    }
    public static boolean governorSettingsPath(String path){
        return path!=null && (POLICY_GOVERNOR.matcher(path).matches()||sharedGovernorPath(path));
    }
    public static List<HardwareSnapshot.Device> activeGovernorCards(HardwareSnapshot snapshot,String policy,String name){
        if(snapshot==null||!snapshot.loaded(HardwareSnapshot.Page.GOVERNOR)||!configurableGovernor(name))return Collections.emptyList();
        boolean active=false;
        for(HardwareSnapshot.Device d:snapshot.cpu)
            if(d.path.equals(policy)&&name.equals(d.value("scaling_governor"))){active=true;break;}
        if(!active)return Collections.emptyList();
        List<HardwareSnapshot.Device> result=new ArrayList<>();
        for(HardwareSnapshot.Device d:governorCards(snapshot))
            if((d.path.equals(policy+"/"+name)||sharedGovernorPath(d.path)&&d.path.equals(SchedutilCatalog.ROOT+name))
                    && d.fields.keySet().stream().anyMatch(k->!k.equals("interface")&&!k.endsWith("_writable")))
                result.add(d);
        return Collections.unmodifiableList(result);
    }
    public static List<HardwareSnapshot.Device> governorCards(HardwareSnapshot snapshot) {
        List<HardwareSnapshot.Device> cards=new ArrayList<>();
        for(HardwareSnapshot.Device d:snapshot.scheduling)
            if(governorSettingsPath(d.path))
                cards.add(d);
        cards.sort(java.util.Comparator.comparingInt((HardwareSnapshot.Device d)->governorPolicy(d.path))
                .thenComparing(d->d.path));
        return Collections.unmodifiableList(cards);
    }

    public static List<HardwareSnapshot.Device> policyGovernorCards(HardwareSnapshot snapshot,String policy){
        List<HardwareSnapshot.Device> result=new ArrayList<>();
        for(HardwareSnapshot.Device d:governorCards(snapshot))
            if(d.path.equals(policy+"/walt")||d.path.equals(policy+"/schedutil")||d.path.equals(policy+"/conservative"))result.add(d);
        return Collections.unmodifiableList(result);
    }
    public static List<HardwareSnapshot.Device> sharedGovernorCards(HardwareSnapshot snapshot){
        List<HardwareSnapshot.Device> result=new ArrayList<>();
        for(HardwareSnapshot.Device d:governorCards(snapshot))
            if(sharedGovernorPath(d.path))result.add(d);
        return Collections.unmodifiableList(result);
    }
    private static int governorPolicy(String path) {
        java.util.regex.Matcher match=POLICY_GOVERNOR.matcher(path);
        return match.matches()?Integer.parseInt(match.group(1)):Integer.MAX_VALUE;
    }
    public static List<Integer> cpuList(String raw) {
        if (raw == null || raw.length() > 8192 || raw.trim().isEmpty()) return Collections.emptyList();
        TreeSet<Integer> cpus = new TreeSet<>();
        for (String part : raw.trim().split(",", -1)) {
            if (!part.matches("[0-9]{1,4}(-[0-9]{1,4})?")) return Collections.emptyList();
            String[] bounds = part.split("-");
            int start = Integer.parseInt(bounds[0]);
            int end = bounds.length == 1 ? start : Integer.parseInt(bounds[1]);
            if (start > end || end > 1023) return Collections.emptyList();
            for (int cpu = start; cpu <= end; cpu++) cpus.add(cpu);
        }
        return Collections.unmodifiableList(new ArrayList<>(cpus));
    }

    /** cpufreq exposes related_cpus as whitespace-separated IDs; cpuset uses ranges. */
    public static List<Integer> policyCpuList(String raw) {
        if (raw==null || raw.length()>8192) return Collections.emptyList();
        return cpuList(raw.trim().replaceAll("\\s*,\\s*",",").replaceAll("\\s+",","));
    }

    public static String policyCores(String raw) {
        List<Integer> cpus=policyCpuList(raw);
        if (cpus.isEmpty()) return "Unavailable";
        StringBuilder out=new StringBuilder();
        for (int i=0;i<cpus.size();) {
            int start=cpus.get(i),end=start;
            while (++i<cpus.size() && cpus.get(i)==end+1) end=cpus.get(i);
            if (out.length()>0) out.append(", ");
            out.append(start);
            if (end!=start) out.append("–").append(end);
        }
        return out.toString();
    }

    public static String cpuSummary(String raw) {
        if ("<empty>".equals(raw)) return "Empty / inherited where applicable";
        List<Integer> cpus = cpuList(raw);
        if (cpus.isEmpty()) return "Unavailable".equals(raw) ? raw : "Unrecognized: " + raw;
        return raw;
    }
}
