// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import android.system.Os;
import android.system.OsConstants;
import android.system.ErrnoException;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Root-helper-only fast path. Callers still own typed validation and read-back. */
final class DirectKernelIo {
    private DirectKernelIo(){}
    static String read(String path) throws IOException {
        try(FileInputStream in=new FileInputStream(path)){
            return readValue(in);
        }
    }
    static String readOptionalTable(String path)throws IOException{
        try(FileInputStream in=new FileInputStream(path)){return readValue(in,true);}
    }
    static String readValue(InputStream in) throws IOException {return readValue(in,false);}
    private static String readValue(InputStream in,boolean allowEmpty) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buffer=new byte[4096];
        for(int n;(n=in.read(buffer))!=-1;){
            if(n==0 || out.size()+n>16384)throw new IOException("Invalid kernel read length");
            out.write(buffer,0,n);
        }
        String value=new String(out.toByteArray(),StandardCharsets.UTF_8).trim();
        if((!allowEmpty&&value.isEmpty()) || value.indexOf('\n')>=0 || value.indexOf('\r')>=0)
            throw new IOException("Invalid kernel value");
        return value;
    }
    /** False means open failed before any write; only then may shell fallback run. */
    static boolean write(String path,String value) throws IOException {
        // O_CLOEXEC is exposed by the Android SDK only from API 27.
        // On API 26 use the existing shell fallback before attempting any write.
        if (android.os.Build.VERSION.SDK_INT < 27) return false;
        java.io.FileDescriptor fd;
        try {fd=Os.open(path,OsConstants.O_WRONLY|OsConstants.O_CLOEXEC,0);}
        catch(ErrnoException | SecurityException denied){return false;}
        Throwable primary=null;
        try {
            byte[] bytes=(value+"\n").getBytes(StandardCharsets.UTF_8);
            if(Os.write(fd,bytes,0,bytes.length)!=bytes.length)
                throw new IOException("Partial direct kernel write");
        }catch(ErrnoException ex){
            IOException wrapped=new IOException("Direct kernel write failed",ex);
            primary=wrapped;
            throw wrapped;
        }catch(IOException | RuntimeException ex){
            primary=ex;
            throw ex;
        }finally{
            try{Os.close(fd);}catch(ErrnoException ex){
                IOException closeError=new IOException("Direct kernel close failed",ex);
                if(primary!=null)primary.addSuppressed(closeError);
                else throw closeError;
            }
        }
        return true;
    }
}
