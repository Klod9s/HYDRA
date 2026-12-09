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
}
