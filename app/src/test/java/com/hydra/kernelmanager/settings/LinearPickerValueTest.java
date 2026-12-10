package com.hydra.kernelmanager.settings;
import org.junit.Test;
import static org.junit.Assert.*;

public class LinearPickerValueTest {
    @Test public void signedBoostAndSingleStepValues(){
        assertEquals(Integer.valueOf(-99),LinearPickerValue.parse("-99",-100,1000,1));
        assertEquals(Integer.valueOf(73),LinearPickerValue.parse("73",0,100,1));
        assertNull(LinearPickerValue.parse("1001",-100,1000,1));
        assertNull(LinearPickerValue.parse("1.2",0,100,1));
    }
    @Test public void utilizationHundredthsRoundTripWithoutRounding(){
        for(int ticks:new int[]{0,1,1234,9999,10000})
            assertEquals(Integer.valueOf(ticks),LinearPickerValue.parse(LinearPickerValue.format(ticks,100),0,10000,100));
        assertNull(LinearPickerValue.parse("12.345",0,10000,100));
        assertNull(LinearPickerValue.parse("100.01",0,10000,100));
    }
    @Test public void invalidOrCompanionBoundValuesRejected(){
        assertNull(LinearPickerValue.parse("50",0,4900,100));
        assertNull(LinearPickerValue.parse("",0,100,1));
        assertNull(LinearPickerValue.parse("1e2",0,100,1));
        assertEquals(Integer.valueOf(4096),LinearPickerValue.parse("4096",0,4096,1));
    }
}
