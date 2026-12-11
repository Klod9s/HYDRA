// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Conservative grouping of legacy aliases. Never synthesizes writable policy paths. */
public final class LegacyCpuDiscovery {
    private static final String ROOT="/sys/devices/system/cpu/";
    private LegacyCpuDiscovery() {}
    public static boolean isLegacy(String path) {
        return path!=null && path.matches(ROOT+"cpu(0|[1-9][0-9]{0,3})/cpufreq");
    }
    private static int core(String path) {
        return Integer.parseInt(path.substring(ROOT.length()+3,path.length()-8));
    }
    private static List<Integer> related(HardwareSnapshot.Device d) {
        List<Integer> ids=SchedulingPresentation.cpuList(d.value("related_cpus").trim()
                .replaceAll("\\s*,\\s*",",").replaceAll("\\s+",","));
        return ids.contains(core(d.path))?ids:Collections.emptyList();
    }
    /** Require an identifiable representative and disjoint known policy masks.
     * Unknown legacy identities remain read-only, rather than guessing a write target.
     */
    public static HardwareSnapshot.Device writableRepresentative(HardwareSnapshot snapshot,String path) {
        if(snapshot==null || !isLegacy(path))return null;
        HardwareSnapshot.Device selected=null;
        for(HardwareSnapshot.Device device:snapshot.cpu){
            if(!isLegacy(device.path))return null;
            if(path.equals(device.path))selected=device;
        }
        if(selected==null || "yes".equals(selected.value("legacy_identity_conflict")) || related(selected).isEmpty() || !validCanonical(selected.value("canonical_path"))
                || !validDriver(selected))return null;
        for(HardwareSnapshot.Device peer:snapshot.cpu){
            if(peer==selected)continue;
            if("yes".equals(peer.value("legacy_identity_conflict")) || related(peer).isEmpty() || !validCanonical(peer.value("canonical_path"))
                    || !validDriver(peer)
                    || selected.value("canonical_path").equals(peer.value("canonical_path"))
                    || !Collections.disjoint(related(selected),related(peer)))return null;
        }
        return selected;
    }
    private static boolean validDriver(HardwareSnapshot.Device device){
        // Device.value() returns "Unavailable" for missing fields. That
        // sentinel also matches the driver-name regex, so require raw evidence.
        String driver=device.fields.get("scaling_driver");
        return driver!=null && !"Unavailable".equalsIgnoreCase(driver)
                && driver.matches("[A-Za-z0-9_-]{1,63}");
    }
    private static boolean validCanonical(String path){
        return isLegacy(path) || path.matches(ROOT+"cpufreq/policy(0|[1-9][0-9]{0,5})");
    }
    public static boolean sameIdentity(HardwareSnapshot.Device a,HardwareSnapshot.Device b){
        return a!=null && b!=null && !"yes".equals(a.value("legacy_identity_conflict"))
                && !"yes".equals(b.value("legacy_identity_conflict")) && isLegacy(a.path) && a.path.equals(b.path)
                && validCanonical(a.value("canonical_path"))
                && a.value("canonical_path").equals(b.value("canonical_path"))
                && validDriver(a) && validDriver(b)
                && a.value("scaling_driver").equals(b.value("scaling_driver"))
                && !related(a).isEmpty() && related(a).equals(related(b));
    }

    private static boolean aliases(HardwareSnapshot.Device a,HardwareSnapshot.Device b) {
        String ca=a.fields.get("canonical_path"), cb=b.fields.get("canonical_path");
        if(ca!=null && ca.equals(cb) && (isLegacy(ca)
                || ca.matches(ROOT+"cpufreq/policy(0|[1-9][0-9]{0,5})"))) return true;
        List<Integer> x=related(a),y=related(b);
        return !x.isEmpty() && x.equals(y);
    }
    static List<HardwareSnapshot.Device> normalize(List<HardwareSnapshot.Device> devices) {
        List<HardwareSnapshot.Device> modern=new ArrayList<>(),legacy=new ArrayList<>();
        for(HardwareSnapshot.Device d:devices) {
            if(isLegacy(d.path)) legacy.add(d);
            else modern.add(d);
        }
        if(!modern.isEmpty()) return Collections.unmodifiableList(modern);
        legacy.sort(Comparator.comparingInt(d->core(d.path)));
        List<HardwareSnapshot.Device> result=new ArrayList<>();
        // Resolve the whole alias component, not just the first representative.
        // A contradictory intermediate alias can connect two otherwise distinct
        // representatives; dropping it must never make either appear writable.
        boolean[] visited=new boolean[legacy.size()];
        for(int i=0;i<legacy.size();i++){
            if(visited[i])continue;
            HardwareSnapshot.Device representative=legacy.get(i);
            List<Integer> component=new ArrayList<>();
            component.add(i);visited[i]=true;
            boolean conflict="yes".equals(representative.value("legacy_identity_conflict"));
            for(int cursor=0;cursor<component.size();cursor++){
                HardwareSnapshot.Device current=legacy.get(component.get(cursor));
                if(!validCanonical(representative.value("canonical_path"))
                        || !representative.value("canonical_path").equals(current.value("canonical_path"))
                        || related(representative).isEmpty() || !related(representative).equals(related(current))
                        || !validDriver(representative) || !validDriver(current)
                        || !representative.value("scaling_driver").equals(current.value("scaling_driver"))
                        || "yes".equals(current.value("legacy_identity_conflict"))){
                    if(current!=representative || "yes".equals(current.value("legacy_identity_conflict")))
                        conflict=true;
                }
                for(int j=0;j<legacy.size();j++){
                    if(!visited[j] && aliases(current,legacy.get(j))){
                        visited[j]=true;component.add(j);
                    }
                }
            }
            if(conflict){
                java.util.Map<String,String> fields=new java.util.LinkedHashMap<>(representative.fields);
                fields.put("legacy_identity_conflict","yes");
                representative=new HardwareSnapshot.Device(representative.path,fields);
            }
            result.add(representative);
        }
        return Collections.unmodifiableList(result);
    }
}
