// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import static org.junit.Assert.*;

public class KernelRecordAliasTest {
    @Test public void numberedAndPunctuatedGpuAliasesSurviveSnapshotParsing(){
        String key="/sys/class/devfreq/13000000.MALI+gpu,0/min_freq";
        String data=key+"\t300000000\n";
        KernelRecord r=new KernelRecord(data+"@elapsed\t1000",data+"@elapsed\t61000",data,60);
        assertTrue(r.comparable());
        assertTrue(r.matches(key,"300000000"));
        assertTrue(r.allows(key));
    }
}
