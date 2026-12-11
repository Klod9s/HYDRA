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
        for(HardwareSnapshot.Device d:legacy) {
            boolean duplicate=false;
            for(HardwareSnapshot.Device existing:result) if(aliases(existing,d)) {
                duplicate=true; break;
            }
            if(!duplicate) result.add(d);
        }
        return Collections.unmodifiableList(result);
    }
}
