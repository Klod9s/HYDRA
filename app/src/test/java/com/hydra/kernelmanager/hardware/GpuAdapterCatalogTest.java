// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.hardware.GpuAdapterCatalog.*;

public class GpuAdapterCatalogTest {
    private static final String MALI="/sys/class/devfreq/13000000.mali";
    private static final String MALI_REAL="/sys/devices/platform/13000000.mali/devfreq/13000000.mali";
    private static final String KGSL_REAL="/sys/devices/platform/soc/kgsl-3d0/devfreq/kgsl-3d0";
    private static final String TABLE="264000000 400000000 800000000";
    private String row(String path,String key,String value){return "GPU\t"+path+"\t"+key+"\t"+value+"\n";}
    private String device(String path,String real,String driver,String min,String max,String table){
        return row(path,"interface","devfreq")+row(path,"canonical_path",real)+row(path,"driver",driver)
                +row(path,"min_freq",min)+row(path,"max_freq",max)+row(path,"available_frequencies",table)
                +row(path,"min_freq_writable","yes")+row(path,"max_freq_writable","yes");
    }
    private String valid(String path,String real,String driver){
        return device(path,real,driver,"264000000","800000000",TABLE);
    }
    private GpuAdapterCatalog catalog(String raw){return inspect(HardwareSnapshot.parse(raw));}
    @Test public void legacyKgslStillRecognizedWithoutNewMetadata(){
        GpuAdapterCatalog c=catalog(valid(KGSL,"Unavailable","Unavailable"));
        assertEquals(State.CANDIDATE,c.state);
        assertEquals(Adapter.KGSL,c.preferred.adapter);
        assertEquals(KGSL,c.preferred.path);
        assertEquals(800,c.preferred.toMhz(c.preferred.max),1e-9);
    }
    @Test public void standardMaliAndXclipseCandidatesRequireDriverEvidence(){
        GpuAdapterCatalog mali=catalog(valid(MALI,MALI_REAL,"mali"));
        assertEquals(State.CANDIDATE,mali.state);
        assertEquals(Adapter.STANDARD_DEVFREQ,mali.preferred.adapter);
        assertEquals(Unit.HZ,mali.preferred.unit);
        assertEquals(3,mali.preferred.steps.size());
        GpuAdapterCatalog xclipse=catalog(valid("/sys/class/devfreq/1c500000.gpu",
                "/sys/devices/platform/1c500000.gpu/devfreq/1c500000.gpu","sgpu"));
        assertEquals(State.CANDIDATE,xclipse.state);
        assertEquals(State.INCOMPLETE,catalog(valid(MALI,MALI_REAL,"Unavailable")).state);
        assertEquals(State.INCOMPLETE,catalog(valid(MALI,MALI_REAL,"unknown")).state);
    }
    @Test public void numberedDevfreqGpuEndpointsNeedNamedParentAndKnownDriver(){
        String path="/sys/class/devfreq/devfreq0";
        String real="/sys/devices/platform/13000000.mali/devfreq/devfreq0";
        GpuAdapterCatalog c=catalog(valid(path,real,"panfrost"));
        assertEquals(State.CANDIDATE,c.state);
        assertEquals(Adapter.STANDARD_DEVFREQ,c.preferred.adapter);
        assertNull(catalog(valid(path,real,"unknown")).preferred);
        assertNull(catalog(valid(path,"/sys/devices/platform/unknown/devfreq/devfreq0","panfrost")).preferred);
        assertNull(catalog(valid(path,"/sys/devices/platform/gpu-bus/devfreq/devfreq0","mali")).preferred);
        assertNull(catalog(valid(MALI,"/sys/devices/platform/gpu-bus/devfreq/mali","mali")).preferred);
        assertNull(catalog(valid(path,real,"panfrost")+row(path,"governor","gpubw_mon")).preferred);
    }
    @Test public void vendorReportsNeverAuthorizeOrBlockStandardGpu(){
        String proc=row("/proc/gpufreqv2","interface","mediatek_proc")
                +row("/proc/gpufreqv2","gpufreq_status_present","yes");
        GpuAdapterCatalog standalone=catalog(proc);
        assertEquals(State.UNAVAILABLE,standalone.state);
        assertNull(standalone.preferred);
        assertEquals(Adapter.UNKNOWN,standalone.candidates.get(0).adapter);
        assertEquals(MALI,catalog(proc+valid(MALI,MALI_REAL,"mali")).preferred.path);
        assertEquals(KGSL,catalog(proc+valid(KGSL,KGSL_REAL,"kgsl")).preferred.path);
        String scan=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.GPU)[0];
        assertTrue(scan.contains("/proc/gpufreqv2"));
        assertTrue(scan.contains("gpu_working_opp_table"));
        assertTrue(scan.contains("head -c 4096"));
        assertFalse(DiscoveryCommands.refreshBatches("GPU",null)[0].contains("/proc/gpufreq"));
    }
    @Test public void unrelatedDomainsDoNotBecomeGpuTargets(){
        String bus=valid("/sys/class/devfreq/gpu-bus","/sys/devices/platform/gpu-bus/devfreq/gpu-bus","mali");
        String memory=valid("/sys/class/devfreq/ddr","/sys/devices/platform/ddr/devfreq/ddr","ddr");
        assertEquals(State.UNAVAILABLE,catalog(bus+memory).state);
        GpuAdapterCatalog c=catalog(valid(MALI,MALI_REAL,"mali")+bus+memory);
        assertEquals(State.CANDIDATE,c.state);
        assertEquals(MALI,c.preferred.path);
        assertEquals(3,c.candidates.size());
    }
    @Test public void canonicalAliasesDeduplicateAndPreferExistingKgslKey(){
        String alias="/sys/class/devfreq/kgsl-3d0";
        GpuAdapterCatalog c=catalog(valid(alias,KGSL_REAL,"kgsl")+valid(KGSL,KGSL_REAL,"kgsl"));
        assertEquals(State.CANDIDATE,c.state);
        assertEquals(KGSL,c.preferred.path);
        String maliAlias="/sys/class/devfreq/mali0";
        assertEquals(State.CANDIDATE,catalog(valid(MALI,MALI_REAL,"mali")+valid(maliAlias,MALI_REAL,"mali")).state);
        assertEquals(State.AMBIGUOUS,catalog(valid(MALI,MALI_REAL,"mali")
                +device(maliAlias,MALI_REAL,"mali","264000000","400000000",TABLE)).state);
    }
    @Test public void separateGpuDomainsAreAmbiguous(){
        GpuAdapterCatalog c=catalog(valid(MALI,MALI_REAL,"mali")+valid(KGSL,KGSL_REAL,"kgsl"));
        assertEquals(State.AMBIGUOUS,c.state);
        assertNull(c.preferred);
        assertEquals(State.INCOMPLETE,catalog(valid(KGSL,KGSL_REAL,"kgsl")+valid(MALI,"Unavailable","mali")).state);
    }
    @Test public void malformedPathsDoNotQualify(){
        for(String path:new String[]{"/sys/class/devfreq/../gpu","/sys/class/devfreq/gpu;echo",
                "/sys/class/devfreq/gpu/extra","/tmp/gpu"}){
            assertNull(catalog(valid(path,MALI_REAL,"mali")).preferred);
        }
        assertNull(catalog(valid(MALI,"/sys/devices/platform/../mali/devfreq/mali","mali")).preferred);
        assertNull(catalog(valid(MALI,"/tmp/mali","mali")).preferred);
    }
    @Test public void malformedMissingOrUnconfirmedFrequencyUnitsAreWithheld(){
        for(String table:new String[]{"Unavailable","264000 400000 800000","264000000 garbage 800000000",
                "264000000 800000000 10000000001","400000000 800000000"}){
            GpuAdapterCatalog c=catalog(device(MALI,MALI_REAL,"mali","264000000","800000000",table));
            assertEquals(State.INCOMPLETE,c.state);assertNull(c.preferred);
            assertTrue(Double.isNaN(c.candidates.get(0).toMhz(800000000)));
        }
        assertNull(catalog(device(MALI,MALI_REAL,"mali","0","800000000",TABLE)).preferred);
        assertNull(catalog(device(MALI,MALI_REAL,"mali","800000000","264000000",TABLE)).preferred);
        assertNull(catalog(valid("/sys/class/devfreq/pvr","/sys/devices/platform/dfrgx/devfreq/pvr","pvr")).preferred);
    }
    @Test public void missingPageAndReadOnlyCapabilitiesAreExplicit(){
        assertEquals(State.UNAVAILABLE,inspect(HardwareSnapshot.empty()).state);
        GpuAdapterCatalog c=catalog(valid(MALI,MALI_REAL,"mali").replace("writable\tyes","writable\tno"));
        assertEquals(State.CANDIDATE,c.state);
        assertFalse(c.preferred.minWritable);
        assertFalse(c.preferred.maxWritable);
    }

    @Test public void boundedDiscoveryWithholdsPreferredCandidateWhenTruncated(){
        String raw=valid(MALI,MALI_REAL,"mali")+row(SCAN_STATUS_PATH,"scan_status","truncated");
        GpuAdapterCatalog c=catalog(raw);
        assertEquals(State.INCOMPLETE,c.state);
        assertNull(c.preferred);
        assertEquals(1,c.candidates.size());
        String diagnostics=HardwarePresentation.diagnostic(HardwareSnapshot.parse(raw));
        assertTrue(diagnostics.contains("[GPU ADAPTER CATALOG]"));
        assertTrue(diagnostics.contains("State: INCOMPLETE"));
        assertTrue(diagnostics.contains("Preferred candidate: None"));
        assertTrue(diagnostics.contains("Driver: mali"));
        assertTrue(diagnostics.contains("scan_status: truncated"));
    }
    @Test public void gpuBandwidthGovernorIsNotAGenericCoreCandidate(){
        String raw=valid(MALI,MALI_REAL,"mali")+row(MALI,"governor","gpubw_mon");
        GpuAdapterCatalog c=catalog(raw);
        assertEquals(State.UNAVAILABLE,c.state);
        assertNull(c.preferred);
    }
    @Test public void fullDiscoveryIncludesIdentityWhileLegacyRefreshStaysScoped(){
        String full=DiscoveryCommands.pageBatches(HardwareSnapshot.Page.GPU)[0];
        assertTrue(full.contains("canonical_path"));
        assertTrue(full.contains("device/driver"));
        assertTrue(full.contains("gpu_name"));
        assertTrue(full.contains("[gG][pP][uU]"));
        assertTrue(full.contains("[pP][vV][rR][sS][rR][vV][kK][mM]"));
        assertTrue(full.contains(DiscoveryCommands.GPU_SCAN_PATTERN));
        assertTrue(full.contains("scan_status truncated"));
        assertTrue(full.contains("ga_node}_writable"));
        String refresh=DiscoveryCommands.refreshBatches("GPU",null)[0];
        assertFalse(refresh.contains("gpu_identity"));
        assertFalse(refresh.contains("/sys/class/devfreq/*"));
        assertTrue(refresh.contains("/sys/class/kgsl/kgsl-3d0/devfreq"));
    }
    @Test public void diagnosticIncludesIdentityAndRejectionReason(){
        String raw=valid(MALI,MALI_REAL,"Unavailable");
        String report=HardwarePresentation.diagnostic(HardwareSnapshot.parse(raw));
        assertTrue(report.contains("State: INCOMPLETE"));
        assertTrue(report.contains("GPU driver or canonical endpoint identity is unconfirmed"));
        assertTrue(report.contains("Canonical path: "+MALI_REAL));
    }

    @Test public void realQualcommCanonicalPathAndDriverAreRecognized(){
        String real="/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/devfreq/3d00000.qcom,kgsl-3d0";
        String alias="/sys/class/devfreq/3d00000.qcom,kgsl-3d0";
        GpuAdapterCatalog c=catalog(valid(KGSL,real,"kgsl-3d")+valid(alias,real,"kgsl-3d"));
        assertEquals(State.CANDIDATE,c.state);
        assertEquals(KGSL,c.preferred.path);
        assertEquals(real,c.preferred.canonicalPath);
        assertEquals("kgsl-3d",c.preferred.driver);
        assertEquals(Adapter.KGSL,c.candidates.get(1).adapter);
        String bus="/sys/class/devfreq/kgsl-busmon";
        String busReal="/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl-busmon/devfreq/kgsl-busmon";
        c=catalog(valid(KGSL,real,"kgsl-3d")+valid(bus,busReal,"Unavailable")+row(bus,"governor","gpubw_mon"));
        assertEquals(State.CANDIDATE,c.state);
        assertEquals(busReal,c.candidates.get(1).canonicalPath);
        assertEquals(Adapter.UNKNOWN,c.candidates.get(1).adapter);
    }

    @Test public void auditGpuSuffixesRemainDistinctFromBusDomains(){
        String path="/sys/class/devfreq/mali-g78";
        String real="/sys/devices/platform/mali-g78/devfreq/mali-g78";
        assertEquals(State.CANDIDATE,catalog(valid(path,real,"mali")).state);
        assertNull(catalog(valid("/sys/class/devfreq/gpu-bus","/sys/devices/platform/gpu-bus/devfreq/gpu-bus","mali")).preferred);
    }
    @Test public void kgslRefreshRetainsCanonicalAliasIdentity(){
        String alias="/sys/class/devfreq/kgsl-3d0";
        HardwareSnapshot before=HardwareSnapshot.parse(valid(alias,KGSL_REAL,"kgsl")+valid(KGSL,KGSL_REAL,"kgsl"));
        HardwareSnapshot fresh=HardwareSnapshot.parse(valid(KGSL,KGSL_REAL,"kgsl")
                .replace(row(KGSL,"canonical_path",KGSL_REAL),"")
                .replace(row(KGSL,"driver","kgsl"),""));
        HardwareSnapshot merged=before.refreshed(fresh,"GPU",null);
        assertEquals(State.CANDIDATE,inspect(merged).state);
        assertEquals(KGSL,inspect(merged).preferred.path);
        assertEquals(State.CANDIDATE,inspect(before).state);
    }

    @Test public void tensorHintsAndMediaTekReportsCannotAuthorizeWrites(){
        String hint="/sys/devices/platform/1f000000.mali";
        String raw=row(hint,"interface","mali_hints")+row(hint,"hint_min_freq","649000")
                +row("/proc/gpufreqv2","interface","mediatek_proc")
                +row("/proc/gpufreqv2","gpu_signed_opp_table_present","yes");
        assertNull(catalog(raw).preferred);
        assertEquals(MALI,catalog(raw+valid(MALI,MALI_REAL,"mali")).preferred.path);
        assertTrue(DiscoveryCommands.GPU.contains("hint_min_freq"));
        assertFalse(standardProfileNode(hint+"/hint_min_freq"));
        assertFalse(standardProfileNode("/proc/gpufreqv2/gpu_signed_opp_table"));
    }
    @Test public void partialKgslDiscoveryNeverFallsThroughToGenericWrites(){
        String raw=valid(MALI,MALI_REAL,"mali")+row(MALI,"governor","performance")
                +row(MALI,"available_governors","performance powersave")
                +row("/sys/class/kgsl/kgsl-3d0","interface","kgsl");
        assertTrue(com.hydra.kernelmanager.root.StandardGpuTransaction.choices(HardwareSnapshot.parse(raw),
                com.hydra.kernelmanager.root.StandardGpuTransaction.Field.MAX).isEmpty());
    }

    @Test public void vendorLabelsDoNotBypassIdentityOrDomainChecks(){
        for(String[] pair:new String[][]{{"mali_kbase","Mali"},{"panthor","Mali"},{"sgpu","Samsung GPU"},
                {"exynos-amdgpu","Samsung GPU"},{"pvrsrvkm","PowerVR"},{"amdgpu","AMD GPU"}}){
            String path="/sys/class/devfreq/1234.gpu";
            String real="/sys/devices/platform/1234.gpu/devfreq/1234.gpu";
            assertEquals(pair[1],catalog(valid(path,real,pair[0])).preferred.family());
            assertNull(catalog(valid(path,real.replace("1234.gpu","gpu-bus"),pair[0])).preferred);
        }
        assertTrue(catalog(valid(MALI,MALI_REAL,"unknown")).restriction(MALI).contains("unconfirmed"));
    }
}
