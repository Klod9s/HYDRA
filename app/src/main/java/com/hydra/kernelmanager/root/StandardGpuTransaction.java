// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.GpuAdapterCatalog;
import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.*;

/**
 * Standard devfreq manual transaction foundation. No KGSL or vendor fallback.
 * Experimental manual writes only; no profile or automatic restoration contract.
 * Upstream min/max show effective QoS bounds, not necessarily original requests.
 */
public final class StandardGpuTransaction {
    private StandardGpuTransaction(){}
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
            governors=CpuGovernorTransaction.available(device.value("available_governors"));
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
        List<String> choices(Field field){
            if(field==Field.GOVERNOR){
                return "yes".equals(device.value("governor_writable"))&&governors.contains(governor)?
                        governors:Collections.emptyList();
            }
            if(field==Field.MIN?!candidate.minWritable:!candidate.maxWritable)return Collections.emptyList();
            List<String> out=new ArrayList<>();
            for(long step:candidate.steps){
                // Upstream QoS rounds to kHz. Only offer exact kHz steps in
                // this initial contract; never guess a rounded effective bound.
                if(step%1000==0&&(field==Field.MIN?step<=candidate.max:step>=candidate.min))
                    out.add(Long.toString(step));
            }
            // No zero/unlimited or non-table bounds in this initial contract.
            return out.contains(value(field))?out:Collections.emptyList();
        }
    }
    private static Live inspect(HardwareSnapshot snapshot){
        GpuAdapterCatalog catalog=GpuAdapterCatalog.inspect(snapshot);
        GpuAdapterCatalog.Candidate c=catalog.preferred;
        if(catalog.state!=GpuAdapterCatalog.State.CANDIDATE||c==null
                ||c.adapter!=GpuAdapterCatalog.Adapter.STANDARD_DEVFREQ||c.unit!=GpuAdapterCatalog.Unit.HZ
                ||c.canonicalPath.isEmpty()||c.driver.isEmpty())return null;
        for(HardwareSnapshot.Device d:snapshot.gpu)if(c.path.equals(d.path))return new Live(c,d);
        return null;
    }
    /** Candidate controls only. This does not establish device-verified support. */
    public static List<String> choices(HardwareSnapshot snapshot,Field field){
        Live live=inspect(snapshot);
        return live==null||field==null?Collections.emptyList():
                Collections.unmodifiableList(new ArrayList<>(live.choices(field)));
    }
    /** Fixed typed command; caller still needs fresh validation and read-back. */
    static String guardedWriteCommand(HardwareSnapshot snapshot,Field field,String path,String requested){
        Live live=inspect(snapshot);
        if(live==null||field==null||!live.choices(field).contains(requested)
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
            boolean companions=checked.candidate.steps.equals(after.candidate.steps)
                    &&new HashSet<>(checked.governors).equals(new HashSet<>(after.governors))
                    &&(field==Field.MIN||checked.candidate.min==after.candidate.min)
                    &&(field==Field.MAX||checked.candidate.max==after.candidate.max)
                    &&(field==Field.GOVERNOR||checked.governor.equals(after.governor));
            if(!companions)return result(CpuLimitTransaction.Status.UNCERTAIN,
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
