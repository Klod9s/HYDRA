// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import static org.junit.Assert.*;

public class ImportedSessionStoreTest {
    private static final byte[] CSV=("SESSION INFO\nPERFORMANCE READINGS\nTime,App,FPS\n0,game,120\n")
            .getBytes(StandardCharsets.UTF_8);

    private interface Scenario { void run(ImportedSessionStore store,File folder)throws Exception; }
    private void isolated(Scenario scenario)throws Exception{
        File dir=Files.createTempDirectory("hydra-import").toFile();
        File folder=new File(dir,"advisor_imports");
        try{scenario.run(new ImportedSessionStore(dir),folder);}
        finally{
            File[] files=folder.listFiles();
            if(files!=null)for(File file:files)file.delete();
            folder.delete();dir.delete();
        }
    }

    @Test public void interruptionDuringReadLeavesNoSessionOrStagingFile()throws Exception{
        isolated((store,folder)->{
            InputStream interrupted=new ByteArrayInputStream(CSV){
                @Override public int read(byte[] data,int offset,int length){
                    Thread.currentThread().interrupt();
                    return super.read(data,offset,length);
                }
            };
            try{assertThrows(InterruptedIOException.class,()->store.save(interrupted,"game"));}
            finally{Thread.interrupted();}
            assertEquals(0,folder.list().length);
            assertTrue(store.list().isEmpty());
        });
    }

    @Test public void cancellationAtEndOfStreamPreventsPublication()throws Exception{
        isolated((store,folder)->{
            boolean[] cancelled={false};
            InputStream input=new ByteArrayInputStream(CSV){
                @Override public int read(byte[] data,int offset,int length){
                    int n=super.read(data,offset,length);
                    if(n<0)cancelled[0]=true;
                    return n;
                }
            };
            assertThrows(InterruptedIOException.class,()->store.save(input,"game",()->cancelled[0]));
            assertEquals(0,folder.list().length);
        });
    }

    @Test public void cancellationDuringPublicationPreservesOtherImports()throws Exception{
        isolated((store,folder)->{
            ImportedSessionStore.Entry original=store.save(new ByteArrayInputStream(CSV),"first");
            assertThrows(InterruptedIOException.class,()->store.save(new ByteArrayInputStream(CSV),"second",
                    ()->folder.list((dir,name)->name.endsWith("_second.csv")).length>0));
            assertEquals(1,folder.list().length);
            assertEquals(original.file,store.list().get(0).file);
        });
    }

    @Test public void listingCapturesMetadataAndKeepsNewestFirst()throws Exception{
        isolated((store,folder)->{
            ImportedSessionStore.Entry a=store.save(new ByteArrayInputStream(CSV),"alpha.csv");
            ImportedSessionStore.Entry b=store.save(new ByteArrayInputStream(CSV),"beta");
            assertTrue(a.file.setLastModified(100000));
            assertTrue(b.file.setLastModified(200000));
            java.util.List<ImportedSessionStore.Entry> items=store.list();
            assertEquals(2,items.size());
            assertEquals("beta.csv",items.get(0).label);
            assertEquals(b.file.lastModified(),items.get(0).modifiedMs);
            assertEquals(CSV.length,items.get(1).sizeBytes);
            store.delete(items.get(0));
            assertEquals(1,store.list().size());
        });
    }
}
