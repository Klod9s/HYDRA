// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Bounded streaming reader for ONYX's saved CSV format, including legacy headers.
 * No fabricated readings; absent/invalid numeric cells are NaN.
 */
public final class OnyxCsv {
    public static final long MAX_BYTES=20L*1024*1024;
    private static final int MAX_RECORD=256*1024,MAX_COLUMNS=256,MAX_ROWS=250000;
    public interface RowConsumer { void accept(Row row) throws IOException; }
    public static final class Summary {
        public final Map<String,String> metadata;
        public final int samples,invalidRows,fpsSamples;
        public final double durationSeconds,averageFps;
        public final String mainApp;
        Summary(Map<String,String> metadata,int samples,int invalidRows,int fpsSamples,
                double durationSeconds,double averageFps,String mainApp){
            this.metadata=Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
            this.samples=samples;this.invalidRows=invalidRows;this.fpsSamples=fpsSamples;
            this.durationSeconds=durationSeconds;this.averageFps=averageFps;this.mainApp=mainApp;
        }
    }
    public static final class Row {
        private final Map<String,Integer> columns;
        private final List<String> values;
        public final double seconds;
        public final boolean preciseTime;
        /** Physical data record ordinal, including rejected rows. */
        public final int record;
        Row(Map<String,Integer> columns,List<String> values,double seconds,boolean preciseTime,int record){
            this.columns=columns;this.values=values;this.seconds=seconds;
            this.preciseTime=preciseTime;this.record=record;
        }
        public Set<String> columnNames(){return Collections.unmodifiableSet(columns.keySet());}
        int columnIndex(String name){
            Integer i=columns.get(name.toLowerCase(Locale.ROOT));
            return i==null?-1:i;
        }
        String text(int i){
            return i<0 || i>=values.size()?"":values.get(i).trim();
        }
        double number(int i){return parseNumber(text(i));}
        double nonnegative(int i){double n=number(i);return n>=0?n:Double.NaN;}
        double percent(int i){double n=nonnegative(i);return n<=100?n:Double.NaN;}
        double power(int powerIdx,int validIdx){
            double p=number(powerIdx);
            if(!Double.isFinite(p))return Double.NaN;
            String valid=text(validIdx);
            if(!valid.isEmpty())return "1".equals(valid)?p:Double.NaN;
            return p==-1?Double.NaN:p;
        }
        static boolean missing(String value){
            return value.isEmpty()||"Unavailable".equalsIgnoreCase(value)||"N/A".equalsIgnoreCase(value)||"-".equals(value);
        }
        private static double parseNumber(String value){
            return missing(value)?Double.NaN:parseNumber(value,0,value.length());
        }
        // Parse common ONYX decimals directly from a cell or a frame interval.
        // With at most 15 digits, both operands are exact doubles before the single division.
        static double parseNumber(String value,int start,int end){
            if(start>=end)return Double.NaN;
            int i=start;
            char first=value.charAt(i);
            boolean negative=first=='-';
            if(negative || first=='+')i++;
            long mantissa=0,scale=1;
            int digits=0;
            boolean decimal=false;
            for(;i<end;i++){
                char c=value.charAt(i);
                if(c>='0' && c<='9'){
                    if(++digits>15)break;
                    mantissa=mantissa*10+(c-'0');
                    if(decimal)scale*=10;
                }else if(c=='.' && !decimal)decimal=true;
                else break;
            }
            if(i==end && digits>0){
                double n=(double)mantissa/scale;
                return negative?-n:n;
            }
            // Preserve platform rounding and syntax for long, scientific and legacy values.
            try{
                double n=Double.parseDouble(value.substring(start,end));
                return Double.isFinite(n)?n:Double.NaN;
            }catch(NumberFormatException e){return Double.NaN;}
        }
        public String text(String name){
            Integer i=columns.get(name.toLowerCase(Locale.ROOT));
            return i==null || i>=values.size()?"":values.get(i).trim();
        }
        public boolean hasColumn(String name){return columns.containsKey(name.toLowerCase(Locale.ROOT));}
        public double number(String name){return parseNumber(text(name));}
        public double nonnegative(String name){
            double n=number(name);return n>=0?n:Double.NaN;
        }
        public double percent(String name){
            double n=nonnegative(name);return n<=100?n:Double.NaN;
        }
        public double power(){
            return power(columnIndex("Power (W)"),columnIndex("Power Valid"));
        }
    }

    private OnyxCsv(){}
    /** Does not close the caller's stream. Rows are delivered in file order. */
    public static Summary read(InputStream input,RowConsumer consumer)throws IOException{
        if(input==null)throw new IOException("Session unavailable");
        CsvReader csv=new CsvReader(new InputStreamReader(new LimitedInput(input),StandardCharsets.UTF_8));
        Map<String,String> metadata=new LinkedHashMap<>();
        List<String> cells=csv.next();
        if(cells==null || cells.size()!=1 || !"\uFEFFSESSION INFO".equals(cells.get(0))
                && !"SESSION INFO".equals(cells.get(0)))throw new IOException("Not an ONYX session");
        boolean marker=false;
        for(int i=0;i<512 && (cells=csv.next())!=null;i++){
            if(cells.size()==1 && "PERFORMANCE READINGS".equals(cells.get(0))){marker=true;break;}
            if(cells.size()==2 && (Arrays.asList("Device","Android","Mode").contains(cells.get(0))
                    || cells.get(0).startsWith("Meta "))){
                if(cells.get(0).length()<=128 && cells.get(1).length()<=4096)
                    metadata.put(cells.get(0),cells.get(1));
            }
        }
        if(!marker || (cells=csv.next())==null)throw new IOException("Missing performance readings");
        Map<String,Integer> columns=new HashMap<>();
        for(int i=0;i<cells.size();i++){
            String key=cells.get(i).trim().toLowerCase(Locale.ROOT);
            if(key.isEmpty() || columns.put(key,i)!=null)throw new IOException("Invalid session header");
        }
        if(!columns.containsKey("time") || !columns.containsKey("app") || !columns.containsKey("fps"))
            throw new IOException("Unsupported ONYX session header");
        Integer timeMsObj=columns.get("time (ms)");
        int timeMsCol=timeMsObj==null?-1:timeMsObj;
        int timeCol=columns.get("time"),fpsCol=columns.get("fps"),appCol=columns.get("app");
        int count=0,bad=0,fpsCount=0,seen=0;
        double first=Double.NaN,last=Double.NaN,fpsSum=0;
        Map<String,Integer> apps=new LinkedHashMap<>();
        while((cells=csv.next())!=null){
            if(++seen>MAX_ROWS)throw new IOException("Too many samples");
            if(cells.size()==1 && cells.get(0).trim().isEmpty())continue;
            if(cells.size()>columns.size() || cells.size()<fpsCol+1){bad++;continue;}
            double timeMs=timeMsCol>=0 && timeMsCol<cells.size()?Row.parseNumber(cells.get(timeMsCol).trim()):Double.NaN;
            double time=timeMs>=0?timeMs/1000.0:Double.NaN;
            boolean precise=Double.isFinite(time);
            if(!precise)time=elapsed(timeCol<cells.size()?cells.get(timeCol).trim():"");
            if(!Double.isFinite(time) || time<0 || (Double.isFinite(last) && time<last)){bad++;continue;}
            if(count==0)first=time;
            last=time;count++;
            Row row=new Row(columns,cells,time,precise,seen);
            double fps=row.nonnegative(fpsCol);
            if(Double.isFinite(fps) && fps<=10000){fpsCount++;fpsSum+=fps;}
            String app=row.text(appCol);
            if(!app.isEmpty() && app.length()<=256 && (apps.containsKey(app) || apps.size()<1024))
                apps.put(app,apps.getOrDefault(app,0)+1);
            if(consumer!=null)consumer.accept(row);
        }
        if(count==0)throw new IOException("No valid performance samples");
        String main="";int maximum=0;
        for(Map.Entry<String,Integer> app:apps.entrySet())
            if(app.getValue()>maximum){main=app.getKey();maximum=app.getValue();}
        return new Summary(metadata,count,bad,fpsCount,last-first,fpsCount==0?Double.NaN:fpsSum/fpsCount,main);
    }
    private static double elapsed(String s){
        try{
            String[] p=s.split(":",-1);
            if(p.length>3)return Double.NaN;
            double result=0;
            for(int i=0;i<p.length;i++){
                double n=Row.parseNumber(p[i].trim());
                if(!Double.isFinite(n) || n<0 || (i>0 && n>=60))return Double.NaN;
                result=result*60+n;
            }
            return result;
        }catch(NumberFormatException e){return Double.NaN;}
    }
    private static final class LimitedInput extends FilterInputStream{
        long count;
        LimitedInput(InputStream in){super(in);}
        private void add(int n)throws IOException{if(n>0 && (count+=n)>MAX_BYTES)throw new IOException("Session exceeds 20 MB");}
        @Override public int read()throws IOException{int v=in.read();if(v>=0)add(1);return v;}
        @Override public int read(byte[] b,int off,int len)throws IOException{int n=in.read(b,off,len);add(n);return n;}
    }
    /** RFC-style quoted cells, doubled quotes, and multiline summary records. */
    private static final class CsvReader {
        private final Reader in;
        private final char[] buffer=new char[8192];
        private int position,limit;
        CsvReader(Reader in){this.in=in;}
        private int read()throws IOException{
            if(position>=limit){
                if(limit<0)return -1;
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Session read cancelled");
                limit=in.read(buffer);
                position=0;
                if(limit<0)return -1;
            }
            return buffer[position++];
        }
        // Lookahead only consumes one character, even across a buffer refill.
        private void unread(){position--;}
        List<String> next()throws IOException{
            List<String> cells=new ArrayList<>();
            StringBuilder cell=new StringBuilder();
            boolean quoted=false,closed=false,started=false;
            int length=0;
            for(;;){
                int c=read();
                if(c==-1){
                    if(quoted)throw new IOException("Unclosed CSV quote");
                    if(!started)return null;
                    cells.add(cell.toString());
                    if(cells.size()>MAX_COLUMNS)throw new IOException("Too many CSV columns");
                    return cells;
                }
                started=true;
                if(++length>MAX_RECORD)throw new IOException("CSV record too large");
                if(quoted){
                    if(c=='"'){
                        int n=read();
                        if(n=='"'){cell.append('"');if(++length>MAX_RECORD)throw new IOException("CSV record too large");}
                        else{quoted=false;closed=true;if(n!=-1)unread();}
                    }else cell.append((char)c);
                    continue;
                }
                if(c==',' || c=='\r' || c=='\n'){
                    cells.add(cell.toString());
                    if(cells.size()>MAX_COLUMNS)throw new IOException("Too many CSV columns");
                    if(c!=','){
                        if(c=='\r'){int n=read();if(n!=-1 && n!='\n')unread();}
                        return cells;
                    }
                    cell.setLength(0);closed=false;continue;
                }
                if(closed)throw new IOException("Unexpected text after CSV quote");
                if(c=='"'){
                    if(cell.length()!=0)throw new IOException("Unexpected CSV quote");
                    quoted=true;
                }else cell.append((char)c);
            }
        }
    }
}
