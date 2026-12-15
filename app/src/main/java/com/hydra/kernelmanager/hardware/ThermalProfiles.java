// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

import java.util.*;

/** Only named, advertised platform profiles are editable. Vendor scenario IDs are observations. */
public final class ThermalProfiles {
    public static final String PLATFORM="/sys/firmware/acpi", XIAOMI="/sys/class/thermal/thermal_message";
    public static final String NODE=PLATFORM+"/platform_profile";
    // The firmware's own profile API, never thermal trip points, cooling devices or daemon controls.
    private static final Set<String> KNOWN=new HashSet<>(Arrays.asList("low-power","cool","quiet","balanced","balanced-performance","performance"));
    public static final String DISCOVERY=
            "emit() { v=; if [ -r \"$2/$3\" ]; then IFS= read -r v < \"$2/$3\" 2>/dev/null; "+
            "[ -n \"$v\" ] && printf '%s\\t%s\\t%s\\t%s\\n' \"$1\" \"$2\" \"$3\" \"$v\"; fi; }; "+
            "emit SCHED "+PLATFORM+" platform_profile; emit SCHED "+PLATFORM+" platform_profile_choices; "+
            "if [ -f '"+NODE+"' ] && [ -w '"+NODE+"' ]; then printf 'SCHED\\t"+PLATFORM+"\\tprofile_writable\\tyes\\n'; fi; "+
            "emit SCHED "+XIAOMI+" sconfig; emit SCHED "+XIAOMI+" board_sensor_temp; :";
    public final String current, scenario, boardTemp;
    public final List<String> choices;
    public final boolean writable;
    private ThermalProfiles(String current,String scenario,String boardTemp,List<String> choices,boolean writable){
        this.current=current;this.scenario=scenario;this.boardTemp=boardTemp;
        this.choices=Collections.unmodifiableList(new ArrayList<>(choices));this.writable=writable;
    }
    public static ThermalProfiles from(HardwareSnapshot snapshot){
        String current="Unavailable",scenario="Unavailable",temp="Unavailable",raw="";
        boolean writable=false;
        if(snapshot!=null)for(HardwareSnapshot.Device d:snapshot.scheduling){
            if(PLATFORM.equals(d.path)){
                current=d.value("platform_profile");raw=d.value("platform_profile_choices");
                writable="yes".equals(d.value("profile_writable"));
            }else if(XIAOMI.equals(d.path)){
                String id=d.value("sconfig"),t=d.value("board_sensor_temp");
                if(id.matches("-?[0-9]{1,8}"))scenario=id;
                if(t.matches("-?[0-9]{1,8}"))temp=t;
            }
        }
        List<String> choices=new ArrayList<>();
        if(raw.length()<=256)for(String token:raw.trim().split("\\s+"))
            if(KNOWN.contains(token)&&!choices.contains(token))choices.add(token);
        return new ThermalProfiles(current,scenario,temp,choices,writable&&choices.contains(current));
    }
    public boolean canSelect(String value){
        return writable&&KNOWN.contains(value)&&choices.contains(value)&&!current.equals(value);
    }
    public String report(){
        StringBuilder out=new StringBuilder("Thermal profiles");
        if(!"Unavailable".equals(current))out.append("\nPlatform profile: ").append(current).append("\nAdvertised supported choices: ").append(choices)
                .append(writable?"":" (read-only)");
        if(!"Unavailable".equals(scenario))out.append("\nXiaomi thermal scenario ID: ").append(scenario)
                .append(" (read-only; ROM-specific mapping)");
        if(!"Unavailable".equals(boardTemp))out.append("\nBoard sensor raw value: ").append(boardTemp);
        if("Unavailable".equals(current)&&"Unavailable".equals(scenario)&&"Unavailable".equals(boardTemp))
            out.append("\nNo supported profile interface detected.");
        if(!writable)out.append("\nNo verified writable named profile. Use the ROM's own controls where available.");
        return out.toString();
    }
}
