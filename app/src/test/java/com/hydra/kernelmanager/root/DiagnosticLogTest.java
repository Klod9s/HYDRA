// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import org.junit.Test;
import static org.junit.Assert.*;

public class DiagnosticLogTest {
    @Test public void boundedLogRetainsNewestEntriesAndClears(){
        DiagnosticLog log=new DiagnosticLog();
        log.add("oldest entry");
        for(int i=0;i<120;i++)log.add("event "+i);
        assertFalse(log.report().contains("oldest entry"));
        assertTrue(log.report().contains("event 119"));
        log.clear();
        assertEquals("No operations logged in this app session.",log.report());
    }
    @Test public void longBatchKeepsSummaryAndStopReason(){
        DiagnosticLog log=new DiagnosticLog();
        StringBuilder detail=new StringBuilder("Batch / STOPPED — 8/11 settings verified individually.\n");
        for(int i=0;i<100;i++)detail.append("Individual write verified.\n");
        detail.append("Not started: stale or incompatible setting.\nBatch total: 7200 ms.");
        log.add(detail.toString());
        String report=log.report();
        assertTrue(report.contains("Batch / STOPPED — 8/11"));
        assertTrue(report.contains("[truncated]"));
        assertTrue(report.contains("Not started: stale or incompatible setting."));
        assertTrue(report.endsWith("Batch total: 7200 ms."));
        assertTrue(report.length()<=DiagnosticLog.MAX_ENTRY_CHARS+10);
    }
    @Test public void largeReportsRemainBounded(){
        DiagnosticLog log=new DiagnosticLog();
        StringBuilder detail=new StringBuilder();
        for(int i=0;i<5000;i++)detail.append('x');
        for(int i=0;i<100;i++)log.add(detail.toString());
        assertTrue(log.report().length()<=DiagnosticLog.MAX_TOTAL_CHARS);
        assertTrue(log.report().contains("[truncated]"));
    }
}
