// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.io.IOException;

/** Ordered read phase; fake transports retain individual-read semantics. */
interface KernelReadIo {
    String read(String path) throws IOException;
    /** Preserve required read failures; optional boost nodes never disable regular tuning. */
    default String[] readCpuFrequencyPhase(String policy,String... required)throws IOException{
        String[] paths=com.hydra.kernelmanager.hardware.CpuBoost.appendPaths(policy,required);
        String[] values=java.util.Arrays.copyOf(readMany(required),paths.length);
        for(int i=required.length;i<paths.length;i++){
            try{
                String value=read(paths[i]);
                values[i]=value==null || value.trim().isEmpty()?com.hydra.kernelmanager.hardware.CpuBoost.UNKNOWN:value.trim();
            }
            catch(IOException ex){values[i]=com.hydra.kernelmanager.hardware.CpuBoost.UNKNOWN;}
        }
        return values;
    }
    default String[] readMany(String... paths) throws IOException {
        String[] values=new String[paths.length];
        for (int i=0;i<paths.length;i++) values[i]=read(paths[i]);
        return values;
    }
}
