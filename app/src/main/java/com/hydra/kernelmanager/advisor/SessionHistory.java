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

    List<Row> rows(Filter filter,Set<String> expanded){
        return rows(filter,expanded,0,false);
    }
    // Store only section offsets. Filtering a large index never copies all its recordings.
    List<Row> rows(Filter filter,Set<String> expanded,int imported,boolean importedExpanded){
        if(filter==Filter.IMPORTED)return imports(imported);
        if(filter==Filter.ALL && (hasNamedGroups || imported>0)){
            List<Row> remote=new Sections(filters,groups,expanded);
            if(imported==0)return remote;
            return new AbstractList<Row>(){
                @Override public int size(){return remote.size()+1+(importedExpanded?imported:0);}
                @Override public Row get(int position){
                    if(position<remote.size())return remote.get(position);
                    if(position==remote.size())return new Row(null,Filter.IMPORTED);
                    if(position>=size())throw new IndexOutOfBoundsException();
                    return new Row(null,null,position-remote.size()-1);
                }
            };
        }
        List<Entry> flat=filter==Filter.ALL?all:groups.getOrDefault(filter.group,Collections.emptyList());
        return new AbstractList<Row>(){
            @Override public int size(){return flat.size();}
            @Override public Row get(int position){return new Row(flat.get(position),null);}
        };
    }
    private static List<Row> imports(int count){
        return new AbstractList<Row>(){
            @Override public int size(){return count;}
            @Override public Row get(int position){
                if(position<0 || position>=count)throw new IndexOutOfBoundsException();
                return new Row(null,null,position);
            }
        };
    }
    private static final class Sections extends AbstractList<Row> {
        private final int[] offsets;
        private final List<Filter> headers=new ArrayList<>();
        private final List<List<Entry>> members=new ArrayList<>();
        private int count;
        Sections(List<Filter> filters,Map<String,List<Entry>> groups,Set<String> expanded){
            offsets=new int[groups.size()];
            for(Filter section:filters){
                if(section.group==null)continue;
                List<Entry> entries=groups.get(section.group);
                if(entries==null)continue;
                offsets[headers.size()]=count++;
                headers.add(section);
                members.add(entries);
                if(expanded.contains(section.group))count+=entries.size();
            }
        }
        @Override public int size(){return count;}
        @Override public Row get(int position){
            if(position<0 || position>=count)throw new IndexOutOfBoundsException();
            int index=Arrays.binarySearch(offsets,position);
            if(index>=0)return new Row(null,headers.get(index));
            int section=-index-2;
            return new Row(members.get(section).get(position-offsets[section]-1),null);
        }
    }
}
