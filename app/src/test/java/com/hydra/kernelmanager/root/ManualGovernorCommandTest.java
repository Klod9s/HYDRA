// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;
import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class ManualGovernorCommandTest {
    private static class Fake implements ManualGovernorCommand.Access {
        String current="walt";
        int writes;
        boolean deny,failRead,failWrite;
        public String read(String path)throws IOException{
            if(failRead)throw new IOException("denied");
            return path.endsWith("scaling_available_governors")?"walt schedutil":current;
        }
        public boolean write(String path,String value)throws IOException{
            writes++;
            if(deny)return false;
            current=value;
            if(failWrite)throw new IOException("unknown outcome");
            return true;
        }
    }
    private ManualGovernorCommand command()throws IOException{
        return ManualGovernorCommand.parse(ManualGovernorCommand.request(0,"walt","schedutil"));
    }
    @Test public void verifiedWriteUsesTypedTransaction()throws IOException{
        Fake f=new Fake();
        CpuGovernorTransaction.Result r=ManualGovernorCommand.decode(command().execute(f),"walt","schedutil");
        assertEquals(CpuLimitTransaction.Status.APPLIED,r.status);
        assertEquals("schedutil",f.current);assertEquals(1,f.writes);
    }
    @Test public void staleRequestNeverFallsBackOrWrites()throws IOException{
        Fake f=new Fake();f.current="schedutil";
        assertEquals(CpuLimitTransaction.Status.REJECTED,
                ManualGovernorCommand.decode(command().execute(f),"walt","schedutil").status);
        assertEquals(0,f.writes);
    }
    @Test public void onlyProvenPrewriteFailureAllowsFallback()throws IOException{
        Fake f=new Fake();f.failRead=true;
        assertNull(ManualGovernorCommand.decode(command().execute(f),"walt","schedutil"));
        assertEquals(0,f.writes);
        f.failRead=false;f.deny=true;
        assertNull(ManualGovernorCommand.decode(command().execute(f),"walt","schedutil"));
        assertEquals("walt",f.current);
    }
    @Test public void unknownWriteNeverFallsBack()throws IOException{
        Fake f=new Fake();f.failWrite=true;
        assertEquals(CpuLimitTransaction.Status.UNCERTAIN,
                ManualGovernorCommand.decode(command().execute(f),"walt","schedutil").status);
        assertEquals(1,f.writes);
    }
    @Test public void invalidRequestsAndInconsistentRepliesReject()throws IOException{
        for(String raw:new String[]{"GOV -1 walt schedutil","GOV 01 walt schedutil","GOV 0 walt /sys/foo","GOV 0 walt x;id","GOV 0 walt schedutil extra"}){
            try{ManualGovernorCommand.parse(raw);fail(raw);}catch(IOException expected){}
        }
        try{ManualGovernorCommand.decode(ManualGovernorCommand.PREFIX+"APPLIED walt schedutil walt","walt","schedutil");fail();}
        catch(IOException expected){}
    }
}
