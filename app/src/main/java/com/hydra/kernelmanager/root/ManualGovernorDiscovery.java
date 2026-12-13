// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Root entry point with a bounded private stdin/stdout protocol.
 * Fixed discovery and typed modern CPU governor operations only. Idle or orphaned helpers exit.
 */
public final class ManualGovernorDiscovery {
    enum Mode { CPU, GOVERNOR, SWITCH }
    private static final String PREFIX="HYDRA_DISCOVERY_V1 ";
    // Direct discovery already bounds its rows to 64 KiB. Allow space
    // for the framing header/footer and use the same bound on both ends.
    static final int MAX_OUTPUT=65536+256;
    private static final String ROOT="/sys/devices/system/cpu/cpufreq/";
    private ManualGovernorDiscovery(){}

    static boolean validApk(String apk){
        return apk!=null && apk.matches("/[A-Za-z0-9_./~+=-]{1,1024}\\.apk")
                && !apk.contains("/../") && !apk.contains("/./") && !apk.contains("//");
    }

    static String command(String apk,Mode mode){
        if(!validApk(apk) || mode==null)throw new IllegalArgumentException("Invalid discovery launch");
        return "CLASSPATH='"+apk+"' /system/bin/app_process /system/bin --nice-name=hydra_manual_scan "
                +ManualGovernorDiscovery.class.getName()+" "+mode.name();
    }

    static final long IDLE_SECONDS=30;
    static final String UNSUPPORTED="HYDRA_DISCOVERY_UNSUPPORTED";
    static String sessionCommand(String apk){
        if(!validApk(apk))throw new IllegalArgumentException("Invalid discovery launch");
        return "CLASSPATH='"+apk+"' exec /system/bin/app_process /system/bin --nice-name=hydra_manual_scan "
                +ManualGovernorDiscovery.class.getName()+" SESSION";
    }

    private static HardwareSnapshot scan(Mode mode)throws IOException{
        return mode==Mode.SWITCH
                ?DirectGovernorDiscovery.scanAfterSwitch(DirectGovernorDiscovery.FILES)
                :DirectGovernorDiscovery.scan(DirectGovernorDiscovery.FILES,mode==Mode.GOVERNOR);
    }

    public static void main(String[] args){
        if(android.os.Process.myUid()!=0 || args.length!=1){System.exit(2);return;}
        if("SESSION".equals(args[0])){
            // A single cancellable deadline, not a polling loop. It also
            // bounds orphan lifetime if a root manager retains the input pipe.
            java.util.concurrent.ScheduledThreadPoolExecutor timeout=
                    new java.util.concurrent.ScheduledThreadPoolExecutor(1,r->{
                        Thread t=new Thread(r,"HydraManualIdle");t.setDaemon(true);return t;
                    });
            timeout.setRemoveOnCancelPolicy(true);
            try{
                serve(new java.io.InputStreamReader(System.in,java.nio.charset.StandardCharsets.UTF_8),
                        new java.io.OutputStreamWriter(System.out,java.nio.charset.StandardCharsets.UTF_8),
                        ManualGovernorDiscovery::scan,timeout,command->command.execute(new ManualGovernorCommand.Access(){
                            public String read(String path)throws IOException{return DirectKernelIo.read(path);}
                            public boolean write(String path,String value)throws IOException{return DirectKernelIo.write(path,value);}
                        }));
            }catch(IOException | RuntimeException failure){System.exit(3);}
            finally{timeout.shutdownNow();}
            return;
        }
        // Retain the old one-shot entry point for protocol compatibility.
        try{
            Mode mode=Mode.valueOf(args[0]);
            System.out.print(encode(mode,scan(mode)));
            System.out.flush();
            if(System.out.checkError())System.exit(3);
        }catch(IOException | RuntimeException failure){System.exit(3);}
    }

    interface Scanner { HardwareSnapshot scan(Mode mode)throws IOException; }
    interface Governor { String execute(ManualGovernorCommand command); }

    static void serve(java.io.Reader input,java.io.Writer output,Scanner scanner,
            java.util.concurrent.ScheduledExecutorService timeout)throws IOException{
        serve(input,output,scanner,timeout,null);
    }

    static void serve(java.io.Reader input,java.io.Writer output,Scanner scanner,
            java.util.concurrent.ScheduledExecutorService timeout,Governor governor)throws IOException{
        for(;;){
            java.util.concurrent.ScheduledFuture<?> idle=timeout.schedule(()->System.exit(0),
                    IDLE_SECONDS,java.util.concurrent.TimeUnit.SECONDS);
            String request;
            try{request=readRequest(input);}finally{idle.cancel(false);}
            if(request==null || "QUIT".equals(request))return;
            java.util.concurrent.ScheduledFuture<?> deadline=timeout.schedule(()->System.exit(3),
                    10,java.util.concurrent.TimeUnit.SECONDS);
            try{
                String response;
                if(request.startsWith("GOV ")){
                    if(governor==null)throw new IOException("Governor operation unavailable");
                    response=governor.execute(ManualGovernorCommand.parse(request))+"\n";
                }else{
                    Mode mode;
                    try{mode=Mode.valueOf(request);}
                    catch(IllegalArgumentException invalid){throw new IOException("Invalid discovery request");}
                    try{response=encode(mode,scanner.scan(mode));}
                    catch(IOException | RuntimeException unavailable){
                        // Logcat only: stdout/stderr are reserved for the framed protocol.
                        try{android.util.Log.i("HydraPerf","Manual "+mode+" discovery rejected: "+
                                unavailable.getClass().getSimpleName()+" / "+unavailable.getMessage());}
                        catch(RuntimeException ignored){} // Host JVM unit tests.
                        response=UNSUPPORTED+"\n";
                    }
                }
                output.write(response);
                output.flush();
            }finally{deadline.cancel(false);}
        }
    }

    static String readRequest(java.io.Reader input)throws IOException{
        StringBuilder line=new StringBuilder();
        for(int ch;(ch=input.read())!=-1;){
            if(ch=='\n'){
                String request=line.toString();
                if(request.startsWith("GOV "))ManualGovernorCommand.parse(request);
                else if(!request.matches("[A-Z]{1,16}"))throw new IOException("Invalid discovery request");
                return request;
            }
            if(line.length()>=144 || !(ch==' ' || ch=='_' || ch=='-' ||
                    ch>='A' && ch<='Z' || ch>='a' && ch<='z' || ch>='0' && ch<='9'))
                throw new IOException("Invalid discovery request");
            line.append((char)ch);
        }
        if(line.length()!=0)throw new IOException("Incomplete discovery request");
        return null;
    }

    static String encode(Mode mode,HardwareSnapshot snapshot)throws IOException{
        if(snapshot==null || snapshot.cpu.isEmpty())throw new IOException("No modern CPU policies");
        StringBuilder rows=new StringBuilder(PREFIX+mode.name()+"\n");
        int count=append(rows,"CPU",snapshot.cpu,mode);
        if(mode!=Mode.CPU)count+=append(rows,"SCHED",snapshot.scheduling,mode);
        rows.append("END ").append(count).append('\n');
        if(rows.length()>MAX_OUTPUT)throw new IOException("Discovery response too large");
        return rows.toString();
    }

    private static int append(StringBuilder out,String group,List<HardwareSnapshot.Device> devices,Mode mode)throws IOException{
        int count=0;
        for(HardwareSnapshot.Device d:devices){
            if(!allowed(group,d.path,mode))throw new IOException("Unexpected discovery path");
            for(Map.Entry<String,String> field:d.fields.entrySet()){
                String key=field.getKey(),value=field.getValue();
                if(!key.matches("[A-Za-z0-9_]{1,64}") || !singleLine(value))
                    throw new IOException("Unexpected discovery value");
                out.append(group).append('\t').append(d.path).append('\t')
                        .append(key).append('\t').append(value).append('\n');
                if(out.length()>MAX_OUTPUT)throw new IOException("Discovery response too large");
                count++;
            }
        }
        return count;
    }
    private static boolean singleLine(String value){
        return value!=null && !value.trim().isEmpty() && value.indexOf('\n')<0
                && value.indexOf('\r')<0 && value.indexOf('\t')<0;
    }
    private static boolean allowed(String group,String path,Mode mode){
        if("CPU".equals(group))return path.matches(ROOT+"policy(0|[1-9][0-9]{0,5})");
        if(!"SCHED".equals(group) || mode==Mode.CPU)return false;
        return path.matches(ROOT+"policy(0|[1-9][0-9]{0,5})/(walt|schedutil|conservative)")
                || (ROOT+"conservative").equals(path)
                || (ROOT+"schedutil").equals(path)
                || (mode==Mode.SWITCH && (ROOT+"walt").equals(path));
    }

    static HardwareSnapshot decode(Mode mode,String output)throws IOException{
        if(output==null || output.length()>MAX_OUTPUT+2)throw new IOException("Invalid discovery response");
        String[] lines=output.trim().split("\\n",-1);
        if(lines.length<3 || !(PREFIX+mode.name()).equals(lines[0])
                || !("END "+(lines.length-2)).equals(lines[lines.length-1]))
            throw new IOException("Incomplete discovery response");
        StringBuilder rows=new StringBuilder();
        java.util.Set<String> seen=new java.util.HashSet<>();
        for(int i=1;i<lines.length-1;i++){
            String[] row=lines[i].split("\\t",4);
            if(row.length!=4 || !allowed(row[0],row[1],mode)
                    || !row[2].matches("[A-Za-z0-9_]{1,64}") || !singleLine(row[3])
                    || !seen.add(row[0]+"\t"+row[1]+"\t"+row[2]))
                throw new IOException("Invalid discovery row");
            rows.append(lines[i]).append('\n');
        }
        HardwareSnapshot snapshot=HardwareSnapshot.parse(rows.toString());
        if(snapshot.cpu.isEmpty())throw new IOException("No CPU discovery rows");
        for(HardwareSnapshot.Device d:snapshot.cpu)
            if(!"cpufreq".equals(d.value("interface")))throw new IOException("Missing CPU interface");
        return snapshot;
    }
}
