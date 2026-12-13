// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class DirectGovernorDiscoveryTest {
    private static final String ROOT="/sys/devices/system/cpu/cpufreq",P=ROOT+"/policy0",W=P+"/walt";
    private static final String GROUP="/dev/cpuset/background";
    private static final class Fake implements DirectGovernorDiscovery.Source {
        final Map<String,String[]> dirs=new HashMap<>();
        final Map<String,String> nodes=new HashMap<>();
        final Set<String> writable=new HashSet<>();
        final Set<String> unreadable=new HashSet<>();
        final Map<String,Integer> stats=new HashMap<>();
        public DirectGovernorDiscovery.Kind kind(String p){
            stats.put(p,stats.getOrDefault(p,0)+1);
            if(dirs.containsKey(p))return DirectGovernorDiscovery.Kind.DIRECTORY;
            if(nodes.containsKey(p))return DirectGovernorDiscovery.Kind.REGULAR;
            return DirectGovernorDiscovery.Kind.MISSING;
        }
        public String[] list(String p)throws IOException{
            if(!dirs.containsKey(p))throw new IOException("not a directory");
            return dirs.get(p).clone();
        }
        public String read(String p)throws IOException{
            if(unreadable.contains(p) || !nodes.containsKey(p))throw new IOException("read failed");
            return nodes.get(p);
        }
        public boolean writable(String p){return writable.contains(p);}
    }
    private Fake device(){
        Fake f=new Fake();
        f.dirs.put(ROOT,new String[]{"policy0","boost"});
        f.dirs.put(P,new String[]{"walt","scaling_governor"});
        f.dirs.put(W,new String[]{"hispeed_load","boost"});
        f.nodes.put(P+"/scaling_governor","walt");
        f.nodes.put(P+"/scaling_available_frequencies","441600 614400 1286400");
        f.nodes.put(W+"/hispeed_load","85");
        f.nodes.put(W+"/boost","0");
        f.writable.add(W+"/hispeed_load");
        return f;
    }
    @Test public void discoversCpuAndGovernorCapabilitiesWithoutInventingNodes()throws IOException{
        HardwareSnapshot s=DirectGovernorDiscovery.scan(device(),true);
        assertEquals(1,s.cpu.size());
        assertEquals(P,s.cpu.get(0).path);
        assertEquals("walt",s.cpu.get(0).value("scaling_governor"));
        HardwareSnapshot.Device w=CpusetTransaction.find(s,W);
        assertNotNull(w);
        assertEquals("85",w.value("hispeed_load"));
        assertEquals("yes",w.value("hispeed_load_writable"));
        assertEquals("no",w.value("boost_writable"));
        assertFalse(w.fields.containsKey("hispeed_freq"));
        assertFalse(w.fields.containsKey("hispeed_freq_writable"));
    }
    @Test public void cpuOnlyAndUnsupportedGovernorRemainSeparate()throws IOException{
        Fake f=device();
        assertTrue(DirectGovernorDiscovery.scan(f,false).scheduling.isEmpty());
        f.dirs.remove(W);
        assertTrue(DirectGovernorDiscovery.scan(f,true).scheduling.isEmpty());
    }
    @Test(expected=IOException.class) public void unreadableExistingFieldRequiresFallback()throws IOException{
        Fake f=device();f.unreadable.add(W+"/hispeed_load");
        DirectGovernorDiscovery.scan(f,true);
    }
    @Test(expected=IOException.class) public void unexpectedPolicyNameRequiresFallback()throws IOException{
        Fake f=device();f.dirs.put(ROOT,new String[]{"policy0","policy01"});
        DirectGovernorDiscovery.scan(f,true);
    }
    @Test public void leafProbeIncludesHiddenDirectoriesAndRejectsMissingChildren()throws IOException{
        Fake f=device();f.dirs.put(GROUP,new String[]{"cpus",".hidden"});
        f.nodes.put(GROUP+"/cpus","0-2");f.nodes.put(GROUP+"/.hidden","1");
        assertTrue(DirectGovernorDiscovery.leaf(f,GROUP));
        f.nodes.remove(GROUP+"/.hidden");f.dirs.put(GROUP+"/.hidden",new String[0]);
        assertFalse(DirectGovernorDiscovery.leaf(f,GROUP));
        f.dirs.remove(GROUP+"/.hidden");
        try{DirectGovernorDiscovery.leaf(f,GROUP);fail("ambiguous listing must fall back");}
        catch(IOException expected){}
    }

    @Test public void editableFieldsAreStattedOnceDuringDiscovery()throws IOException{
        Fake f=device();
        String dir=P+"/schedutil";
        f.dirs.put(dir,new String[]{"rate_limit_us"});
        f.nodes.put(dir+"/rate_limit_us","1000");
        HardwareSnapshot s=DirectGovernorDiscovery.scan(f,true);
        assertEquals(Integer.valueOf(1),f.stats.get(W+"/hispeed_load"));
        assertEquals(Integer.valueOf(1),f.stats.get(W+"/hispeed_freq"));
        assertEquals(Integer.valueOf(1),f.stats.get(dir+"/rate_limit_us"));
        assertEquals("yes",CpusetTransaction.find(s,W).value("hispeed_load_writable"));
    }

    @Test public void switchRediscoveryRemovesOldGovernorAndLoadsNewScope()throws IOException{
        Fake f=device();
        String global=ROOT+"/walt",schedutil=P+"/schedutil";
        f.dirs.put(global,new String[]{"boost"});
        f.nodes.put(global+"/boost","0");
        HardwareSnapshot before=HardwareSnapshot.empty().loadedPage(HardwareSnapshot.Page.CPU,
                DirectGovernorDiscovery.scan(f,false));
        before=before.loadedPage(HardwareSnapshot.Page.GOVERNOR,DirectGovernorDiscovery.scan(f,true));
        before=before.loadedPage(HardwareSnapshot.Page.ADVANCED,HardwareSnapshot.parse(
                "SCHED\t"+global+"\tboost\t0\nSCHED\t/proc/sys/kernel\tprintk\t4\n"));
        f.dirs.remove(W);f.dirs.remove(global);
        f.dirs.put(schedutil,new String[]{"rate_limit_us"});
        f.nodes.put(schedutil+"/rate_limit_us","1000");
        f.nodes.put(P+"/scaling_governor","schedutil");
        HardwareSnapshot fresh=DirectGovernorDiscovery.scanAfterSwitch(f);
        HardwareSnapshot after=before.refreshed(fresh,"WALT",null).loadedPage(HardwareSnapshot.Page.GOVERNOR,fresh);
        assertEquals("schedutil",after.cpu.get(0).value("scaling_governor"));
        assertNull(CpusetTransaction.find(after,W));
        assertNull(CpusetTransaction.find(after,global));
        assertEquals("1000",CpusetTransaction.find(after,schedutil).value("rate_limit_us"));
        assertTrue(after.loaded(HardwareSnapshot.Page.GOVERNOR));
        assertTrue(after.loaded(HardwareSnapshot.Page.ADVANCED));
        assertNotNull(CpusetTransaction.find(after,"/proc/sys/kernel"));
    }

    @Test public void globalWaltIsReadOnlyAndOnlyScannedAfterSwitch()throws IOException{
        Fake f=device();String global=ROOT+"/walt";
        f.dirs.put(global,new String[]{"boost"});
        f.nodes.put(global+"/boost","1");f.writable.add(global+"/boost");
        assertNull(CpusetTransaction.find(DirectGovernorDiscovery.scan(f,true),global));
        HardwareSnapshot.Device g=CpusetTransaction.find(DirectGovernorDiscovery.scanAfterSwitch(f),global);
        assertNotNull(g);assertEquals("1",g.value("boost"));
        assertFalse(g.fields.containsKey("boost_writable"));
    }

    @Test public void readsSchedutilScopesWithoutTouchingCpuOnlyDiscovery()throws IOException{
        Fake f=device();f.dirs.remove(W);
        String dir=P+"/schedutil";
        f.dirs.put(dir,new String[]{"rate_limit_us"});
        f.nodes.put(P+"/scaling_governor","schedutil");
        f.nodes.put(P+"/related_cpus","0 1");
        f.nodes.put(dir+"/rate_limit_us","1000");
        f.writable.add(dir+"/rate_limit_us");
        assertTrue(DirectGovernorDiscovery.scan(f,false).scheduling.isEmpty());
        HardwareSnapshot s=DirectGovernorDiscovery.scan(f,true);
        com.hydra.kernelmanager.hardware.SchedutilCatalog.Candidate c=
                com.hydra.kernelmanager.hardware.SchedutilCatalog.find(s,dir);
        assertNotNull(c);assertTrue(c.eligible);assertEquals("1000",c.rate);
        f.dirs.remove(dir);
        String shared=ROOT+"/schedutil";
        f.dirs.put(shared,new String[]{"rate_limit_us"});
        f.nodes.put(shared+"/rate_limit_us","2500");
        f.writable.add(shared+"/rate_limit_us");
        s=DirectGovernorDiscovery.scan(f,true);
        c=com.hydra.kernelmanager.hardware.SchedutilCatalog.find(s,shared);
        assertNotNull(c);assertTrue(c.eligible);assertEquals("2500",c.rate);
    }
    @Test public void discoversBoostMetadataWithoutLosingRegularCpuOnReadFailure()throws IOException{
        Fake f=device();
        f.nodes.put(P+"/scaling_boost_frequencies","3014400 3168000 3206400");
        f.nodes.put(P+"/boost","1");f.nodes.put(ROOT+"/boost","1");
        HardwareSnapshot.Device d=DirectGovernorDiscovery.scan(f,false).cpu.get(0);
        assertEquals("3014400 3168000 3206400",d.value("scaling_boost_frequencies"));
        assertEquals("1",d.value("boost"));assertEquals("1",d.value("global_boost"));
        f.unreadable.add(ROOT+"/boost");
        d=DirectGovernorDiscovery.scan(f,false).cpu.get(0);
        assertEquals("Unavailable",d.value("global_boost"));
        assertEquals("441600 614400 1286400",d.value("scaling_available_frequencies"));
    }


    @Test public void globalOnlyBoostDiscoveryKeepsMissingPolicySwitchExplicit()throws IOException{
        Fake f=device();
        f.nodes.put(ROOT+"/boost","1");f.writable.add(ROOT+"/boost");
        f.nodes.put(P+"/scaling_boost_frequencies","3206400");
        HardwareSnapshot s=DirectGovernorDiscovery.scan(f,true);
        HardwareSnapshot.Device policy=s.cpu.get(0);
        assertEquals("1",policy.value("global_boost"));
        assertEquals("yes",policy.value("global_boost_writable"));
        assertEquals("Absent",policy.value("boost"));
        assertEquals("no",policy.value("boost_writable"));
        assertEquals("3206400",policy.value("scaling_boost_frequencies"));
        f.unreadable.add(ROOT+"/boost");
        policy=DirectGovernorDiscovery.scan(f,true).cpu.get(0);
        assertEquals("Unavailable",policy.value("global_boost"));
        assertEquals("no",policy.value("global_boost_writable"));
    }

    @Test public void successfulEmptyBoostTableIsNotAnUnreadableNode()throws IOException{
        Fake f=device();f.nodes.put(P+"/scaling_boost_frequencies"," ");
        assertEquals("None",DirectGovernorDiscovery.scan(f,true).cpu.get(0).value("scaling_boost_frequencies"));
        f.unreadable.add(P+"/scaling_boost_frequencies");
        assertEquals("Unavailable",DirectGovernorDiscovery.scan(f,true).cpu.get(0).value("scaling_boost_frequencies"));
    }
}
