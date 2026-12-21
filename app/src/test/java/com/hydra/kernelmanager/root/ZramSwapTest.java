// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class ZramSwapTest {
    private static final String PATH="/sys/block/zram0";
    private static final ZramSwap.Target ON=new ZramSwap.Target(PATH,1024,"lz4");
    private static final ZramSwap.Target OFF=new ZramSwap.Target(PATH,0,"");

    private static final class Device implements ZramSwap.Io {
        boolean active,deny,drift,busy;
        long mib;
        String available="3000000 kB",algorithm="lzo",fail="",ignore="",other="";
        int reads;
        List<String> steps=new ArrayList<>();
        Device(boolean enabled){active=enabled;mib=enabled?2048:0;}
        public HardwareSnapshot read(){
            if (++reads==2 && drift) algorithm="lz4";
            String row=active?"/dev/block/zram0 partition 1048572 524288 100":"";
            int count=1;
            String swaps="MEM\t/proc/swaps\trow_0\tFilename Type Size Used Priority\n";
            for(String r:new String[]{other,row})if(!r.isEmpty())
                swaps+="MEM\t/proc/swaps\trow_"+(count++)+"\t"+r+"\n";
            return HardwareSnapshot.parse(swaps+"MEM\t/proc/swaps\trow_count\t"+count+"\n"+
                    "MEM\t/proc/swaps\tcomplete\tyes\nMEM\t/proc/meminfo\tMemTotal\t4194304 kB\n"+
                    "MEM\t/proc/meminfo\tMemAvailable\t"+available+"\n"+
                    "MEM\t"+PATH+"\tinitstate\t"+(mib>0?1:0)+"\n"+
                    "MEM\t"+PATH+"\tmm_stat\t"+(busy?"123 45 67":"0 0 0")+"\n"+
                    "MEM\t"+PATH+"\tdisksize\t"+mib*ZramTransaction.MIB+"\n"+
                    "MEM\t"+PATH+"\tcomp_algorithm\t"+(algorithm.equals("lzo")?"[lzo] lz4":"lzo [lz4]")+"\n");
        }
        public boolean command(String cmd,boolean slow) throws IOException {
            assertTrue(cmd.contains("p="+PATH+";"));
            assertTrue(cmd.contains("b=/dev/block/zram0;"));
            assertTrue(cmd.contains("backing_dev") && cmd.contains("mountinfo") && cmd.contains("stat -L -c"));
            assertFalse(cmd.contains("swapoff -a"));
            if(cmd.endsWith("&& true)"))return !deny;
            String step=cmd.contains("/system/bin/swapoff ")? "stop":
                    cmd.contains("echo 1 >")?"reset":cmd.contains("echo 'lz4'")?"algorithm":
                    cmd.contains("echo 1073741824 >")?"size":cmd.contains("/system/bin/mkswap ")? "format":
                    cmd.contains("/system/bin/swapon")?"start":"header";
            assertEquals(step.equals("stop"),slow);
            if(step.equals("start") && steps.contains("stop"))assertTrue(cmd.contains("swapon -p 100"));
            steps.add(step);
            if(fail.equals(step))throw new IOException("Lost reply");
            if(ignore.equals(step))return !step.equals("header") && !step.equals("format");
            switch(step){
                case "stop":active=false;break;
                case "reset":assertFalse(active);mib=0;algorithm="lzo";break;
                case "algorithm":assertEquals(0,mib);algorithm="lz4";break;
                case "size":mib=1024;break;
                case "format":assertFalse(active);assertEquals(1024,mib);break;
                case "header":assertTrue(cmd.contains("SWAPSPACE2"));break;
                case "start":active=true;break;
                default:fail("Unexpected command");
            }
            return true;
        }
        ZramSwap.Result apply(ZramSwap.Target target){return ZramSwap.run(this,null,target,()->true);}
    }
    @Test public void disableVerifiesStopThenReset(){
        Device d=new Device(true);
        assertTrue(d.apply(OFF).success);
        assertEquals(List.of("stop","reset"),d.steps);
        assertEquals(0,ZramSwap.capture(d.read(),PATH).mib);
        assertTrue(d.apply(OFF).success);
        assertEquals(2,d.steps.size());
    }
    @Test public void enableAndReconfigureWithPriority(){
        Device d=new Device(false);
        assertTrue(d.apply(ON).success);
        assertEquals(List.of("algorithm","size","format","header","start"),d.steps);
        assertTrue(d.apply(ON).success);
        assertEquals(5,d.steps.size());
        Device active=new Device(true);
        active.other="/dev/block/zram1 partition 524284 0 1";
        assertTrue(active.apply(ON).success);
        assertEquals(List.of("stop","reset","algorithm","size","format","header","start"),active.steps);
        assertEquals("lz4",ZramSwap.capture(active.read(),PATH).algorithm);
    }
    @Test public void missingOrLowAvailableRamStopsBeforeSwapoff(){
        for(String value:new String[]{"Unavailable","300000 kB","700000 kB","7000000 kB"}){
            Device d=new Device(true);d.available=value;
            assertFalse(d.apply(OFF).success);
            assertTrue(d.steps.isEmpty());
        }
        assertTrue(ZramSwap.enough(1048576,524288,262144));
        assertFalse(ZramSwap.enough(1048576,524287,262144));
    }
    @Test public void noDestructiveFallbackOnFailure(){
        List<String> order=List.of("stop","reset","algorithm","size","format","header","start");
        for(String step:order)for(boolean lost:new boolean[]{false,true}){
            Device d=new Device(true);
            if(lost)d.fail=step;else d.ignore=step;
            ZramSwap.Result result=d.apply(ON);
            assertFalse(result.success);
            assertTrue(result.attempted);
            assertEquals(order.subList(0,order.indexOf(step)+1),d.steps);
        }
    }
    @Test public void revokedBootConsentStopsNextCommand(){
        Device d=new Device(true);
        assertFalse(ZramSwap.run(d,null,ON,()->d.steps.isEmpty()).success);
        assertEquals(List.of("stop"),d.steps);
    }
    @Test public void unsupportedAndAmbiguousDevicesStayUntouched(){
        Device d=new Device(true);
        d.deny=true;
        assertFalse(d.apply(ON).success);
        d.deny=false;
        assertFalse(d.apply(new ZramSwap.Target(PATH,8192,"lz4")).success);
        assertFalse(d.apply(new ZramSwap.Target(PATH,1024,"zstd")).success);
        d.other="/dev/block/dm-1 partition 100 0 1";
        assertFalse(d.apply(OFF).success);
        d.other="";
        d.active=false;
        assertFalse(d.apply(ON).success);
        d.busy=true;
        assertFalse(ZramSwap.run(d,d.read(),ON,()->true).success);
        assertTrue(d.steps.isEmpty());
    }
    @Test public void staleAndChangedSnapshotsBlockWrites(){
        Device d=new Device(true);
        HardwareSnapshot stale=d.read();
        d.algorithm="lz4";
        assertFalse(ZramSwap.run(d,stale,OFF,()->true).success);
        d.algorithm="lzo";d.reads=0;d.drift=true;
        assertFalse(d.apply(OFF).success);
        assertTrue(d.steps.isEmpty());
    }
    @Test public void manualEmptyInitializationCanBeCompletedButBootSkipsIt(){
        Device d=new Device(false);
        d.mib=2048;
        assertFalse(d.apply(ON).success);
        assertTrue(d.steps.isEmpty());
        assertTrue(ZramSwap.run(d,d.read(),ON,()->true).success);
        assertEquals(List.of("reset","algorithm","size","format","header","start"),d.steps);
        assertEquals(1024,ZramSwap.capture(d.read(),PATH).mib);
    }
    @Test public void sizesRespectRamAndKeepNonstandardCurrentSize(){
        Device d=new Device(true);
        d.mib=1792;
        HardwareSnapshot snapshot=d.read();
        HardwareSnapshot.Device device=snapshot.memory.get(2);
        assertTrue(ZramSwap.sizes(snapshot,device).contains(1792L));
        assertFalse(ZramSwap.sizes(snapshot,device).contains(8192L));
        assertEquals(List.of("lzo","lz4"),ZramSwap.algorithms(device));
    }
    @Test public void invalidTargetsCannotBuildCommands(){
        for(String path:new String[]{PATH+"/../sda","/dev/block/zram0","/sys/block/zram1;id"}){
            try {new ZramSwap.Target(path,0,"");fail(path);} catch(IllegalArgumentException expected){}
        }
        try {new ZramSwap.Target(PATH,1024,"lz4';id");fail("algorithm");} catch(IllegalArgumentException expected){}
    }
}
