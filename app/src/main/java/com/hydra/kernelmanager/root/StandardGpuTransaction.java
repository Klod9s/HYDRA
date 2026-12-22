// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.GpuAdapterCatalog;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.*;

/**
 * Standard devfreq transactions. No KGSL or vendor fallback.
 * Automatic profiles manage frequency limits only.
 * Upstream min/max show effective QoS bounds, not necessarily original requests.
 */
public final class StandardGpuTransaction {
    private StandardGpuTransaction(){}
    public static final class Undo {
        private final HardwareSnapshot snapshot;
        public final Field field;
        public final String previous;
        Undo(HardwareSnapshot snapshot,Field field,String previous){
            this.snapshot=snapshot;this.field=field;this.previous=previous;
        }
        public boolean available(HardwareSnapshot current){
            return current!=null && current==snapshot && previous!=null
                    && !previous.equals(current(current,field)) && choices(current,field).contains(previous);
        }
    }
    public enum Field {
        MIN("min_freq"), MAX("max_freq"), GOVERNOR("governor");
        public final String node;
        Field(String node){this.node=node;}
    }
    interface Io {
        /** Fresh complete GPU discovery, including live identity and access flags. */
        HardwareSnapshot discover() throws IOException;
        boolean writable(String path) throws IOException;
        boolean write(String path,String value) throws IOException;
    }
    public static final class Result {
        public final CpuLimitTransaction.Status status;
        public final String detail,original,requested,observed;
        Result(CpuLimitTransaction.Status status,String detail,String original,String requested,String observed){
            this.status=status;this.detail=detail;this.original=original;this.requested=requested;this.observed=observed;
        }
    }
    private static final class Live {
        final GpuAdapterCatalog.Candidate candidate;
        final HardwareSnapshot.Device device;
        final List<String> governors;
        final String governor;
        Live(GpuAdapterCatalog.Candidate candidate,HardwareSnapshot.Device device){
            this.candidate=candidate;this.device=device;
            governor=device.value("governor");
            governors=governorNames(device.value("available_governors"));
        }
        String value(Field field){
            return field==Field.MIN?Long.toString(candidate.min):
                    field==Field.MAX?Long.toString(candidate.max):governor;
        }
        boolean sameIdentity(Live other){
            return other!=null&&candidate.path.equals(other.candidate.path)
                    &&candidate.canonicalPath.equals(other.candidate.canonicalPath)
                    &&candidate.driver.equals(other.candidate.driver);
        }
        boolean sameConfiguration(Live other){
            return sameIdentity(other)&&candidate.min==other.candidate.min&&candidate.max==other.candidate.max
                    &&candidate.steps.equals(other.candidate.steps)&&governor.equals(other.governor)
                    &&new HashSet<>(governors).equals(new HashSet<>(other.governors));
        }
        List<String> choices(Field field){return choices(field,null);}
        List<String> choices(Field field,Long plannedOpposite){
            return choices(field,plannedOpposite,false);
        }
        List<String> choices(Field field,Long plannedOpposite,boolean draft){
            if(!governors.contains(governor))return Collections.emptyList();
            if(field==Field.GOVERNOR){
                return "yes".equals(device.value("governor_writable"))&&governors.contains(governor)?
                        governors:Collections.emptyList();
            }
            if(field==Field.MIN?!candidate.minWritable:!candidate.maxWritable)return Collections.emptyList();
            long bound=plannedOpposite!=null?plannedOpposite:(field==Field.MIN?candidate.max:candidate.min);
            if(plannedOpposite!=null && !candidate.steps.contains(bound))return Collections.emptyList();
            List<String> out=new ArrayList<>();
            for(long step:candidate.steps){
                // Upstream QoS rounds to kHz. Only offer exact kHz steps in
                // this initial contract; never guess a rounded effective bound.
                if(step%1000==0&&(field==Field.MIN?step<=bound:step>=bound))
                    out.add(Long.toString(step));
            }
            // No zero/unlimited or non-table bounds in this initial contract.
            // A draft may move the entire range. Still require an exact live
            // step, and retain the stronger intermediate check in the planner.
            if(draft && plannedOpposite!=null && choices(field).contains(value(field)))return out;
            return out.contains(value(field))?out:Collections.emptyList();
        }
    }
    private static List<String> governorNames(String raw){
        if(raw==null||raw.length()>4096||"Unavailable".equals(raw))return Collections.emptyList();
        String[] tokens=raw.trim().split("\\s+");
        if(tokens.length>128)return Collections.emptyList();
        for(String name:tokens)if(!CpuGovernorTransaction.validName(name)||"Unavailable".equals(name))
            return Collections.emptyList();
        return CpuGovernorTransaction.available(raw);
    }
    private static Live inspect(HardwareSnapshot snapshot){
        GpuAdapterCatalog catalog=GpuAdapterCatalog.inspect(snapshot);
        GpuAdapterCatalog.Candidate c=catalog.preferred;
        if(catalog.state!=GpuAdapterCatalog.State.CANDIDATE||c==null
                ||c.adapter!=GpuAdapterCatalog.Adapter.STANDARD_DEVFREQ||c.unit!=GpuAdapterCatalog.Unit.HZ
                ||c.canonicalPath.isEmpty()||c.driver.isEmpty())return null;
        for(HardwareSnapshot.Device d:snapshot.gpu)
            if(d.path.startsWith("/sys/class/kgsl/"))return null;
        for(HardwareSnapshot.Device d:snapshot.gpu)if(c.path.equals(d.path))return new Live(c,d);
        return null;
    }
    public static boolean sameProfileScope(HardwareSnapshot before,HardwareSnapshot after,String path){
        Live a=inspect(before),b=inspect(after);
        return a!=null && a.candidate.path.equals(path) && a.sameIdentity(b)
                && a.candidate.steps.equals(b.candidate.steps)
                && new HashSet<>(a.governors).equals(new HashSet<>(b.governors));
    }
    /** Unattended changes require an exact, writable return step. Never treat KGSL
     * as a standard device, even if only its parent was visible during discovery. */
    public static boolean automaticLimit(HardwareSnapshot snapshot,String path,Field field){
        if(field!=Field.MIN && field!=Field.MAX)return false;
        Live live=inspect(snapshot);
        if(live==null || !live.candidate.path.equals(path))return false;
        return live.choices(field).contains(live.value(field));
    }

    /** Keep the original effective bounds restorable across foreground changes.
     * An unowned bound or governor may have been changed by another manager. */
    static boolean automaticScope(HardwareSnapshot baseline,HardwareSnapshot now,String path,Set<String> managed){
        if(!sameProfileScope(baseline,now,path))return false;
        Live first=inspect(baseline),current=inspect(now);
        if(!first.governor.equals(current.governor))return false;
        for(Field field:new Field[]{Field.MIN,Field.MAX}){
            if(managed.contains(path+"/"+field.node)){
                if(!automaticLimit(baseline,path,field)||!automaticLimit(now,path,field))return false;
            }else if(!first.value(field).equals(current.value(field)))return false;
        }
        return true;
    }

    public static Field fromNode(String node){
        for(Field field:Field.values())if(field.node.equals(node))return field;
        return null;
    }
    /** Candidate controls only. This does not establish device-verified support. */
    public static List<String> choices(HardwareSnapshot snapshot,Field field){
        return choices(snapshot,field,null);
    }
    /** For a reviewed profile only: opposite limit after an earlier validated step. */
    public static List<String> choices(HardwareSnapshot snapshot,Field field,Long plannedOpposite){
        Live live=inspect(snapshot);
        return live==null||field==null?Collections.emptyList():
                Collections.unmodifiableList(new ArrayList<>(live.choices(field,plannedOpposite)));
    }
    public static List<String> draftChoices(HardwareSnapshot snapshot,Field field,Long plannedOpposite){
        Live live=inspect(snapshot);
        return live==null||field==null?Collections.emptyList():
                Collections.unmodifiableList(new ArrayList<>(live.choices(field,plannedOpposite,true)));
    }
    /** Fixed typed command; caller still needs fresh validation and read-back. */
    static String guardedWriteCommand(HardwareSnapshot snapshot,Field field,String path,String requested){
        Live live=inspect(snapshot);
        if(live==null||field==null||requested==null||path==null||!live.choices(field).contains(requested)
                ||!path.equals(live.candidate.canonicalPath+"/"+field.node))
            throw new IllegalArgumentException("Invalid standard GPU write target");
        String alias=live.candidate.path,real=live.candidate.canonicalPath;
        if(!alias.matches("/sys/class/devfreq/[A-Za-z0-9_.,:@+-]{1,128}")
                ||!real.matches("/sys/devices/[A-Za-z0-9_.,:@+/-]+")
                ||!requested.matches("[A-Za-z0-9_-]{1,63}"))
            throw new IllegalArgumentException("Invalid standard GPU command");
        // Refuse alias or leaf substitution immediately before the shell write.
        return "test \"$(readlink -f '"+alias+"' 2>/dev/null)\" = '"+real+"' && "
                +"test \"$(readlink -f '"+path+"' 2>/dev/null)\" = '"+path+"' && "
                +"test -w '"+path+"' && printf '%s\\n' '"+requested+"' > '"+path+"'";
    }
    public static String current(HardwareSnapshot snapshot,Field field){
        Live live=inspect(snapshot);
        return live==null||field==null?null:live.value(field);
    }
    /** Compare the final refreshed GPU to the exact identity and companion state of the edit. */
    static boolean confirms(HardwareSnapshot expected,HardwareSnapshot after,Field field,String requested){
        Live first=inspect(expected),last=inspect(after);
        return first!=null&&field!=null&&requested!=null&&first.sameIdentity(last)
                &&requested.equals(last.value(field))&&companionsMatch(first,last,field);
    }
    private static boolean companionsMatch(Live first,Live last,Field field){
        return first.candidate.steps.equals(last.candidate.steps)
                &&new HashSet<>(first.governors).equals(new HashSet<>(last.governors))
                &&(field==Field.MIN||first.candidate.min==last.candidate.min)
                &&(field==Field.MAX||first.candidate.max==last.candidate.max)
                &&(field==Field.GOVERNOR||first.governor.equals(last.governor));
    }
    static Result run(Io io,HardwareSnapshot expectedSnapshot,Field field,String requested,boolean dryRun){
        Live expected=inspect(expectedSnapshot);
        String original=expected==null||field==null?null:expected.value(field);
        if(io==null||expected==null||field==null||!expected.choices(field).contains(requested))
            return result(CpuLimitTransaction.Status.REJECTED,"Unsupported or ambiguous standard GPU request.",original,requested,null);
        boolean attempted=false;
        try{
            Live initial=inspect(io.discover());
            if(!expected.sameConfiguration(initial)||!initial.choices(field).contains(requested))
                return result(CpuLimitTransaction.Status.REJECTED,"GPU identity, limits or choices changed; rescan.",original,requested,null);
            if(original.equals(requested))
                return result(CpuLimitTransaction.Status.UNCHANGED,"Already observed.",original,requested,original);
            // Use only the canonical endpoint derived from live discovery and a typed node.
            String target=initial.candidate.canonicalPath+"/"+field.node;
            if(!io.writable(target))
                return result(CpuLimitTransaction.Status.REJECTED,"GPU node is not writable.",original,requested,original);
            Live checked=inspect(io.discover());
            if(!initial.sameConfiguration(checked)||!checked.choices(field).contains(requested))
                return result(CpuLimitTransaction.Status.REJECTED,"GPU configuration changed during validation.",original,requested,null);
            if(dryRun)return result(CpuLimitTransaction.Status.READY,"Validated; no write performed.",original,requested,original);
            attempted=true;
            boolean written=io.write(target,requested);
            Live after=inspect(io.discover());
            if(!checked.sameIdentity(after))
                return result(CpuLimitTransaction.Status.UNCERTAIN,"GPU identity or effective bounds unavailable after write.",original,requested,null);
            String observed=after.value(field);
            if(!companionsMatch(checked,after,field))return result(CpuLimitTransaction.Status.UNCERTAIN,
                    "Companion settings changed. No automatic rollback; rescan.",original,requested,observed);
            if(written&&requested.equals(observed))return result(CpuLimitTransaction.Status.APPLIED,
                    "Requested value observed; effective read-back does not prove ownership of the kernel request.",original,requested,observed);
            if(!written&&original.equals(observed))return result(CpuLimitTransaction.Status.REJECTED,
                    "Write rejected; original effective value observed.",original,requested,observed);
            return result(CpuLimitTransaction.Status.UNCERTAIN,
                    "Effective read-back did not verify the write. A stored request may take effect later; rescan.",original,requested,observed);
        }catch(IOException|RuntimeException e){
            return result(attempted?CpuLimitTransaction.Status.UNCERTAIN:CpuLimitTransaction.Status.REJECTED,
                    attempted?"Write outcome unknown; rescan.":"Unable to validate GPU interface.",original,requested,null);
        }
    }
    private static Result result(CpuLimitTransaction.Status status,String detail,String original,String requested,String observed){
        return new Result(status,detail,original,requested,observed);
    }
}
