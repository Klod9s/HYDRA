// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.hydra.kernelmanager.profiles.ProfileEvidence.Source.*;

public class ProfileEvidenceTest {
    private final String key="/proc/sys/vm/swappiness";
    private final TuningProfile p=TuningProfile.create("Test","device",Map.of(key,"80"));
    @Test public void distinguishesChangedMissingAndVerified(){
        String log=ProfileEvidence.append("",1,ProfileEvidence.event(p,EXIT,k->"80"));
        log=ProfileEvidence.append(log,2,ProfileEvidence.event(p,EXIT,k->"90"));
        log=ProfileEvidence.append(log,3,ProfileEvidence.event(p,EXIT,k->null));
        log=ProfileEvidence.append(log,4,ProfileEvidence.event(p,CHECK,k->"60"));
        String description=ProfileEvidence.describe(log,p);
        assertTrue(description.contains("1 of 2"));
        assertTrue(description.contains("1 unavailable"));
        assertTrue(description.contains("1 different"));
        assertTrue(description.contains("1 possible override"));
        assertTrue(description.contains(key));
        assertTrue(description.contains("80 → 90"));
    }
    @Test public void historyFollowsSettingsAndDeviceAcrossRename(){
        String log=ProfileEvidence.append("",1,ProfileEvidence.event(p,AUTO,p.values::get));
        assertTrue(ProfileEvidence.describe(log,new TuningProfile(p.id,"Renamed",p.device,p.values)).contains("1/1"));
        assertFalse(ProfileEvidence.describe(log,new TuningProfile(p.id,p.name,"other",p.values)).contains("1/1"));
        assertFalse(ProfileEvidence.describe(log,new TuningProfile(p.id,p.name,p.device,Map.of(key,"90"))).contains("1/1"));
    }
    @Test public void profileLogGroupsRecentChecksAndOmitsStaleRevisions(){
        TuningProfile other=TuningProfile.create("Game","device",Map.of(key,"50"));
        TuningProfile edited=new TuningProfile(p.id,p.name,p.device,Map.of(key,"95"));
        String log=ProfileEvidence.append("",1,ProfileEvidence.event(p,EXIT,k->"90"));
        log=ProfileEvidence.append(log,2,ProfileEvidence.event(other,CHECK,k->null));
        log=ProfileEvidence.append(log,3,ProfileEvidence.event(other,MANUAL,k->"50"));
        String report=ProfileEvidence.report(log,List.of(p,other));
        assertTrue(report.startsWith("Game\n"));
        assertTrue(report.indexOf("Manual")<report.indexOf("Live check"));
        assertTrue(report.contains("1 unavailable"));
        assertTrue(report.contains("Test\n"));
        assertTrue(report.contains("1 possible override"));
        assertTrue(report.contains("80 → 90"));
        assertFalse(ProfileEvidence.report(log,List.of(edited,other)).contains("80 → 90"));
        assertTrue(ProfileEvidence.report(log,List.of(edited)).startsWith("No checks"));
    }

    @Test public void boundedLogRejectsMalformedEvents(){
        String log="",event=ProfileEvidence.event(p,MANUAL,k->"80");
        for(int i=0;i<110;i++)log=ProfileEvidence.append(log,i,event);
        assertEquals(96,log.split("\n").length);
        assertTrue(log.startsWith("109 "));
        for(String bad:new String[]{"garbage",event+"\n",event.replace("MANUAL","OTHER"),event+" extra"})
            assertEquals(log,ProfileEvidence.append(log,1,bad));
    }
}
