// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import com.hydra.kernelmanager.hardware.HardwareSnapshot.Page;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProfileDiscoveryTest {
    private final List<Page> pages=Arrays.asList(Page.GPU,Page.MEMORY,Page.STORAGE);
    @Test public void obsoleteBeforeStartOrDuringReadDoesNotPublishPartialDiscovery(){
        for(int stop=0;stop<=pages.size();stop++){
            final int limit=stop;
            List<Page> visited=new ArrayList<>();
            RootSession.Result result=RootController.discoverProfilePages(HardwareSnapshot.empty(),pages,
                    ()->visited.size()<limit,(previous,page)->{
                        visited.add(page);
                        return new RootSession.Result(RootSession.Status.CONNECTED,"read",HardwareSnapshot.empty());
                    });
            assertEquals(pages.subList(0,limit),visited);
            assertEquals(RootSession.Status.CONNECTED,result.status);
            assertNull(result.snapshot);
        }
    }
    @Test public void currentProfileReadsAllPagesInOrder(){
        List<HardwareSnapshot> reads=new ArrayList<>();
        reads.add(HardwareSnapshot.empty());
        RootSession.Result result=RootController.discoverProfilePages(reads.get(0),pages,()->true,(previous,page)->{
            assertSame(reads.get(reads.size()-1),previous);
            assertEquals(pages.get(reads.size()-1),page);
            reads.add(HardwareSnapshot.empty());
            return new RootSession.Result(RootSession.Status.CONNECTED,"read",reads.get(reads.size()-1));
        });
        assertSame(reads.get(3),result.snapshot);
    }
    @Test public void cancellationCannotMaskTransportLoss(){
        boolean[] current={true};
        RootSession.Result failure=new RootSession.Result(RootSession.Status.DISCONNECTED,"lost");
        assertSame(failure,RootController.discoverProfilePages(HardwareSnapshot.empty(),pages,()->current[0],
                (previous,page)->{current[0]=false;return failure;}));
    }
}
