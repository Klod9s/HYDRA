// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.advisor.OnyxSessionSource.Entry;
import com.hydra.kernelmanager.advisor.SessionHistory.Filter;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class SessionHistoryTest {
    private Entry entry(String id,String group){return new Entry(id,1,2,"label",group);}
    private Set<String> expanded(String... names){
        Set<String> result=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Collections.addAll(result,names);
        return result;
    }
    @Test public void emptyHistoryStillOffersLocalImports(){
        SessionHistory history=new SessionHistory(Collections.emptyList());
        assertEquals(3,history.filters.size());
        assertSame(Filter.ALL,history.filters.get(0));
        assertEquals("Ungrouped",history.filters.get(1).title());
        assertSame(Filter.IMPORTED,history.filters.get(2));
        assertEquals(3,history.count(Filter.IMPORTED,3));
        assertEquals(3,history.count(Filter.ALL,3));
        assertTrue(history.rows(Filter.ALL,expanded("")).isEmpty());
    }
    @Test public void olderProvidersHaveFlatHistoryAndUngroupedFilter(){
        Entry first=new Entry("one",1,2),second=new Entry("two",1,2,"name");
        SessionHistory history=new SessionHistory(Arrays.asList(first,second));
        for(Filter f:Arrays.asList(Filter.ALL,Filter.onyx(""))){
            List<SessionHistory.Row> rows=history.rows(f,expanded());
            assertEquals(2,rows.size());
            assertSame(first,rows.get(0).entry);
            assertSame(second,rows.get(1).entry);
        }
    }
    @Test public void caseInsensitiveGroupsKeepRecordingOrderAndUngroupedLast(){
        Entry a=entry("a","MLBB"),b=entry("b",""),c=entry("c","mlbb"),d=entry("d","Arcade");
        SessionHistory history=new SessionHistory(Arrays.asList(a,b,c,d));
        List<SessionHistory.Row> rows=history.rows(Filter.ALL,expanded(""));
        assertEquals(4,rows.size());
        assertEquals("Arcade",rows.get(0).section.title());
        assertEquals("MLBB",rows.get(1).section.title());
        assertEquals("Ungrouped",rows.get(2).section.title());
        assertSame(b,rows.get(3).entry);
        rows=history.rows(Filter.ALL,expanded("mlbb"));
        assertEquals(5,rows.size());
        assertSame(a,rows.get(2).entry);
        assertSame(c,rows.get(3).entry);
        rows=history.rows(Filter.onyx("MLBB"),expanded());
        assertEquals(2,rows.size());
        assertSame(a,rows.get(0).entry);
        assertSame(c,rows.get(1).entry);
    }
    @Test public void onyxGroupCalledImportedCannotExposeOrMixHydraCopies(){
        Entry source=entry("session_imported_2026-12-21_15-01-00.csv","Imported");
        SessionHistory history=new SessionHistory(Collections.singletonList(source));
        Filter group=history.resolve(Filter.onyx("imported"));
        assertEquals("Imported (ONYX)",group.title());
        assertEquals(1,history.count(group,4));
        assertEquals(5,history.count(Filter.ALL,4));
        assertEquals(4,history.count(Filter.IMPORTED,4));
        assertTrue(history.rows(Filter.IMPORTED,expanded("Imported")).isEmpty());
        assertSame(source,history.rows(group,expanded()).get(0).entry);
    }
    @Test public void allIncludesImportedSectionEvenWithNoOnyxSessions(){
        SessionHistory history=new SessionHistory(Collections.emptyList());
        List<SessionHistory.Row> rows=history.rows(Filter.ALL,expanded(""),2,true);
        assertEquals(3,rows.size());assertSame(Filter.IMPORTED,rows.get(0).section);
        assertEquals(0,rows.get(1).importedIndex);assertEquals(1,rows.get(2).importedIndex);
        assertEquals(1,history.rows(Filter.ALL,expanded(""),2,false).size());
        assertEquals(2,history.rows(Filter.IMPORTED,expanded(),2,false).size());
    }
    @Test public void localImportsAndOnyxGroupsRemainIndependentInAll(){
        Entry remote=entry("remote","Imported"),plain=entry("plain","");
        SessionHistory history=new SessionHistory(Arrays.asList(remote,plain));
        List<SessionHistory.Row> rows=history.rows(Filter.ALL,expanded("Imported",""),1,true);
        assertEquals(6,rows.size());
        assertEquals("Imported (ONYX)",rows.get(0).section.title());
        assertSame(remote,rows.get(1).entry);
        assertEquals("Ungrouped",rows.get(2).section.title());
        assertSame(plain,rows.get(3).entry);
        assertSame(Filter.IMPORTED,rows.get(4).section);
        assertEquals(0,rows.get(5).importedIndex);
        assertEquals(5,history.rows(Filter.ALL,expanded("Imported",""),1,false).size());
        assertEquals(3,history.count(Filter.ALL,1));
        assertEquals(1,history.rows(Filter.onyx("Imported"),expanded(),1,true).size());
    }
    @Test public void refreshPreservesSelectionOrFallsBackWhenGroupDisappears(){
        Filter selected=Filter.onyx("test");
        SessionHistory history=new SessionHistory(Collections.singletonList(entry("a","TEST")));
        assertEquals("TEST",history.resolve(selected).group);
        SessionHistory changed=new SessionHistory(Collections.singletonList(entry("a","Other")));
        assertSame(Filter.ALL,changed.resolve(selected));
        assertSame(Filter.IMPORTED,changed.resolve(Filter.IMPORTED));
        assertEquals("",changed.resolve(Filter.onyx("")).group);
    }
    @Test public void laterPagesContributeToCountsAndPicker(){
        List<Entry> entries=new ArrayList<>();
        for(int i=0;i<201;i++)entries.add(entry("s"+i,i==200?"Last":"First"));
        SessionHistory history=new SessionHistory(entries);
        assertEquals(208,history.count(Filter.ALL,7));
        assertEquals(200,history.count(Filter.onyx("first"),7));
        assertEquals("Last",history.filters.get(2).group);
        assertSame(entries.get(200),history.rows(history.filters.get(2),expanded()).get(0).entry);
    }

    @Test public void sectionOffsetsHandleLargeMixedHistoryAndIndependentToggles(){
        List<Entry> data=new ArrayList<>();
        for(int i=0;i<10000;i++)data.add(entry("s"+i,i%2==0?"A":"B"));
        data.add(entry("last",""));
        SessionHistory history=new SessionHistory(data);
        Set<String> open=expanded("A","");
        List<SessionHistory.Row> first=history.rows(Filter.ALL,open);
        assertEquals(5004,first.size());
        assertEquals("A",first.get(0).section.group);
        assertEquals("s9998",first.get(5000).entry.id);
        assertEquals("B",first.get(5001).section.group);
        assertEquals("last",first.get(5003).entry.id);
        open.add("B");
        List<SessionHistory.Row> both=history.rows(Filter.ALL,open);
        assertEquals("s1",both.get(5002).entry.id);
        assertEquals("s9999",both.get(10001).entry.id);
        assertEquals("last",both.get(10003).entry.id);
        assertEquals("last",first.get(5003).entry.id);
        assertThrows(IndexOutOfBoundsException.class,()->first.get(first.size()));
    }
}
