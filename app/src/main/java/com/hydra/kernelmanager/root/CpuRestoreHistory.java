// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.util.HashMap;
import java.util.Map;

/** In-memory history of verified manual writes, scoped to the controller lifetime. */
public final class CpuRestoreHistory {
    public enum Field { MIN, MAX, GOVERNOR }
    public static final class Entry {
        public final String original, lastApplied;
        public final boolean uncertain;
        Entry(String original, String lastApplied, boolean uncertain) {
            this.original = original;
            this.lastApplied = lastApplied;
            this.uncertain = uncertain;
        }
        public boolean canRestore(String current) {
            return !uncertain && lastApplied.equals(current) && !original.equals(current);
        }
    }

    private final Map<String, Entry> entries = new HashMap<>();

    public synchronized void invalidateTopology(){
        entries.replaceAll((key,entry)->new Entry(entry.original,entry.lastApplied,true));
    }

    private String key(int policy, Field field) { return policy + ":" + field.name(); }

    public synchronized Entry get(int policy, Field field) {
        return entries.get(key(policy, field));
    }

    public synchronized void record(int policy, Field field, CpuLimitTransaction.Status status,
            String before, String requested, String observed) {
        String key = key(policy, field);
        Entry previous = entries.get(key);
        if (status == CpuLimitTransaction.Status.UNCERTAIN) {
            if (previous != null) entries.put(key, new Entry(previous.original, previous.lastApplied, true));
            return;
        }
        if (status != CpuLimitTransaction.Status.APPLIED || before == null ||
                requested == null || !requested.equals(observed) || before.equals(observed)) return;

        // Preserve the first baseline across our own verified writes. After an
        // outside change or uncertain result, a new explicit edit starts a new chain.
        String original = previous != null && !previous.uncertain && previous.lastApplied.equals(before)
                ? previous.original : before;
        if (original.equals(observed)) entries.remove(key);
        else entries.put(key, new Entry(original, observed, false));
    }

    /** Once drift has been observed, a later coincidental match is not proof of ownership. */
    public synchronized void observe(int policy, Field field, String current) {
        Entry entry = entries.get(key(policy, field));
        if (entry != null && !entry.uncertain && current != null &&
                !"Unavailable".equals(current) && !entry.lastApplied.equals(current))
            invalidate(policy, field);
    }

    /** A refreshed policy disappearing must not revive old ownership when it returns. */
    public synchronized void observePolicies(com.hydra.kernelmanager.hardware.HardwareSnapshot snapshot) {
        java.util.Set<String> available=new java.util.HashSet<>();
        for (com.hydra.kernelmanager.hardware.HardwareSnapshot.Device d:snapshot.cpu) {
            String prefix="/sys/devices/system/cpu/cpufreq/policy";
            if (!d.path.startsWith(prefix)) continue;
            String policy=d.path.substring(prefix.length());
            if (!policy.matches("0|[1-9][0-9]*")) continue;
            for (Field field:Field.values()) {
                String node=field==Field.MIN?"scaling_min_freq":field==Field.MAX?"scaling_max_freq":"scaling_governor";
                String value=d.value(node);
                if (!"Unavailable".equals(value)) available.add(policy+":"+field.name());
            }
        }
        for (Map.Entry<String,Entry> item:entries.entrySet()) {
            if (!available.contains(item.getKey()) && !item.getValue().uncertain) {
                Entry e=item.getValue();
                item.setValue(new Entry(e.original,e.lastApplied,true));
            }
        }
    }

    public synchronized void invalidate(int policy, Field field) {
        Entry previous = entries.get(key(policy, field));
        if (previous != null) entries.put(key(policy, field),
                new Entry(previous.original, previous.lastApplied, true));
    }
}
