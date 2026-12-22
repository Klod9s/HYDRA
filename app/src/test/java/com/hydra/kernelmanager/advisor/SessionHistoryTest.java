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
        assertEquals(0,history.count(Filter.ALL,3));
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
        assertEquals(1,history.count(Filter.ALL,4));
        assertEquals(4,history.count(Filter.IMPORTED,4));
        assertTrue(history.rows(Filter.IMPORTED,expanded("Imported")).isEmpty());
        assertSame(source,history.rows(group,expanded()).get(0).entry);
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
        assertEquals(201,history.count(Filter.ALL,7));
        assertEquals(200,history.count(Filter.onyx("first"),7));
        assertEquals("Last",history.filters.get(2).group);
        assertSame(entries.get(200),history.rows(history.filters.get(2),expanded()).get(0).entry);
    }
}
