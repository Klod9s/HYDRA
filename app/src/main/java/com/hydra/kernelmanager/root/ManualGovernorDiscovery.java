// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/** One-shot, read-only root entry point. No socket, service, polling or write API.
 * Its only input is one of three fixed discovery modes. The caller's existing
 * root shell owns execution and the bounded response.
 */
public final class ManualGovernorDiscovery {
    enum Mode { CPU, GOVERNOR, SWITCH }
    private static final String PREFIX="HYDRA_DISCOVERY_V1 ";
    private static final int MAX_OUTPUT=12000;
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

    public static void main(String[] args){
        if(android.os.Process.myUid()!=0 || args.length!=1){System.exit(2);return;}
        try{
            Mode mode=Mode.valueOf(args[0]);
            HardwareSnapshot result=mode==Mode.SWITCH
                    ?DirectGovernorDiscovery.scanAfterSwitch(DirectGovernorDiscovery.FILES)
                    :DirectGovernorDiscovery.scan(DirectGovernorDiscovery.FILES,mode==Mode.GOVERNOR);
            System.out.print(encode(mode,result));
            System.out.flush();
            if(System.out.checkError())System.exit(3);
        }catch(IOException | RuntimeException failure){System.exit(3);}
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
        return path.matches(ROOT+"policy(0|[1-9][0-9]{0,5})/(walt|schedutil)")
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
