// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Separate, serialized typed channel. Never desynchronizes the root shell. */
final class ManualDiscoveryClient implements AutoCloseable {
    private final Process process;
    private final BufferedWriter input;
    private final ArrayBlockingQueue<Reply> replies=new ArrayBlockingQueue<>(2);
    private final Thread reader,stderrReader;
    private static final int MAX_REPLY=ManualGovernorDiscovery.MAX_OUTPUT+2;
    private static final class Reply {
        final String frame;
        Reply(String frame){this.frame=frame;}
    }
    ManualDiscoveryClient(String apk)throws IOException{
        this(new ProcessBuilder("su","-c",ManualGovernorDiscovery.sessionCommand(apk)).start());
    }
    ManualDiscoveryClient(Process process){
        this.process=process;
        input=new BufferedWriter(new OutputStreamWriter(process.getOutputStream(),StandardCharsets.UTF_8));
        stderrReader=new Thread(this::drainErrors,"HydraManualDiscoveryStderr");
        stderrReader.setDaemon(true);stderrReader.start();
        reader=new Thread(this::read,"HydraManualDiscoveryReader");
        reader.setDaemon(true);reader.start();
    }
    private void drainErrors(){
        try(InputStream err=process.getErrorStream()){
            byte[] buf=new byte[1024];
            while(err.read(buf)!=-1){}
        }catch(IOException ignored){}
    }
    boolean alive(){return process.isAlive() && reader.isAlive();}
    HardwareSnapshot scan(ManualGovernorDiscovery.Mode mode)throws IOException{
        String frame=request(mode.name());
        if(ManualGovernorDiscovery.UNSUPPORTED.equals(frame))return null;
        return ManualGovernorDiscovery.decode(mode,frame);
    }
    CpuGovernorTransaction.Result governor(int policy,String expected,String requested)throws IOException{
        return ManualGovernorCommand.decode(request(ManualGovernorCommand.request(policy,expected,requested)),expected,requested);
    }
    private String request(String command)throws IOException{
        if(!alive())throw new IOException("Discovery helper exited");
        input.write(command);input.newLine();input.flush();
        Reply reply;
        try{reply=replies.poll(5000,TimeUnit.MILLISECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("Discovery interrupted",e);}
        if(reply==null || reply.frame==null)throw new IOException("Discovery helper timed out or exited");
        return reply.frame;
    }
    private void read(){
        try(Reader stream=new BufferedReader(new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8))){
            StringBuilder frame=new StringBuilder(),line=new StringBuilder();
            for(int ch;(ch=stream.read())!=-1;){
                if(ch=='\r')continue;
                if(frame.length()+line.length()>=MAX_REPLY)throw new IOException("Discovery frame too large");
                if(ch!='\n'){line.append((char)ch);continue;}
                String value=line.toString();line.setLength(0);
                if(frame.length()==0 && (ManualGovernorDiscovery.UNSUPPORTED.equals(value)
                        || value.startsWith(ManualGovernorCommand.PREFIX))){
                    replies.put(new Reply(value));continue;
                }
                if(frame.length()==0 && !value.startsWith("HYDRA_DISCOVERY_V1 "))
                    throw new IOException("Unexpected discovery response");
                frame.append(value).append('\n');
                if(value.startsWith("END ")){
                    replies.put(new Reply(frame.toString()));frame.setLength(0);
                }
            }
        }catch(IOException ignored){}
        catch(InterruptedException e){Thread.currentThread().interrupt();}
        finally{replies.offer(new Reply(null));}
    }
    @Override public void close(){
        reader.interrupt();
        stderrReader.interrupt();
        try{process.destroyForcibly();}catch(RuntimeException ignored){}
        // Never flush a partially written command into a failing helper.
        try{process.getOutputStream().close();}catch(IOException ignored){}
        try{process.getInputStream().close();}catch(IOException ignored){}
        try{process.getErrorStream().close();}catch(IOException ignored){}
    }
}
