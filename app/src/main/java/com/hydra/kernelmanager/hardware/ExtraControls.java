// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.*;

/** Capability-gated controls. Persistent profile eligibility is explicitly restricted. */
public final class ExtraControls {
    private ExtraControls(){}
    public static final String BASE="/hydra/extras";
    private static final String NET="/proc/sys/net/ipv4/", KSM="/sys/kernel/mm/ksm/";
    public enum Kind { BOOLEAN, INTEGER, CHOICE, TCP, SELINUX, DOZE, READ_ONLY }
    public static final class Spec {
        public final String id,group,label,path,warning;
        public final Kind kind;
        public final int min,max;
        public final List<String> choices;
        Spec(String id,String group,String label,String path,Kind kind,int min,int max,String warning,String... choices){
            this.id=id;this.group=group;this.label=label;this.path=path;this.kind=kind;this.min=min;this.max=max;
            this.warning=warning;this.choices=Collections.unmodifiableList(Arrays.asList(choices));
        }
    }
    private static final List<Spec> CATALOG=new ArrayList<>();
    private static void add(String id,String group,String title,String path,Kind kind,int min,int max,String warning,String... choices){
        CATALOG.add(new Spec(id,group,title,path,kind,min,max,warning,choices));
    }
    private static void bool(String id,String group,String title,String path,String warning){
        add(id,group,title,path,Kind.BOOLEAN,0,1,warning);
    }
    private static void number(String id,String group,String title,String path,int min,int max,String warning){
        add(id,group,title,path,Kind.INTEGER,min,max,warning);
    }
    private static void read(String id,String group,String title,String path){
        add(id,group,title,path,Kind.READ_ONLY,0,0,"");
    }
    static {
        String n="Network",m="Miscellaneous",mem="Memory & KSM",w="Wakelocks",display="Display",sound="Sound",g="Gestures & haptics",power="Power";
        String net="Affects TCP connections; may reduce connectivity or throughput. Does not guarantee lower gaming latency.";
        add("tcp",n,"TCP congestion control",NET+"tcp_congestion_control",Kind.TCP,0,0,net);
        bool("window",n,"TCP window scaling",NET+"tcp_window_scaling",net);
        bool("sack",n,"TCP selective ACK",NET+"tcp_sack",net);
        bool("dsack",n,"TCP duplicate SACK",NET+"tcp_dsack",net);
        bool("slowstart",n,"TCP slow start after idle",NET+"tcp_slow_start_after_idle",net);
        add("timestamps",n,"TCP timestamps",NET+"tcp_timestamps",Kind.CHOICE,0,0,net,"0","1","2");
        add("ecn",n,"TCP ECN",NET+"tcp_ecn",Kind.CHOICE,0,0,net,"0","1","2");
        add("fastopen",n,"TCP Fast Open",NET+"tcp_fastopen",Kind.CHOICE,0,0,net,"0","1","2","3");
        read("rmem",n,"TCP receive buffer",NET+"tcp_rmem");
        read("wmem",n,"TCP send buffer",NET+"tcp_wmem");
        for(String iface:new String[]{"wlan0","wlan1","eth0","rmnet0","rmnet_data0","rmnet_data1","ccmni0","ccmni1"})
            number("tx_"+iface,n,iface+" transmit queue","/sys/class/net/"+iface+"/tx_queue_len",0,10000,net);
        add("selinux",m,"SELinux","/sys/fs/selinux/enforce",Kind.SELINUX,0,1,
                "Permissive disables SELinux policy enforcement across Android and significantly weakens device security. Runtime only; Enforcing is recommended.");
        add("doze_light",m,"Light Doze","light",Kind.DOZE,0,1,"Disabling Doze can increase background battery drain.");
        add("doze_deep",m,"Deep Doze","deep",Kind.DOZE,0,1,"Disabling Doze can increase background battery drain.");
        add("printk",m,"Userspace kernel logging","/proc/sys/kernel/printk_devkmsg",Kind.CHOICE,0,0,
                "Changing logging can affect troubleshooting and performance.","ratelimit","on","off");
        read("printk_levels",m,"Kernel log levels","/proc/sys/kernel/printk");
        bool("logger",m,"Kernel logger","/sys/module/logger/parameters/enabled","Disabling logging can hide useful diagnostics.");
        bool("logger_mode",m,"Logger mode","/sys/kernel/logger_mode/logger_mode","Disabling logging can hide useful diagnostics.");
        read("entropy",m,"Available entropy","/proc/sys/kernel/random/entropy_avail");
        bool("leases",m,"Filesystem leases","/proc/sys/fs/leases-enable","Changing filesystem lease behavior can affect applications.");
        number("lease_break",m,"Lease break time (s)","/proc/sys/fs/lease-break-time",1,300,"Changes filesystem lease timing.");
        bool("workqueue",power,"Power-efficient workqueues","/sys/module/workqueue/parameters/power_efficient","Can change work scheduling latency and power use.");
        // Data-integrity controls are observations rather than unsafe write shortcuts.
        read("fsync",m,"Filesystem sync","/sys/module/sync/parameters/fsync_enabled");
        read("fsync_alt",m,"Filesystem sync (vendor)","/sys/devices/virtual/misc/fsynccontrol/fsync_enabled");
        read("dyn_fsync",m,"Dynamic fsync","/sys/kernel/dyn_fsync/Dyn_fsync_active");
        read("wireguard",n,"WireGuard version","/sys/module/wireguard/version");
        bool("ksm",mem,"Kernel samepage merging",KSM+"run","KSM trades CPU time for memory savings; this does not request forced unmerge.");
        number("ksm_sleep",mem,"KSM sleep (ms)",KSM+"sleep_millisecs",20,10000,"More frequent scans may increase CPU use.");
        number("ksm_pages",mem,"KSM pages to scan",KSM+"pages_to_scan",1,4096,"More pages per scan may increase CPU use.");
        read("ksm_shared",mem,"KSM pages shared",KSM+"pages_shared");
        read("ksm_sharing",mem,"KSM pages sharing",KSM+"pages_sharing");
        bool("uksm",mem,"UKSM","/sys/kernel/mm/uksm/run","Can change memory use and CPU overhead.");
        read("boeffla",w,"Boeffla wakelock block list","/sys/devices/virtual/misc/boeffla_wakelock_blocker/wakelock_blocker");
        read("wlan_wake",w,"WLAN wake control","/sys/module/wakeup/parameters/enable_wlan_wake_ws");
        read("ipa_wake",w,"IPA wake control","/sys/module/wakeup/parameters/enable_ipa_ws");
        String color="Display calibration is driver-dependent. Incorrect settings may distort colors.";
        for(String channel:new String[]{"red","green","blue"})
            number("kcal_"+channel,display,"KCAL "+channel,"/sys/module/msm_drm/parameters/kcal_"+channel,0,256,color);
        read("kcal_rgb",display,"KCAL RGB","/sys/devices/platform/kcal_ctrl.0/kcal");
        bool("kcal_enable",display,"KCAL","/sys/devices/platform/kcal_ctrl.0/kcal_enable",color);
        number("kcal_sat",display,"KCAL saturation","/sys/devices/platform/kcal_ctrl.0/kcal_sat",128,383,color);
        number("kcal_cont",display,"KCAL contrast","/sys/devices/platform/kcal_ctrl.0/kcal_cont",128,383,color);
        read("klapse",display,"K-Lapse version","/sys/module/klapse/version");
        add("klapse_mode",display,"K-Lapse mode","/sys/module/klapse/parameters/enabled_mode",Kind.CHOICE,0,0,color,"0","1","2");
        number("klapse_start",display,"K-Lapse start minute","/sys/module/klapse/parameters/start_minute",0,1439,color);
        number("klapse_stop",display,"K-Lapse stop minute","/sys/module/klapse/parameters/stop_minute",0,1439,color);
        for(String channel:new String[]{"r","g","b"})
            number("klapse_target_"+channel,display,"K-Lapse target "+channel.toUpperCase(Locale.ROOT),
                    "/sys/module/klapse/parameters/target_"+channel,0,256,color);
        String audio="Lower playback volume before changing gain. Positive gain can distort audio, damage speakers or harm hearing. Only the known scalar Flar interface is editable.";
        number("speaker_gain",sound,"Speaker gain","/sys/kernel/sound_control/speaker_gain",-10,20,audio);
        read("headphone_gain",sound,"Headphone gain","/sys/kernel/sound_control/headphone_gain");
        number("mic_gain",sound,"Microphone gain","/sys/kernel/sound_control/mic_gain",-10,20,audio);
        read("faux_gain",sound,"Faux headphone gain","/sys/kernel/sound_control_3/gpl_headphone_gain");
        read("boeffla_gain",sound,"Boeffla headphone gain","/sys/class/misc/boeffla_sound/headphone_volume");
        bool("dt2w",g,"Double tap to wake","/sys/android_touch/doubletap2wake","Can affect wake behavior and power consumption.");
        bool("s2s",g,"Sweep to sleep","/sys/android_touch/sweep2sleep","Can affect touch gestures.");
        read("s2w",g,"Sweep to wake","/sys/android_touch/sweep2wake");
        number("vib_amp",g,"Vibration amplitude","/sys/class/timed_output/vibrator/amp",0,100,"May change haptic intensity.");
        number("vib_level",g,"Vibration level","/sys/class/timed_output/vibrator/level",0,25,"May change haptic intensity.");
        read("vib_mv",g,"Vibration voltage","/sys/class/timed_output/vibrator/vmax_mv");
        read("power_suspend",power,"Power suspend mode","/sys/kernel/power_suspend/power_suspend_mode");
        number("kgsl_idle","Adreno GPU","GPU idle timer (ms)","/sys/class/kgsl/kgsl-3d0/idle_timer",1,1000,
                "A longer delay can increase idle power. A shorter delay can increase wake-up latency. The driver may round the value.");
        read("idle_governor",power,"CPU idle governor","/sys/devices/system/cpu/cpuidle/current_governor");
        read("idle_states",power,"CPU0 idle state","/sys/devices/system/cpu/cpu0/cpuidle/state0/name");
        number("charge_end",power,"Battery charge limit (%)","/sys/class/power_supply/battery/charge_control_end_threshold",50,100,
                "Changes the driver's charge ceiling only. Does not modify current, voltage, thermal protection or charging enable.");
        read("charge_start",power,"Battery charge start (%)","/sys/class/power_supply/battery/charge_control_start_threshold");
        read("charge_current",power,"Charge current limit (µA)","/sys/class/power_supply/battery/constant_charge_current_max");
    }
    public static List<Spec> specs(){return Collections.unmodifiableList(CATALOG);}
    public static Spec find(String id){
        for(Spec spec:CATALOG)if(spec.id.equals(id))return spec;
        return null;
    }
    public static Spec forKey(String key){
        return key!=null&&key.startsWith(BASE+"/")?find(key.substring(BASE.length()+1)):null;
    }
    public static boolean automaticKey(String key){
        Spec spec=forKey(key);
        return spec!=null&&Arrays.asList("tcp","window","sack","dsack","slowstart","timestamps","ecn","fastopen",
                "ksm","ksm_sleep","ksm_pages","uksm","workqueue","kgsl_idle",
                "kcal_red","kcal_green","kcal_blue","kcal_enable","kcal_sat","kcal_cont",
                "klapse_mode","klapse_start","klapse_stop","klapse_target_r","klapse_target_g","klapse_target_b",
                "dt2w","s2s","vib_amp","vib_level").contains(spec.id);
    }
    public static boolean bootKey(String key){
        Spec spec=forKey(key);
        return automaticKey(key) || (spec!=null && Arrays.asList("charge_end","doze_light","doze_deep").contains(spec.id));
    }
    public static boolean profileValue(String key,String value){
        Spec spec=forKey(key);
        if(spec==null||value==null||spec.kind==Kind.READ_ONLY||spec.kind==Kind.SELINUX)return false;
        switch(spec.kind){
            case BOOLEAN:return validBinary(value);
            case DOZE:return "0".equals(value)||"1".equals(value);
            case TCP:return value.matches("[a-zA-Z0-9_-]{1,32}")&&!"Unavailable".equals(value);
            case CHOICE:return spec.choices.contains(value);
            case INTEGER:
                try{return value.matches("-?[0-9]{1,9}")&&Integer.parseInt(value)>=spec.min&&Integer.parseInt(value)<=spec.max;}
                catch(NumberFormatException e){return false;}
            default:return false;
        }
    }
    public static HardwareSnapshot.Device observed(HardwareSnapshot snapshot,Spec spec){
        if(snapshot!=null&&spec!=null)for(HardwareSnapshot.Device device:snapshot.extras)
            if((BASE+"/"+spec.id).equals(device.path))return device;
        return null;
    }
    public static String current(HardwareSnapshot.Device device){
        return device==null?"Unavailable":device.value("value");
    }
    public static boolean isBinary(Spec spec){
        return spec.kind==Kind.BOOLEAN||spec.kind==Kind.SELINUX||spec.kind==Kind.DOZE;
    }
    public static boolean validBinary(String v){return Arrays.asList("0","1","Y","N","y","n").contains(v);}
    public static boolean on(String v){return "1".equals(v)||"Y".equalsIgnoreCase(v);}
    public static String toggled(Spec spec,String current,boolean enabled){
        if(spec.kind==Kind.BOOLEAN&&("Y".equalsIgnoreCase(current)||"N".equalsIgnoreCase(current)))
            return enabled?("y".equals(current)||"n".equals(current)?"y":"Y"):("y".equals(current)||"n".equals(current)?"n":"N");
        return enabled?"1":"0";
    }
    public static List<String> choices(Spec spec,HardwareSnapshot.Device device){
        if(spec.kind!=Kind.TCP)return spec.choices;
        List<String> out=new ArrayList<>();
        if(device==null)return out;
        for(String name:device.value("choices").split("\\s+"))
            if(name.matches("[a-zA-Z0-9_-]{1,32}")&&!"Unavailable".equals(name)&&!out.contains(name))out.add(name);
        return out;
    }
    public static boolean valid(Spec spec,HardwareSnapshot.Device device,String value){
        if(spec==null||value==null||device==null||spec.kind==Kind.READ_ONLY)return false;
        if(spec.kind==Kind.BOOLEAN){
            String old=current(device);
            return validBinary(old)&&validBinary(value)&&
                    (("0".equals(old)||"1".equals(old))==("0".equals(value)||"1".equals(value)));
        }
        if(spec.kind==Kind.DOZE||spec.kind==Kind.SELINUX)return "0".equals(value)||"1".equals(value);
        if(spec.kind==Kind.INTEGER){
            try{return value.matches("-?[0-9]{1,9}")&&Integer.parseInt(value)>=spec.min&&Integer.parseInt(value)<=spec.max;}
            catch(NumberFormatException e){return false;}
        }
        return choices(spec,device).contains(value);
    }
    public static boolean editable(Spec spec,HardwareSnapshot.Device device){
        return spec!=null&&device!=null&&"yes".equals(device.value("writable"))&&valid(spec,device,current(device));
    }
    private static String quote(String value){return "'"+value+"'";} // Only catalog constants or validated scalar values.
    private static String readCommand(Spec spec){
        if(spec.kind==Kind.DOZE)return "/system/bin/cmd deviceidle enabled "+spec.path;
        return "/system/bin/cat "+quote(spec.path);
    }
    /** Fixed read batches, at most 18 nodes per shell reply. Missing capabilities omitted. */
    public static String[] discovery(){return discovery(null);}
    public static String[] discovery(Spec only){
        if(only!=null&&find(only.id)!=only)throw new IllegalArgumentException("Unknown Extras control");
        return discoveryForKeys(only==null?null:Collections.singleton(BASE+"/"+only.id));
    }
    /** Only catalog entries can contribute shell text. Ignore unrelated profile keys. */
    public static String[] discoveryForKeys(Set<String> keys){
        List<String> out=new ArrayList<>();
        StringBuilder batch=new StringBuilder();int count=0;
        for(Spec spec:CATALOG){
            if(keys!=null&&!keys.contains(BASE+"/"+spec.id))continue;
            if(count++==18){out.add(batch.append(":").toString());batch=new StringBuilder();count=1;}
            String tag=BASE+"/"+spec.id;
            batch.append("if ");
            if(spec.kind!=Kind.DOZE)batch.append("[ -r ").append(quote(spec.path)).append(" ] && ");
            batch.append("v=$(").append(readCommand(spec)).append(" 2>/dev/null) && [ -n \"$v\" ]; then ")
                 .append("printf 'EXTRA\\t%s\\tvalue\\t%s\\n' ").append(quote(tag)).append(" \"$v\"; ");
            if(spec.kind==Kind.DOZE)batch.append("printf 'EXTRA\\t%s\\twritable\\tyes\\n' ").append(quote(tag)).append("; ");
            else if(spec.kind!=Kind.READ_ONLY)
                batch.append("if [ -f ").append(quote(spec.path)).append(" ] && [ -w ").append(quote(spec.path))
                     .append(" ]; then printf 'EXTRA\\t%s\\twritable\\tyes\\n' ").append(quote(tag)).append("; fi; ");
            if(spec.kind==Kind.TCP)batch.append("if v=$(/system/bin/cat /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null); then ")
                .append("printf 'EXTRA\\t%s\\tchoices\\t%s\\n' ").append(quote(tag)).append(" \"$v\"; fi; ");
            batch.append("fi; ");
        }
        if(batch.length()>0)out.add(batch.append(":").toString());
        return out.toArray(new String[0]);
    }
    /** Guard old value at the actual write boundary. No arbitrary path or shell expression accepted. */
    public static String guardedWrite(Spec spec,HardwareSnapshot.Device live,String expected,String requested){
        if(spec==null||find(spec.id)!=spec||!editable(spec,live)||!current(live).equals(expected)
                ||!valid(spec,live,requested)||expected.equals(requested))return null;
        String guard="test \"$(" + readCommand(spec)+" 2>/dev/null)\" = "+quote(expected)+" && ";
        if(spec.kind==Kind.DOZE)return guard+"/system/bin/cmd deviceidle "+("1".equals(requested)?"enable ":"disable ")+spec.path;
        String path=quote(spec.path);
        guard+="test -f "+path+" && test -w "+path+" && ";
        if(spec.kind==Kind.TCP)guard+="(found=no; for v in $(/system/bin/cat /proc/sys/net/ipv4/tcp_available_congestion_control); do "+
                "[ \"$v\" = "+quote(requested)+" ] && found=yes; done; test \"$found\" = yes) && ";
        if(spec.kind==Kind.SELINUX)return guard+"/system/bin/setenforce "+requested;
        if("charge_end".equals(spec.id)){
            String start="/sys/class/power_supply/battery/charge_control_start_threshold";
            guard+="(if [ -e '"+start+"' ]; then n=$(/system/bin/cat '"+start+"') && case \"$n\" in ''|*[!0-9]*) false;; *) [ \"$n\" -lt "+requested+" ];; esac; else :; fi) && ";
        }
        return guard+"printf '%s\\n' "+quote(requested)+" > "+path;
    }
    public static String display(Spec spec,String value){
        if(spec.kind==Kind.SELINUX)return "1".equals(value)?"Enforcing":"0".equals(value)?"Permissive":value;
        if("klapse_mode".equals(spec.id))return "0".equals(value)?"Off":"1".equals(value)?"Time-based":"2".equals(value)?"Brightness-based":value;
        if("fastopen".equals(spec.id))return "0".equals(value)?"Off":"1".equals(value)?"Client":"2".equals(value)?"Server":"3".equals(value)?"Client + server":value;
        if("timestamps".equals(spec.id))return "0".equals(value)?"Off":"1".equals(value)?"Random offset":"2".equals(value)?"No random offset":value;
        if("ecn".equals(spec.id))return "0".equals(value)?"Off":"1".equals(value)?"Incoming + outgoing":"2".equals(value)?"Incoming only":value;
        if(isBinary(spec)&&validBinary(value))return on(value)?"On":"Off";
        return value;
    }
}
