package com.hydra.kernelmanager.root;

import org.junit.Test;
import static org.junit.Assert.*;

public class ReadBatchTest {
    @Test public void preservesOrderedValues() throws Exception {
        assertArrayEquals(new String[]{"100","0 1 2 3"},RootSession.parseReadBatch("0\t100\n1\t0 1 2 3\n\n",2));
    }
    @Test public void rejectsMissingDuplicateAndUnframedValues() throws Exception {
        for (String bad:new String[]{"0\t100\n","0\t100\n0\t200\n","0\t100\nnoise\n1\t200\n","0\t\n1\t200\n"}) {
            try { RootSession.parseReadBatch(bad,2); fail(bad); }
            catch (java.io.IOException expected) {}
        }
    }
    @Test public void queuedAdvisorWorkNeedsTimeForASample(){
        assertEquals(3000,AdvisorRead.remaining(1000,1000));
        assertEquals(500,AdvisorRead.remaining(1000,3500));
        assertEquals(0,AdvisorRead.remaining(1000,3501));
        assertEquals(0,AdvisorRead.remaining(1000,999));
    }
    @Test public void emptyBoostTableIsNotAnUnreadableSwitch()throws Exception{
        java.nio.file.Path dir=java.nio.file.Files.createTempDirectory("hydra");
        java.nio.file.Path table=dir.resolve("scaling_boost_frequencies"),toggle=dir.resolve("boost");
        try{
            // Model Android sysfs paths even when the test runs on Windows.
            String tablePath=table.toString().replace(java.io.File.separatorChar,'/');
            String togglePath=toggle.toString().replace(java.io.File.separatorChar,'/');
            java.nio.file.Files.createFile(table);
            java.nio.file.Files.createFile(toggle);
            assertEquals("None",RootSession.readBoostNode(tablePath));
            try{RootSession.readBoostNode(togglePath);fail();}catch(java.io.IOException expected){}
            java.nio.file.Files.write(table,"100 200".getBytes());
            assertEquals("100 200",RootSession.readBoostNode(tablePath));
            java.nio.file.Files.write(table,"100\t200\n".getBytes());
            assertEquals("Unavailable",RootSession.readBoostNode(tablePath));
        }finally{
            java.nio.file.Files.deleteIfExists(table);
            java.nio.file.Files.deleteIfExists(toggle);
            java.nio.file.Files.deleteIfExists(dir);
        }
    }
    @Test public void shellBoostReadsIsolateOptionalFields()throws Exception{
        org.junit.Assume.assumeTrue(new java.io.File("/bin/sh").canExecute());
        String path="/sys/devices/system/cpu/cpufreq/policy0/scaling_boost_frequencies";
        java.nio.file.Path dir=java.nio.file.Files.createTempDirectory("hydra-boost");
        java.nio.file.Path node=dir.resolve("table");
        String read=RootSession.boostReadCommand(path).replace(path,"table").replace("/system/bin/cat","cat");
        try{
            String[] inputs={null,"","   \n","100 200","100\n200\n","100\t200\n","100\n"};
            String[] expected={"Absent","None","None","100 200","Unavailable","Unavailable","100"};
            for(int i=0;i<inputs.length;i++){
                if(inputs[i]!=null)java.nio.file.Files.write(node,inputs[i].getBytes());
                String cmd=read+"printf '0\\t%s\\n1\\t42\\n' \"$v\"";
                Process p=new ProcessBuilder("/bin/sh","-c",cmd).directory(dir.toFile()).start();
                String raw=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                assertEquals(0,p.waitFor());
                assertArrayEquals(new String[]{expected[i],"42"},RootSession.parseReadBatch(raw,2));
            }
        }finally{
            java.nio.file.Files.deleteIfExists(node);
            java.nio.file.Files.deleteIfExists(dir);
        }
    }
}
