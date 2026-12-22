// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import com.hydra.kernelmanager.advisor.OnyxSessionSource.Entry;
import java.util.*;

/** One ONYX index. Local imports are a separate destination, never an ONYX group key. */
final class SessionHistory {
    static final class Filter {
        static final Filter ALL=new Filter(null);
        static final Filter IMPORTED=new Filter(null);
        final String group;
        private Filter(String group){this.group=group;}
        static Filter onyx(String group){return group==null?ALL:new Filter(group);}
        String title(){
            if(this==ALL)return "All";
            if(this==IMPORTED)return "Imported";
            if(group.isEmpty())return "Ungrouped";
            return group.equalsIgnoreCase("Imported")?group+" (ONYX)":group;
        }
    }

    static final class Row {
        final Entry entry;
        final Filter section;
        final int importedIndex;
        Row(Entry entry,Filter section){this(entry,section,-1);}
        Row(Entry entry,Filter section,int importedIndex){this.entry=entry;this.section=section;this.importedIndex=importedIndex;}
    }

    private final List<Entry> all;
    private final Map<String,List<Entry>> groups=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    final List<Filter> filters;
    private final boolean hasNamedGroups;

    SessionHistory(List<Entry> entries){
        all=entries;
        for(Entry e:entries)groups.computeIfAbsent(e.groupName,k->new ArrayList<>()).add(e);
        hasNamedGroups=groups.size()>(groups.containsKey("")?1:0);
        List<Filter> options=new ArrayList<>();
        options.add(Filter.ALL);
        for(String name:groups.keySet())if(!name.isEmpty())options.add(Filter.onyx(name));
        options.add(Filter.onyx(""));
        options.add(Filter.IMPORTED);
        filters=Collections.unmodifiableList(options);
    }

    List<Entry> entries(){return all;}
    Filter resolve(Filter previous){
        if(previous.group==null)return previous;
        for(Filter f:filters)if(previous.group.equalsIgnoreCase(f.group))return f;
        return Filter.ALL;
    }
    boolean contains(String name){return name.isEmpty() || groups.containsKey(name);}
    int count(Filter filter,int imported){
        if(filter==Filter.IMPORTED)return imported;
        if(filter==Filter.ALL)return all.size()+imported;
        return groups.getOrDefault(filter.group,Collections.emptyList()).size();
    }

    // ONYX shows named sections first and Ungrouped last. A single filter shows flat rows.
    List<Row> rows(Filter filter,Set<String> expanded){
        return rows(filter,expanded,0,false);
    }
    List<Row> rows(Filter filter,Set<String> expanded,int imported,boolean importedExpanded){
        List<Row> rows=new ArrayList<>();
        if(filter==Filter.IMPORTED){appendImports(rows,imported);return rows;}
        if(filter==Filter.ALL && (hasNamedGroups||imported>0)){
            for(Filter section:filters){
                if(section.group==null)continue;
                List<Entry> members=groups.get(section.group);
                if(members==null)continue;
                rows.add(new Row(null,section));
                if(expanded.contains(section.group))append(rows,members);
            }
        }else{
            append(rows,filter==Filter.ALL?all:groups.getOrDefault(filter.group,Collections.emptyList()));
        }
        if(filter==Filter.ALL&&imported>0){
            rows.add(new Row(null,Filter.IMPORTED));
            if(importedExpanded)appendImports(rows,imported);
        }
        return rows;
    }
    private static void appendImports(List<Row> rows,int count){
        for(int i=0;i<count;i++)rows.add(new Row(null,null,i));
    }
    private static void append(List<Row> rows,List<Entry> entries){
        for(Entry item:entries)rows.add(new Row(item,null));
    }
}
