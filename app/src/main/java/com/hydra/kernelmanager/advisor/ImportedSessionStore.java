// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import android.content.Context;
import java.io.*;
import java.util.*;

/** HYDRA-owned imports only. Never writes to ONYX or public storage. */
final class ImportedSessionStore {
    private final File directory;
    private static final int MAX_IMPORTS=200;
    static final class Entry {
        final File file;
        final String label;
        final long modifiedMs,sizeBytes;
        Entry(File file){
            this.file=file;this.label=file.getName().substring(37);
            modifiedMs=file.lastModified();sizeBytes=file.length();
        }
    }
    ImportedSessionStore(Context context){this(context.getFilesDir());}
    ImportedSessionStore(File files){directory=new File(files,"advisor_imports");}
    private static boolean validName(String name){
        return name.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}_[A-Za-z0-9._ -]{1,96}\\.csv");
    }
    private File checked(File file)throws IOException{
        if(!validName(file.getName()) || !file.getCanonicalFile().equals(new File(directory.getCanonicalFile(),file.getName()))
                || !directory.getCanonicalFile().equals(file.getCanonicalFile().getParentFile()))
            throw new IOException("Invalid imported session");
        return file;
    }
    synchronized List<Entry> list()throws IOException{
        if(!directory.exists())return Collections.emptyList();
        File[] files=directory.listFiles();
        if(files==null)throw new IOException("Import directory unavailable");
        List<Entry> rows=new ArrayList<>();
        for(File file:files)if(validName(file.getName()) && file.isFile()){
            try{rows.add(new Entry(checked(file)));}catch(IOException ignored){}
        }
        rows.sort(Comparator.comparingLong((Entry e)->e.modifiedMs).reversed().thenComparing(e->e.file.getName()));
        return rows;
    }
    private static void checkCancelled(java.util.function.BooleanSupplier cancelled)throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted()||cancelled.getAsBoolean())
            throw new InterruptedIOException("Import cancelled");
    }
    synchronized Entry save(InputStream input,String name)throws IOException{
        return save(input,name,()->false);
    }
    synchronized Entry save(InputStream input,String name,java.util.function.BooleanSupplier cancelled)throws IOException{
        checkCancelled(cancelled);
        if(input==null)throw new IOException("Unable to open selected file");
        if(list().size()>=MAX_IMPORTS)throw new IOException("Import limit reached; delete an imported session first");
        if(!directory.isDirectory() && !directory.mkdirs())throw new IOException("Unable to create import directory");
        String label=(name==null?"session":name).replaceAll("[^A-Za-z0-9._ -]","_").trim();
        if(label.toLowerCase(Locale.ROOT).endsWith(".csv"))label=label.substring(0,label.length()-4);
        if(label.isEmpty())label="session";
        if(label.length()>96)label=label.substring(0,96);
        File target=checked(new File(directory,UUID.randomUUID()+"_"+label+".csv"));
        File staging=File.createTempFile("import-",".tmp",directory);
        try{
            try(OutputStream out=new BufferedOutputStream(new FileOutputStream(staging))){
                byte[] buffer=new byte[8192];long bytes=0;
                for(;;){
                    checkCancelled(cancelled);
                    int n=input.read(buffer);
                    if(n==-1)break;
                    checkCancelled(cancelled);
                    if(n==0)throw new IOException("Invalid import stream");
                    if((bytes+=n)>OnyxCsv.MAX_BYTES)throw new IOException("Session exceeds 20 MB");
                    out.write(buffer,0,n);
                }
            }
            checkCancelled(cancelled);
            try(InputStream check=new FileInputStream(staging)){OnyxCsv.read(check,row->checkCancelled(cancelled));}
            checkCancelled(cancelled);
            if(!staging.renameTo(target))throw new IOException("Unable to save session");
            // Cancellation may have raced the filesystem rename. Roll back only
            // this job's newly allocated file, never an existing import.
            try{
                Entry result=new Entry(target);
                checkCancelled(cancelled);
                return result;
            }catch(InterruptedIOException e){
                if(!target.delete() && target.exists())throw new IOException("Unable to remove cancelled import",e);
                throw e;
            }
        }finally{if(staging.exists())staging.delete();}
    }
    InputStream open(Entry entry)throws IOException{
        return new FileInputStream(checked(entry.file));
    }
    synchronized void delete(Entry entry)throws IOException{
        File file=checked(entry.file);
        if(file.exists() && !file.delete())throw new IOException("Unable to delete imported session");
    }
}
