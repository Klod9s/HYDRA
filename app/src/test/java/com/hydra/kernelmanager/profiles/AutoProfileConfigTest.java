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
        AutoProfileConfig.read(new BufferedReader(new StringReader("")),"CONFIG 33 0","device");
    }
    @Test(expected=IOException.class) public void rejectsTruncatedConfig() throws IOException {
        AutoProfileConfig.read(new BufferedReader(new StringReader("")),"CONFIG 1 0","device");
    }
}
