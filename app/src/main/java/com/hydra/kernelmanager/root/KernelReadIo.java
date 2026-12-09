// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.io.IOException;

/** Ordered read phase; fake transports retain individual-read semantics. */
interface KernelReadIo {
    String read(String path) throws IOException;
    default String[] readMany(String... paths) throws IOException {
        String[] values=new String[paths.length];
        for (int i=0;i<paths.length;i++) values[i]=read(paths[i]);
        return values;
    }
}
