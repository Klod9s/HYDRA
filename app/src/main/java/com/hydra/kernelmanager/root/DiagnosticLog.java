// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.util.ArrayDeque;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Bounded, process-local diagnostics from existing operations only. */
final class DiagnosticLog {
    static final int MAX_ENTRIES=100, MAX_ENTRY_CHARS=1600, MAX_TOTAL_CHARS=32768;
    private final ArrayDeque<String> entries=new ArrayDeque<>();
    private int chars;
    synchronized void add(String detail){
        if(detail==null||detail.trim().isEmpty())return;
        String value=detail.trim();
        if(value.length()>MAX_ENTRY_CHARS)value=value.substring(0,MAX_ENTRY_CHARS)+" … [truncated]";
        String entry=new SimpleDateFormat("HH:mm:ss",Locale.US).format(new Date())+"  "+value;
        entries.addLast(entry);chars+=entry.length()+2;
        while(entries.size()>MAX_ENTRIES||chars>MAX_TOTAL_CHARS)chars-=entries.removeFirst().length()+2;
    }
    synchronized void clear(){entries.clear();chars=0;}
    synchronized String report(){
        if(entries.isEmpty())return "No operations logged in this app session.";
        return String.join("\n\n",entries);
    }
}
