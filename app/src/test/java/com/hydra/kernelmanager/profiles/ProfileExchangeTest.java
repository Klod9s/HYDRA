// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProfileExchangeTest {
    private static final String A="/proc/sys/vm/swappiness";
    private static final String B="/dev/cpuset/restricted/cpus";
    private static final String C="/proc/sys/vm/dirty_ratio";

    @Test public void exportRoundTripImportCreatesIndependentId() throws Exception {
        TuningProfile source=TuningProfile.create("Gaming","onyx | 6.6",Collections.singletonMap(A,"100"));
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        ProfileExchange.write(out,source);
        TuningProfile read=ProfileExchange.read(new ByteArrayInputStream(out.toByteArray()));
        assertEquals(source.encode(),read.encode());
        TuningProfile copy=ProfileExchange.copyForImport(read,"Imported Gaming");
        assertNotEquals(source.id,copy.id);
        assertEquals(source.device,copy.device);
        assertEquals(source.values,copy.values);
        assertEquals("Imported Gaming",copy.name);
    }

    @Test public void rejectsOversizedAndInvalidDocuments() throws Exception {
        try {
            ProfileExchange.read(new ByteArrayInputStream(new byte[TuningProfile.MAX_ENCODED+1]));
            fail("Oversized document accepted");
        } catch(IOException expected) {}
        for (byte[] data:new byte[][]{
                new byte[]{(byte)0xff},
                "echo 100 > /proc/sys/vm/swappiness".getBytes(StandardCharsets.UTF_8),
                TuningProfile.create("P","onyx",Collections.singletonMap(A,"100"))
                        .encodeStored().getBytes(StandardCharsets.UTF_8)}) {
            try {
                ProfileExchange.read(new ByteArrayInputStream(data));
                fail("Invalid document accepted");
            } catch(IOException | IllegalArgumentException expected) {}
        }
    }

    @Test public void comparisonDistinguishesUnsetFromEqual() {
        Map<String,String> l=new LinkedHashMap<>(),r=new LinkedHashMap<>();
        l.put(A,"100"); l.put(B,"7");
        r.put(A,"100"); r.put(C,"20");
        List<ProfileExchange.Difference> diff=ProfileExchange.compare(
                TuningProfile.create("Left","onyx",l),TuningProfile.create("Right","onyx",r));
        assertEquals(3,diff.size());
        Map<String,ProfileExchange.Difference> rows=new HashMap<>();
        for(ProfileExchange.Difference row:diff) rows.put(row.key,row);
        assertTrue(rows.get(A).same());
        assertEquals("7",rows.get(B).left);
        assertNull(rows.get(B).right);
        assertNull(rows.get(C).left);
        assertEquals("20",rows.get(C).right);
    }

    @Test public void multiSelectReplacesOnlyChosenProfileMembership() {
        String a=UUID.randomUUID().toString(), b=UUID.randomUUID().toString();
        Map<String,String> before=new LinkedHashMap<>();
        before.put("com.example.old",a);
        before.put("com.example.keep",a);
        before.put("com.example.move",b);
        before.put("com.example.other",b);
        Map<String,String> next=AppAssignments.membership(before,a,
                new HashSet<>(Arrays.asList("com.example.keep","com.example.move","com.example.new")));
        assertFalse(next.containsKey("com.example.old"));
        assertEquals(a,next.get("com.example.keep"));
        assertEquals(a,next.get("com.example.move"));
        assertEquals(a,next.get("com.example.new"));
        assertEquals(b,next.get("com.example.other"));
        assertEquals(b,before.get("com.example.move"));
        Map<String,String> cleared=AppAssignments.membership(next,a,Collections.emptySet());
        assertEquals(Collections.singletonMap("com.example.other",b),cleared);
    }

    @Test public void multiSelectRejectsInvalidPackagesAndOverLimit() {
        String a=UUID.randomUUID().toString(),b=UUID.randomUUID().toString();
        Map<String,String> before=new HashMap<>();
        for (int i=0;i<AppAssignments.MAX_ASSIGNMENTS;i++) before.put("com.example.app"+i,b);
        try {
            AppAssignments.membership(before,a,Collections.singleton("com.example.new"));
            fail("Accepted excess assignments");
        } catch(IllegalArgumentException expected) {}
        try {
            AppAssignments.membership(Collections.emptyMap(),a,Collections.singleton("com.example;id"));
            fail("Accepted invalid package");
        } catch(IllegalArgumentException expected) {}
        assertEquals(AppAssignments.MAX_ASSIGNMENTS,before.size());
    }

    @Test public void assignmentsAcceptPackagesAndProfileIdsNotCommands() {
        assertTrue(AppAssignments.validPackage("com.example.game"));
        assertFalse(AppAssignments.validPackage("com.example.game;id"));
        assertFalse(AppAssignments.validPackage("com/example/game"));
        assertFalse(AppAssignments.validPackage("com..game"));
        assertTrue(AppAssignments.validId(UUID.randomUUID().toString()));
        assertFalse(AppAssignments.validId("../profile"));
    }
}
