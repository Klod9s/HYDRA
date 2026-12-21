// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class OnyxCsvTest {
    private static InputStream csv(String body){
        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }
    private static final String META="SESSION INFO\nDevice,\"Test device, model\"\nMode,ROOT\nMeta Kernel,6.1\nSummary\n\"First line\nSecond \"\"quoted\"\" line\"\n\nPERFORMANCE READINGS\n";
    @Test public void readsModernHeaderAndMissingMetrics()throws Exception{
        List<OnyxCsv.Row> rows=new ArrayList<>();
        OnyxCsv.Summary s=OnyxCsv.read(csv(META+
                "Time,Time (ms),App,FPS,Power (W),GPU Load (%),CPU 8 (%),Frame Intervals (ms),Power Valid\n"+
                "00:00,100,\"game, test\",120,-1,50,20,\"8.33;8.34\",1\n"+
                "00:01,1100,\"game, test\",,0,,101,\"\",0\n"+
                "00:02,2100,other,90,-2,40,30,\"\",1\n"),rows::add);
        assertEquals("Test device, model",s.metadata.get("Device"));
        assertEquals("game, test",s.mainApp);
        assertEquals(3,s.samples);assertEquals(2,s.fpsSamples);
        assertEquals(2,s.durationSeconds,0.00001);assertEquals(105,s.averageFps,0.00001);
        assertEquals(-1,rows.get(0).power(),0);assertTrue(Double.isNaN(rows.get(1).power()));
        assertTrue(Double.isNaN(rows.get(1).nonnegative("FPS")));
        assertTrue(Double.isNaN(rows.get(1).percent("CPU 8 (%)")));
        assertEquals("8.33;8.34",rows.get(0).text("Frame Intervals (ms)"));
        assertEquals(20,rows.get(0).percent("CPU 8 (%)"),0);
    }
    @Test public void readsLegacyTimesAndSignedPowerWithoutInventingData()throws Exception{
        List<OnyxCsv.Row> rows=new ArrayList<>();
        OnyxCsv.Summary s=OnyxCsv.read(csv(META+"Time,App,FPS,Power (W),Seconds per 1% drain\r\n"+
                "01:00,game,0,-1,10\r\n01:01,game,60,-2,20"),rows::add);
        assertEquals(1,s.durationSeconds,0);assertEquals(30,s.averageFps,0);
        assertTrue(Double.isNaN(rows.get(0).power()));assertEquals(-2,rows.get(1).power(),0);
        assertFalse(rows.get(0).hasColumn("GPU Load (%)"));
    }
    @Test public void rejectsOutOfOrderRowsAndKeepsMissingFpsUnavailable()throws Exception{
        OnyxCsv.Summary s=OnyxCsv.read(csv(META+"Time,App,FPS\n00:02,app,\n00:01,app,120\n00:03,app,-1\n"),null);
        assertEquals(2,s.samples);assertEquals(1,s.invalidRows);assertEquals(0,s.fpsSamples);
        assertTrue(Double.isNaN(s.averageFps));
    }
    @Test(expected=IOException.class) public void rejectsArbitraryCsv()throws Exception{
        OnyxCsv.read(csv("Time,App,FPS\n0,game,60\n"),null);
    }
    @Test(expected=IOException.class) public void rejectsEmptySession()throws Exception{
        OnyxCsv.read(csv(META+"Time,App,FPS\n"),null);
    }
    @Test(expected=IOException.class) public void rejectsBrokenQuotedRecord()throws Exception{
        OnyxCsv.read(csv(META+"Time,App,FPS\n0,\"app,60\n"),null);
    }
    @Test(expected=IOException.class) public void rejectsDuplicateColumns()throws Exception{
        OnyxCsv.read(csv(META+"Time,App,FPS,fps\n0,app,60,60\n"),null);
    }
    @Test(expected=IOException.class) public void rejectsOversizedRecord()throws Exception{
        char[] huge=new char[300000];Arrays.fill(huge,'x');
        OnyxCsv.read(csv(META+"Time,App,FPS\n0,"+new String(huge)+",60\n"),null);
    }
    @Test public void unavailableCellsKeepNumericSemantics()throws Exception{
        List<OnyxCsv.Row> rows=new ArrayList<>();
        OnyxCsv.read(csv(META+"Time,App,FPS,GPU Load (%),CPU 0 (%)\n"+
                "0,game,60,Unavailable,N/A\n1,game,60,-, 12.5 \n"+
                "2,game,60,1e2,NaN\n"),rows::add);
        assertTrue(Double.isNaN(rows.get(0).number("GPU Load (%)")));
        assertTrue(Double.isNaN(rows.get(0).number("CPU 0 (%)")));
        assertTrue(Double.isNaN(rows.get(1).number("gpu load (%)")));
        assertEquals(12.5,rows.get(1).percent("cpu 0 (%)"),0);
        assertEquals(100,rows.get(2).percent("GPU Load (%)"),0);
        assertTrue(Double.isNaN(rows.get(2).number("CPU 0 (%)")));
        assertTrue(Double.isNaN(rows.get(2).number("Absent")));
    }
    @Test(expected=IOException.class) public void rejectsTooManyColumnsEvenAtEof()throws Exception{
        StringBuilder body=new StringBuilder(META+"Time,App,FPS");
        for(int i=0;i<254;i++)body.append(",Extra ").append(i);
        OnyxCsv.read(csv(body.toString()),null);
    }

    @Test public void auditIndexedReadersMatchNamedReadersWithReorderedColumns()throws Exception{
        List<OnyxCsv.Row> rows=new ArrayList<>();
        OnyxCsv.read(csv(META+"Power Valid,FPS,App,Time,CPU 3 (%),Power (W),Time (ms)\n"
                +"1,60,game,00:00,42,-1,100\n"
                +"0,90,game,00:01,N/A,-2,1100\n"),rows::add);
        assertEquals(2,rows.size());
        for(OnyxCsv.Row row:rows){
            assertEquals(row.number("FPS"),row.number(row.columnIndex("fps")),0);
            assertEquals(row.percent("CPU 3 (%)"),row.percent(row.columnIndex("cpu 3 (%)")),0);
            assertEquals(row.power(),row.power(row.columnIndex("Power (W)"),row.columnIndex("Power Valid")),0);
            assertEquals(row.text("App"),row.text(row.columnIndex("app")));
            assertTrue(Double.isNaN(row.number(row.columnIndex("missing"))));
        }
        assertEquals(-1,rows.get(0).power(),0);
        assertTrue(Double.isNaN(rows.get(1).power()));
    }
    @Test public void quotedTextAndLookaheadSurviveBufferRefills()throws Exception{
        String prefix=META+"Time,App,FPS,Notes\r\n00:00,game,60,\"";
        for(int offset=-2;offset<=2;offset++){
            String pad="a".repeat(8192-prefix.length()+offset);
            List<OnyxCsv.Row> rows=new ArrayList<>();
            OnyxCsv.read(csv(prefix+pad+"\"\"x\"\r00:01,game,61,\"ok\""),rows::add);
            assertEquals(pad+"\"x",rows.get(0).text("Notes"));
            assertEquals("ok",rows.get(1).text("Notes"));
        }
    }

    @Test public void numericCellsMatchPlatformParsingBitForBit(){
        for(String token:new String[]{"0","-0.0","+.75","3.","  -0.125  ","999999999999999",
                "0.00000000000001","99999999999999.9","1.234567890123456789","-5e-324",
                "0x1.8p1","42f","NaN","-Infinity","1e500","1.2.3","-","N/A","Unavailable",""}){
            OnyxCsv.Row row=new OnyxCsv.Row(Collections.singletonMap("fps",0),
                    Collections.singletonList(token),0,true,1);
            double expected;
            try{expected=Double.parseDouble(token);}
            catch(NumberFormatException invalid){expected=Double.NaN;}
            if(!Double.isFinite(expected))expected=Double.NaN;
            assertEquals(token,Double.doubleToLongBits(expected),Double.doubleToLongBits(row.number("FPS")));
            assertEquals(token,Double.doubleToLongBits(expected),Double.doubleToLongBits(row.number(0)));
        }
    }
}
