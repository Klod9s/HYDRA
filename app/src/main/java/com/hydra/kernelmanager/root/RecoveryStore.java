// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;

/** Private atomic file with an exclusive owner for the lifetime of the root worker. */
final class RecoveryStore implements RecoveryJournal.Store,AutoCloseable {
    private final AtomicFile file;
    private final File lockFile;
    private RandomAccessFile lockHandle;
    private FileLock lock;
    RecoveryStore(Context context) {
        File dir=context.getApplicationContext().getFilesDir();
        file=new AtomicFile(new File(dir,"kernel_recovery_v1"));
        lockFile=new File(dir,"kernel_recovery.lock");
    }
    synchronized void acquire() throws IOException {
        if (lock!=null && lock.isValid()) return;
        lockHandle=new RandomAccessFile(lockFile,"rw");
        try {
            lock=lockHandle.getChannel().tryLock();
            if (lock==null) throw new IOException("Another root owner is active");
        } catch(IOException | RuntimeException e) {
            close();
            throw new IOException("Recovery journal is already in use",e);
        }
    }
    private void requireOwner() throws IOException {
        if (lock==null || !lock.isValid()) throw new IOException("Recovery owner unavailable");
    }
    @Override public synchronized String read() throws IOException {
        requireOwner();
        try (FileInputStream in=file.openRead()) {
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            byte[] buffer=new byte[4096]; int n;
            while ((n=in.read(buffer))!=-1) {
                if (bytes.size()+n>RecoveryJournal.MAX_BYTES) throw new IOException("Recovery journal too large");
                bytes.write(buffer,0,n);
            }
            return new String(bytes.toByteArray(),StandardCharsets.UTF_8);
        } catch(FileNotFoundException e) {
            if (file.getBaseFile().exists()) throw e;
            return null;
        }
    }
    @Override public synchronized void write(String value) throws IOException {
        requireOwner();
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length>RecoveryJournal.MAX_BYTES) throw new IOException("Recovery journal too large");
        FileOutputStream out=null;
        try {
            out=file.startWrite();
            out.write(bytes); out.getFD().sync();
            file.finishWrite(out); out=null;
            if (!value.equals(read())) throw new IOException("Recovery journal read-back failed");
        } catch(IOException | RuntimeException e) {
            if (out!=null) file.failWrite(out);
            throw new IOException("Could not persist recovery journal",e);
        }
    }
    @Override public synchronized void close() {
        if (lock!=null) try { lock.release(); } catch(IOException ignored) {}
        lock=null;
        if (lockHandle!=null) try { lockHandle.close(); } catch(IOException ignored) {}
        lockHandle=null;
    }
}
