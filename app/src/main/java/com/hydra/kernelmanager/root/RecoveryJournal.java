// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.profiles.TuningProfile;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Write-ahead ownership journal. Never executes commands. One owner per root controller. */
public final class RecoveryJournal {
    static final int MAX_ENTRIES=256, MAX_BYTES=1024*1024;
    public enum Phase { VERIFIED, PENDING, BLOCKED }
    public static final class Entry {
        public final String key,original,before,requested;
        public final Phase phase;
        Entry(String key,String original,String before,String requested,Phase phase) {
            if (!TuningProfile.valid(key,original) || !TuningProfile.valid(key,before) ||
                    !TuningProfile.valid(key,requested) || phase==null)
                throw new IllegalArgumentException("Invalid recovery record");
            this.key=key; this.original=original; this.before=before; this.requested=requested; this.phase=phase;
        }
        Entry blocked() { return new Entry(key,original,before,requested,Phase.BLOCKED); }
    }
    interface Store {
        String read() throws IOException;
        void write(String value) throws IOException;
    }
    private final Store store;
    private String boot;
    private Map<String,Entry> entries=new LinkedHashMap<>();
    private boolean ready;
    RecoveryJournal(Store store) { this.store=store; }
    public synchronized boolean ready() { return ready; }
    public synchronized List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(entries.values()));
    }
    public synchronized boolean hasBlocked() {
        for (Entry e:entries.values()) if (e.phase!=Phase.VERIFIED) return true;
        return false;
    }
    static boolean validBoot(String id) {
        return id!=null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
    /** No previous-boot ownership can be used on a different boot. */
    synchronized String open(String bootId) throws IOException {
        ready=false;
        if (!validBoot(bootId)) throw new IOException("Boot identity unavailable");
        String raw=store.read();
        Map<String,Entry> loaded=new LinkedHashMap<>();
        String previous=null;
        if (raw!=null && !raw.isEmpty()) {
            if (raw.length()>MAX_BYTES) throw new IOException("Recovery journal too large");
            try {
                String[] lines=raw.split("\n",-1);
                if (lines.length<3 || lines.length>MAX_ENTRIES+3 || !"HYDRA-RECOVERY-1".equals(lines[0]) ||
                        !validBoot(lines[1]) || !lines[lines.length-1].isEmpty()) throw new IllegalArgumentException();
                previous=lines[1];
                for (int i=2;i<lines.length-1;i++) {
                    String[] row=lines[i].split("\t",-1);
                    if (row.length!=5) throw new IllegalArgumentException();
                    Entry e=new Entry(row[0],decode(row[1]),decode(row[2]),decode(row[3]),Phase.valueOf(row[4]));
                    if (loaded.putIfAbsent(e.key,e)!=null) throw new IllegalArgumentException();
                }
            } catch(IllegalArgumentException e) { throw new IOException("Unreadable recovery journal",e); }
        }
        boot=bootId;
        boolean expired=previous!=null && !previous.equals(boot);
        boolean interrupted=false;
        if (expired) loaded.clear();
        else {
            for (Entry e:loaded.values()) if (e.phase==Phase.PENDING) interrupted=true;
            // An interrupted transaction can also have changed shared/companion fields.
            if (interrupted) loaded.replaceAll((k,e)->e.blocked());
        }
        if (expired || interrupted) persist(loaded);
        else entries=loaded;
        ready=true;
        return expired?"Previous boot recovery records expired. No settings written.":
                interrupted?"Interrupted write detected. Recovery records require manual review; no settings written.":"Recovery journal ready.";
    }
    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
    private static String decode(String value) {
        String decoded=new String(Base64.getUrlDecoder().decode(value),StandardCharsets.UTF_8);
        if (!encode(decoded).equals(value)) throw new IllegalArgumentException();
        return decoded;
    }
    private void persist(Map<String,Entry> next) throws IOException {
        StringBuilder out=new StringBuilder("HYDRA-RECOVERY-1\n").append(boot).append('\n');
        for (Entry e:next.values())
            out.append(e.key).append('\t').append(encode(e.original)).append('\t')
                    .append(encode(e.before)).append('\t').append(encode(e.requested)).append('\t')
                    .append(e.phase.name()).append('\n');
        if (next.size()>MAX_ENTRIES || out.length()>MAX_BYTES) throw new IOException("Recovery journal limit reached");
        try { store.write(out.toString()); }
        catch(IOException e) { ready=false; throw e; }
        entries=next;
    }
    /** Persist before dispatching the typed transaction. A failed save means no write. */
    synchronized void begin(String key,String before,String requested) throws IOException {
        if (!ready || hasBlocked()) throw new IOException("Recovery journal needs review");
        if (!TuningProfile.valid(key,before) || !TuningProfile.valid(key,requested))
            throw new IOException("Invalid recovery target");
        Map<String,Entry> next=new LinkedHashMap<>(entries);
        Entry prior=next.get(key);
        if (prior!=null && !prior.requested.equals(before)) {
            next.put(key,prior.blocked());
            persist(next);
            throw new IOException("Previously applied value changed; review recovery first");
        }
        next.put(key,new Entry(key,prior==null?before:prior.original,before,requested,Phase.PENDING));
        persist(next);
    }
    /** Commit only a verified post-refresh outcome. A clean rejection retains prior ownership. */
    synchronized void finish(String key,boolean applied,boolean unchanged,HardwareSnapshot snapshot) throws IOException {
        if (!ready) throw new IOException("Recovery journal unavailable");
        Entry e=entries.get(key);
        if (e==null || e.phase!=Phase.PENDING) throw new IOException("Missing pending recovery record");
        Map<String,Entry> next=new LinkedHashMap<>(entries);
        String live=RootController.batchValue(snapshot,key);
        if (applied && e.requested.equals(live)) {
            if (e.original.equals(live)) next.remove(key);
            else next.put(key,new Entry(key,e.original,e.before,e.requested,Phase.VERIFIED));
        } else if (unchanged && e.before.equals(live)) {
            if (e.original.equals(live)) next.remove(key);
            else next.put(key,new Entry(key,e.original,e.before,e.before,Phase.VERIFIED));
        } else {
            next.replaceAll((k,v)->v.blocked());
        }
        // Compare all entries observed in the post-write snapshot, not just the target.
        markDrift(next,snapshot);
        persist(next);
    }
    private static void markDrift(Map<String,Entry> next,HardwareSnapshot snapshot) {
        if (snapshot==null) return;
        next.replaceAll((key,e)->{
            HardwareSnapshot.Page page=TuningProfile.page(key);
            if (e.phase!=Phase.VERIFIED || !snapshot.loaded(page)) return e;
            return e.requested.equals(RootController.batchValue(snapshot,key))?e:e.blocked();
        });
    }
    synchronized void observe(HardwareSnapshot snapshot) throws IOException {
        if (!ready || snapshot==null) return;
        Map<String,Entry> next=new LinkedHashMap<>(entries);
        markDrift(next,snapshot);
        if (!next.equals(entries)) persist(next);
    }
    synchronized void blockAll() throws IOException {
        if (!ready || entries.isEmpty()) return;
        Map<String,Entry> next=new LinkedHashMap<>(entries);
        next.replaceAll((k,e)->e.blocked());
        persist(next);
    }
    /** User-confirmed forget; never changes kernel state. */
    synchronized void forget() throws IOException {
        if (!validBoot(boot)) throw new IOException("Boot identity unavailable");
        persist(new LinkedHashMap<>());
        ready=true;
    }
}
