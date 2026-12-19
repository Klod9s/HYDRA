// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.root.GpuLimitTransaction;
import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.advisor.SessionRecommendations.Objective.*;

public class RecordedCpuPlanTest {
    private static final String QUEUE="/sys/block/sda/queue/";
    private static final String ROOT="/sys/devices/system/cpu/cpufreq/policy";
    private static final SessionRecommendations.Identity LOCAL=new SessionRecommendations.Identity("Phone","Phone","build","kernel");
    // Policy, recorded min/max, current min/max, example supported lower step.
    private static final int[][] LIMITS={
            {0,364800,1075200,441600,2016000,998400},
            {2,480000,2438400,633600,3014400,2304000},
            {5,480000,1056000,480000,2803200,960000},
            {7,480000,2630400,633600,3168000,2496000}
    };
    private final Map<String,String> recorded=new LinkedHashMap<>(),live=new LinkedHashMap<>();
    private final StringBuilder fields=new StringBuilder();
    private final HardwareSnapshot hw;
    public RecordedCpuPlanTest(){
        String[] cores={"0 1","2 3 4","5 6","7"};
        int index=0;
        for(int[] p:LIMITS){
            String dir=ROOT+p[0],prefix="CPU\t"+dir+"\t";
            String group=cores[index++];
            fields.append(prefix+"related_cpus\t"+group+"\n"+prefix+"scaling_governor\twalt\n"
                    +prefix+"cpuinfo_min_freq\t"+p[1]+"\n"+prefix+"cpuinfo_max_freq\t"+p[4]+"\n"
                    +prefix+"scaling_min_freq\t"+p[3]+"\n"+prefix+"scaling_max_freq\t"+p[4]+"\n"
                    +prefix+"scaling_available_frequencies\t"+p[1]+" "+p[3]+" "+p[5]+" "+p[2]+" "+p[4]+"\n");
            recorded.put(dir+"/related_cpus",group);recorded.put(dir+"/scaling_governor","walt");
            recorded.put(dir+"/scaling_min_freq",""+p[1]);recorded.put(dir+"/scaling_max_freq",""+p[2]);
        }
        String io="IO\t/sys/block/sda/queue\t";
        fields.append(io+"scheduler\t[none] mq-deadline\n"+io+"scheduler_writable\tyes\n"
                +io+"read_ahead_kb\t512\n"+io+"read_ahead_kb_writable\tyes\n");
        recorded.put(QUEUE+"scheduler","[none] mq-deadline");
        recorded.put(QUEUE+"read_ahead_kb","2748");
        live.putAll(recorded);
        live.put(QUEUE+"read_ahead_kb","512");
        for(int[] p:LIMITS){
            live.put(ROOT+p[0]+"/scaling_min_freq",""+p[3]);live.put(ROOT+p[0]+"/scaling_max_freq",""+p[4]);
        }
        hw=HardwareSnapshot.parse(fields.toString());
    }
    private String rows(Map<String,String> values){
        StringBuilder out=new StringBuilder();
        values.forEach((k,v)->out.append(k).append('\t').append(v).append('\n'));
        return out.toString();
    }
    private KernelRecord record(){
        return new KernelRecord(rows(recorded)+"@elapsed\t0",rows(recorded)+"@elapsed\t300000",rows(live),300);
    }
    private SessionStatistics session(int heat,boolean pressure)throws Exception{
        return session(heat,pressure,-1);
    }
    private SessionStatistics session(int heat,boolean pressure,int busyCore)throws Exception{
        return session(heat,pressure,busyCore,false);
    }
    private SessionStatistics session(int heat,boolean pressure,int busyCore,boolean gpu)throws Exception{
        StringBuilder csv=new StringBuilder("SESSION INFO\nDevice,Phone\nMeta Build fingerprint,build\nMeta Kernel,kernel\n")
                .append("Meta HYDRA recording,").append(UUID.randomUUID()).append("\nPERFORMANCE READINGS\n")
                .append("Time,Time (ms),App,FPS,FPS Source,Access Mode,Thermal Status,GPU Load (%)");
        if(gpu)csv.append(",GPU Frequency (MHz)");
        for(int c=0;c<8;c++)csv.append(",CPU "+c+" (%),CPU "+c+" Frequency (MHz)");
        for(int i=0;i<=300;i++){
            boolean slow=pressure&&i>=150;
            csv.append("\n"+i+","+i*1000+",game,"+(slow?75:120)+",SF Counter,ROOT,"+heat+",45");
            if(gpu)csv.append(i==120?",510":",400");
            for(int c=0;c<8;c++)csv.append(","+(c==busyCore||slow&&c==7?98:25)+","+LIMITS[c<2?0:c<5?1:c<7?2:3][2]/1000.0);
        }
        return SessionStatistics.read(new ByteArrayInputStream(csv.toString().getBytes(StandardCharsets.UTF_8)));
    }
    private RecordedCpuPlan assess(SessionStatistics s,KernelRecord r){
        return RecordedCpuPlan.assess(s,LOCAL,r,BALANCED,hw,false,null,null);
    }
    @Test public void restoredProfileGetsFourRecordedRecommendationsAndNoDirectWrites()throws Exception{
        SessionStatistics s=session(0,false);
        KernelRecord r=record();
        assertEquals(8,r.changes.size());
        AdvisorPlan normal=new AdvisorPlan(s,LOCAL,r,BALANCED,hw);
        assertTrue(normal.items.isEmpty());
        RecordedCpuPlan plan=assess(s,r);
        assertEquals(4,plan.items.size());
        Map<String,String> values=new LinkedHashMap<>();
        for(int i=0;i<4;i++){
            AdvisorPlan.Item item=plan.items.get(i);
            assertEquals(""+LIMITS[i][2],item.before);
            assertEquals(""+LIMITS[i][5],item.after);
            values.put(item.key,item.before);
            values.put(ROOT+LIMITS[i][0]+"/scaling_min_freq",""+LIMITS[i][1]);
        }
        assertThrows(IllegalArgumentException.class,()->normal.applyChanges(plan.items,"phone",hw));
        TuningProfile profile=TuningProfile.create("Game","phone",values);
        TuningProfile updated=assess(s,r).update(plan,plan.items,profile,"phone",hw);
        for(AdvisorPlan.Item item:plan.items)assertEquals(item.after,updated.values.get(item.key));
        assertEquals("3168000",hw.cpu.get(3).value("scaling_max_freq"));
        values.put(ROOT+"0/scaling_max_freq","2016000");
        assertFalse(plan.matches(TuningProfile.create("Other","phone",values)));
        assertThrows(IllegalArgumentException.class,()->plan.update(plan,plan.items,profile,"phone",
                hw.withLiveFields(Collections.singletonMap(ROOT+"7/scaling_max_freq","3014400"))));
    }
    @Test public void changedBoundaryMissingCoreOrUnsupportedCapNeverGetsReplayed()throws Exception{
        SessionStatistics s=session(0,false);
        String path=ROOT+"7/scaling_max_freq";
        for(String stop:Arrays.asList(rows(recorded).replace(path+"\t2630400",path+"\t2496000"),
                rows(recorded).replace(ROOT+"7/related_cpus\t7\n",""))){
            KernelRecord r=new KernelRecord(rows(recorded)+"@elapsed\t0",stop+"@elapsed\t300000",rows(live),300);
            assertTrue(assess(s,r).items.stream().noneMatch(item->item.key.equals(path)));
        }
        recorded.put(path,"2670000");
        assertTrue(assess(s,record()).items.stream().noneMatch(item->item.key.equals(path)));
        live.putAll(recorded);
        assertNull(assess(s,record()));
    }
    @Test public void thermalAndPerformanceBudgetsUseRecordedLimit()throws Exception{
        RecordedCpuPlan plan=RecordedCpuPlan.assess(session(3,false),LOCAL,record(),BALANCED,hw,true,null,null);
        assertEquals(4,plan.items.size());
        for(AdvisorPlan.Item item:plan.items)assertTrue(item.limit.requested>=.90*item.limit.expected);
        assertTrue(RecordedCpuPlan.assess(session(4,false),LOCAL,record(),BALANCED,hw,true,null,null).items.isEmpty());
        // Next listed step from 2630400 to 3168000 exceeds 15%.
        assertTrue(RecordedCpuPlan.assess(session(0,true),LOCAL,record(),PERFORMANCE,hw,false,null,null).items.isEmpty());
    }
    @Test public void everyBatchMemberAndComparisonMustSupportTheStep()throws Exception{
        SessionStatistics a=session(0,false),b=session(0,false);
        KernelRecord r=record();
        BatchAnalysis batch=new BatchAnalysis(Arrays.asList(a,b),Arrays.asList(r,r),Arrays.asList("A","B"));
        assertEquals(4,RecordedCpuPlan.assess(a,LOCAL,r,BALANCED,hw,false,batch,null).items.size());
        TrialHistory h=new TrialHistory();
        TrialHistory.Run first=new TrialHistory.Run(a,r,1000),second=new TrialHistory.Run(b,r,1000);
        h.add(first);h.add(second);
        ComparisonAnalysis c=new ComparisonAnalysis(first,second,h,false);
        assertEquals(1,RecordedCpuPlan.assess(b,LOCAL,r,BALANCED,hw,false,null,c).items.size());
    }

    @Test public void savedGameRetainsStorageAndOnlyUpdatesSelectedPolicy()throws Exception{
        SessionStatistics a=session(0,false),b=session(0,false);
        KernelRecord r=record();
        Map<String,String> values=new LinkedHashMap<>();
        for(String key:r.changes)values.put(key,recorded.get(key));
        values.put(QUEUE+"scheduler","none");
        TuningProfile profile=TuningProfile.create("Game","phone",values);
        TrialHistory h=new TrialHistory();
        TrialHistory.Run first=new TrialHistory.Run(a,r,1000),second=new TrialHistory.Run(b,r,1000);
        h.add(first);h.add(second);
        ComparisonAnalysis c=new ComparisonAnalysis(first,second,h,false);
        RecordedCpuPlan followup=RecordedCpuPlan.assess(b,LOCAL,r,BALANCED,hw,false,null,c);
        assertFalse(c.matchesLive(r));
        BatchAnalysis batch=new BatchAnalysis(Arrays.asList(a,b),Arrays.asList(r,r),Arrays.asList("A","B"));
        RecordedCpuPlan multi=RecordedCpuPlan.assess(a,LOCAL,r,BALANCED,hw,false,batch,null);
        for(RecordedCpuPlan plan:Arrays.asList(assess(b,r),followup,multi)){
            AdvisorPlan.Item item=plan.items.get(0);
            TuningProfile updated=plan.update(plan,Collections.singletonList(item),profile,"phone",hw);
            Map<String,String> expected=new LinkedHashMap<>(values);
            expected.put(item.key,item.after);
            assertEquals(expected,updated.values);
            assertEquals(profile.id,updated.id);
        }
        values.remove(QUEUE+"read_ahead_kb");
        assertFalse(followup.matches(TuningProfile.create("Incomplete","phone",values)));
        live.put("/dev/cpuset/top-app/cpus","0-5");
        assertNull(RecordedCpuPlan.assess(b,LOCAL,record(),BALANCED,hw,false,null,c));
    }

    @Test public void oneBusyRecordingProtectsPolicyAndMismatchedBoundsBlockBatch()throws Exception{
        SessionStatistics a=session(0,false),b=session(0,true);
        KernelRecord first=record();
        BatchAnalysis batch=new BatchAnalysis(Arrays.asList(a,b),Arrays.asList(first,first),Arrays.asList("A","B"));
        RecordedCpuPlan plan=RecordedCpuPlan.assess(a,LOCAL,first,BALANCED,hw,false,batch,null);
        assertNotNull(plan);
        assertTrue(plan.items.stream().noneMatch(i->i.key.equals(ROOT+"7/scaling_max_freq")));
        recorded.put(ROOT+"7/scaling_max_freq","2496000");
        BatchAnalysis other=new BatchAnalysis(batch.sessions,Arrays.asList(first,record()),batch.names);
        assertNull(RecordedCpuPlan.assess(a,LOCAL,first,BALANCED,hw,false,other,null));
    }

    @Test public void busySiblingAndGovernorDriftBlockOnlyTheirPolicies()throws Exception{
        SessionStatistics s=session(0,false);
        String key=ROOT+"2/scaling_governor";
        live.put(key,"powersave");
        RecordedCpuPlan plan=assess(s,record());
        assertEquals(3,plan.items.size());
        assertTrue(plan.items.stream().noneMatch(i->i.key.startsWith(ROOT+"2/")));
        live.put(key,"walt");
        SessionStatistics busy=session(0,false,6);
        assertTrue(assess(busy,record()).items.stream().noneMatch(i->i.key.startsWith(ROOT+"5/")));
    }

    @Test public void recordedCpuAndIndependentGpuShareOnePlanButOnlyGpuAppliesLive()throws Exception{
        String gpu=GpuLimitTransaction.PATH,key=gpu+"/max_freq",prefix="GPU\t"+gpu+"\t";
        HardwareSnapshot hardware=HardwareSnapshot.parse(fields.toString(),prefix+"min_freq\t400000000\n"
                +prefix+"max_freq\t937000000\n"+prefix+"max_freq_writable\tyes\n"
                +prefix+"available_frequencies\t400000000 510000000 700000000 880000000 937000000\n"
                +"GPU\t/sys/class/kgsl/kgsl-3d0\tmax_gpuclk\t937000000\n");
        recorded.put(key,"937000000");live.put(key,"937000000");
        SessionStatistics s=session(0,false,-1,true);
        KernelRecord r=record();
        RecordedCpuPlan plan=RecordedCpuPlan.assess(s,LOCAL,r,BATTERY,hardware,false,null,null);
        assertEquals(5,plan.items.size());
        AdvisorPlan.Item gpuItem=plan.items.stream().filter(i->i.key.equals(key)).findFirst().get();
        assertTrue(gpuItem.optionalGpuCap());
        assertEquals("510000000",gpuItem.after);
        assertTrue(plan.needsRecordedSettings(plan.items));
        List<AdvisorPlan.Item> gpuOnly=Collections.singletonList(gpuItem);
        assertFalse(plan.needsRecordedSettings(gpuOnly));
        AdvisorPlan actual=new AdvisorPlan(s,LOCAL,r,BATTERY,hardware);
        assertEquals(1,actual.applyChanges(gpuOnly,"phone",hardware).size());
        assertThrows(IllegalArgumentException.class,()->actual.applyChanges(plan.items,"phone",hardware));
        TuningProfile base=plan.baseline("Game","phone");
        TuningProfile result=plan.update(plan,plan.items,base,"phone",hardware);
        assertEquals("510000000",result.values.get(key));
        assertEquals(3,plan.retainedSettings(plan.items).size());
        assertEquals(8,result.values.size());
        assertEquals("364800",result.values.get(ROOT+"0/scaling_min_freq"));
        for(AdvisorPlan.Item item:plan.items)assertEquals(item.after,result.values.get(item.key));
        assertFalse(result.values.containsKey(QUEUE+"read_ahead_kb"));
        TuningProfile updated=plan.update(plan,gpuOnly,base,"phone",hardware);
        assertEquals("510000000",updated.values.get(key));
        assertTrue(updated.values.entrySet().containsAll(base.values.entrySet()));
        RecordedCpuPlan hot=RecordedCpuPlan.assess(session(3,false,-1,true),LOCAL,r,BATTERY,hardware,true,null,null);
        assertTrue(hot.items.stream().noneMatch(i->i.key.equals(key)));
        live.put(key,"700000000");
        assertTrue(RecordedCpuPlan.assess(s,LOCAL,record(),BATTERY,hardware,false,null,null)
                .items.stream().noneMatch(i->i.key.equals(key)));
    }
}
