package com.hydra.kernelmanager.profiles;

import org.junit.Test;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;

public class AutoProfileConfigTest {
    @Test public void roundTrip() throws IOException {
        TuningProfile p=TuningProfile.create("Browser","device",Collections.singletonMap("/proc/sys/vm/swappiness","151"));
        AutoProfileConfig config=new AutoProfileConfig(Collections.singletonList(p),Collections.singletonMap("com.brave.browser",p.id),"device");
        StringWriter raw=new StringWriter();
        config.write(new BufferedWriter(raw));
        assertFalse(raw.toString().contains("\r"));
        BufferedReader in=new BufferedReader(new StringReader(raw.toString()));
        AutoProfileConfig decoded=AutoProfileConfig.read(in,AutoProfileConfig.line(in),"device");
        assertEquals(config.assignments,decoded.assignments);
        assertEquals(p.encode(),decoded.profiles.get(0).encode());
    }
    @Test public void acceptsCrLfTransport() throws IOException {
        TuningProfile p=TuningProfile.create("Browser","device",Collections.singletonMap("/proc/sys/vm/swappiness","151"));
        AutoProfileConfig config=new AutoProfileConfig(Collections.singletonList(p),Collections.singletonMap("com.brave.browser",p.id),"device");
        StringWriter raw=new StringWriter();
        config.write(new BufferedWriter(raw));
        BufferedReader in=new BufferedReader(new StringReader(raw.toString().replace("\n","\r\n")));
        AutoProfileConfig decoded=AutoProfileConfig.read(in,AutoProfileConfig.line(in),"device");
        assertEquals(config.assignments,decoded.assignments);
        assertEquals(p.encode(),decoded.profiles.get(0).encode());
    }
    @Test(expected=IOException.class) public void rejectsMalformedCounts() throws IOException {
        AutoProfileConfig.read(new BufferedReader(new StringReader("")),"CONFIG 1 x","device");
    }
    @Test(expected=IOException.class) public void rejectsTooManyProfiles() throws IOException {
        AutoProfileConfig.read(new BufferedReader(new StringReader("")),"CONFIG "+(TuningProfile.MAX_PROFILES+1)+" 0","device");
    }
    @Test(expected=IOException.class) public void rejectsTruncatedConfig() throws IOException {
        AutoProfileConfig.read(new BufferedReader(new StringReader("")),"CONFIG 1 0","device");
    }

    @Test public void expandedConfigurationAndAutomaticBaselineRoundTrip()throws IOException{
        Map<String,String> values=new LinkedHashMap<>();
        for(int i=0;i<TuningProfile.MAX_SETTINGS;i++)
            values.put("/sys/devices/system/cpu/cpufreq/policy"+i+"/scaling_max_freq","2000000");
        List<TuningProfile> profiles=new ArrayList<>();
        for(int i=0;i<TuningProfile.MAX_PROFILES;i++)profiles.add(TuningProfile.create("Profile "+i,"device",values));
        Map<String,String> links=Collections.singletonMap("com.example.game",profiles.get(0).id);
        AutoProfileConfig config=new AutoProfileConfig(profiles,links,"device");
        StringWriter output=new StringWriter();config.write(new BufferedWriter(output));
        BufferedReader input=new BufferedReader(new StringReader(output.toString()));
        AutoProfileConfig decoded=AutoProfileConfig.read(input,AutoProfileConfig.line(input),"device");
        assertEquals(128,decoded.profiles.size());
        assertEquals(256,AutoProfilePlan.assignedKeys(decoded.profiles,links,"device").size());
        assertEquals(values,AutoProfilePlan.fromBaseline(decoded.profiles,links,"device","com.hydra.kernelmanager",values).fallback.values);
    }
    @Test public void helperShutdownSendsEofEvenWhenSignallingIsDenied(){
        StringBuilder closed=new StringBuilder();
        Process child=new Process(){
            public OutputStream getOutputStream(){return new ByteArrayOutputStream(){
                @Override public void close(){closed.append("stdin ");}};}
            public InputStream getInputStream(){return new ByteArrayInputStream(new byte[0]){
                @Override public void close(){closed.append("stdout ");}};}
            public InputStream getErrorStream(){return new ByteArrayInputStream(new byte[0]){
                @Override public void close(){closed.append("stderr");}};}
            public void destroy(){closed.append("signal ");throw new SecurityException();}
            public int waitFor(){throw new AssertionError();}
            public int exitValue(){throw new AssertionError();}
        };
        AutoProfileService.closeChild(child);
        assertEquals("stdin signal stdout stderr",closed.toString());
    }
}
