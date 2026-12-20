// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import com.hydra.kernelmanager.hardware.HardwareSnapshot;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import static com.hydra.kernelmanager.root.ZramTransaction.MIB;
import static com.hydra.kernelmanager.root.ZramTransaction.SwapState;

/** One reviewed swap device. Never use swapoff -a or format a pre-existing disk. */
public final class ZramSwap {
    private ZramSwap() {}

    public static final class Target {
        public final String path, algorithm;
        public final long mib;
        public Target(String path, long mib, String algorithm) {
            if (!ZramTransaction.validPath(path) || path.length()>24 || mib<0 || mib>65536 ||
                    algorithm==null || (mib==0 ? !algorithm.isEmpty() :
                    mib<256 || !ZramTransaction.validRequest(ZramTransaction.Setting.ALGORITHM,algorithm)))
                throw new IllegalArgumentException("Invalid ZRAM target");
            this.path=path;
            this.mib=mib;
            this.algorithm=algorithm;
        }
        public String label() { return mib==0 ? "Off" : mib+" MiB · "+algorithm; }
    }

    public static List<Long> sizes(HardwareSnapshot snapshot,HardwareSnapshot.Device device) {
        List<Long> out=new ArrayList<>();
        long limit=memory(snapshot,"MemTotal")/1024;
        for (long size:new long[]{256,512,1024,1536,2048,3072,4096,6144,8192,12288,16384,24576,32768})
            if (size<=limit) out.add(size);
        Target current=capture(snapshot,device.path);
        if (current!=null && current.mib>0 && !out.contains(current.mib)) {
            out.add(current.mib);
            java.util.Collections.sort(out);
        }
        return out;
    }
    public static List<String> algorithms(HardwareSnapshot.Device device) {
        return SystemTuningTransaction.scheduler(device.value("comp_algorithm")).choices;
    }
    private static long memory(HardwareSnapshot s,String key) {
        for (HardwareSnapshot.Device d:s.memory) if ("/proc/meminfo".equals(d.path))
            return ZramTransaction.memoryKiB(key+": "+d.value(key),key);
        return -1;
    }
    private static final class Live {
        final HardwareSnapshot.Device device;
        final boolean active;
        final long bytes;
        final String algorithm;
        long used=-1;
        int priority=-1;
        Live(HardwareSnapshot snapshot,String path) throws IOException {
            HardwareSnapshot.Device found=null;
            for (HardwareSnapshot.Device d:snapshot.memory) if (path.equals(d.path)) found=d;
            require(found!=null,"ZRAM device unavailable.");
            device=found;
            String table=ZramTransaction.swapTable(snapshot);
            SwapState state=ZramTransaction.swapState(path,table);
            require(state!=SwapState.UNKNOWN,"Unknown swap state.");
            active=state==SwapState.ACTIVE;
            bytes=Long.parseLong(device.value("disksize"));
            algorithm=ZramTransaction.current(device,ZramTransaction.Setting.ALGORITHM);
            require(bytes>=0 && (bytes>0?"1":"0").equals(device.value("initstate")) &&
                    (!active || bytes>0) && algorithm!=null,"Incomplete ZRAM state.");
            String name=path.substring(path.lastIndexOf('/')+1);
            String[] lines=table.trim().split("\\r?\\n");
            for (int i=1;i<lines.length;i++) {
                String[] row=lines[i].trim().split("\\s+");
                require(row.length==5 && row[0].matches("/dev/(block/)?zram[0-9]+") &&
                        "partition".equals(row[1]) && Long.parseLong(row[2])>0 &&
                        Long.parseLong(row[3])>=0 && Long.parseLong(row[3])<=Long.parseLong(row[2]) &&
                        row[4].matches("-?[0-9]+"),"Unrecognized swap entry.");
                if (row[0].equals("/dev/"+name) || row[0].equals("/dev/block/"+name)) {
                    require(used<0 && Long.parseLong(row[2])<=bytes/1024,"Inconsistent swap table.");
                    used=Long.parseLong(row[3]);
                    priority=Integer.parseInt(row[4]);
                    require(priority<=32767,"Invalid swap priority.");
                }
            }
            require(active==(used>=0),"Inconsistent swap state.");
        }
        boolean matches(Target target) {
            return target.mib==0 ? !active && bytes==0 :
                    active && bytes==target.mib*MIB && target.algorithm.equals(algorithm);
        }
        boolean same(Live other) {
            return active==other.active && bytes==other.bytes && priority==other.priority &&
                    algorithm.equals(other.algorithm);
        }
    }
    public static Target capture(HardwareSnapshot snapshot,String path) {
        try {
            Live live=new Live(snapshot,path);
            if (!live.active) return live.bytes==0 ? new Target(path,0,"") : null;
            if (live.bytes%MIB!=0 || live.bytes/MIB>memory(snapshot,"MemTotal")/1024) return null;
            return new Target(path,live.bytes/MIB,live.algorithm);
        } catch (IOException | RuntimeException e) { return null; }
    }
    static boolean matches(HardwareSnapshot snapshot, Target target) {
        try { return new Live(snapshot,target.path).matches(target); }
        catch (IOException | RuntimeException e) { return false; }
    }

    interface Io {
        HardwareSnapshot read() throws IOException;
        boolean command(String fixed,boolean slow) throws IOException;
    }
    public static final class Result {
        public final boolean success, attempted;
        public final String detail;
        Result(boolean success,boolean attempted,String detail) {
            this.success=success; this.attempted=attempted; this.detail=detail;
        }
    }
    private static void require(boolean ok,String message) throws IOException {
        if (!ok) throw new IOException(message);
    }

    // The estimate deliberately ignores compressed savings and keeps a reserve for running apps.
    static boolean enough(long total,long available,long used) {
        return total>0 && available<=total && used>=0 &&
                available-Math.max(256*1024L,total/10)>=used;
    }

    static Result run(Io io,HardwareSnapshot reviewed,Target target,BooleanSupplier authorized) {
        boolean attempted=false;
        String step="preflight";
        try {
            String path=target.path;
            HardwareSnapshot snapshot=io.read();
            Live before=new Live(snapshot,path);
            if (reviewed!=null) require(before.same(new Live(reviewed,path)),"State changed. Refresh ZRAM.");
            require(authorized.getAsBoolean(),"Authorization changed.");
            if (before.matches(target)) return new Result(true,false,"Already verified · "+target.label());
            boolean enable=target.mib>0;
            boolean initialized=before.bytes>0;
            // Previously initialized inactive disks may hold a filesystem. Only explicitly
            // reviewed, empty RAM disks can be repurposed, never during boot.
            if (initialized && !before.active)
                require(reviewed!=null && empty(before),"Inactive disk is in use or its contents are unknown.");
            if (enable) {
                require(before.device.value("mm_stat").trim().split("\\s+")[0].matches("[0-9]+"),
                        "Cannot check ZRAM contents on this kernel.");
                require(target.mib<=memory(snapshot,"MemTotal")/1024 && algorithms(before.device).contains(target.algorithm),
                        "Size exceeds RAM or compression is unavailable.");
            }
            String guard=guard(path);
            String tools=(before.active?"test -x /system/bin/swapoff && ":"")+
                    (initialized?"test -w "+path+"/reset && ":"")+
                    (enable?"test -w "+path+"/disksize && test -w "+path+"/comp_algorithm && "+
                    "test -x /system/bin/mkswap && test -x /system/bin/swapon && test -x /system/bin/dd && "+
                    "case $(getconf PAGESIZE) in 4096|16384|65536) true;; *) false;; esac && ":"");
            require(io.command(guard+"true)",false),
                    "Cannot verify an unmounted ZRAM device without holders or backing storage.");
            require(io.command(guard+tools+"true)",false),
                    "Missing swap tools, unsupported page size or read-only controls.");
            snapshot=io.read();
            Live live=new Live(snapshot,path);
            require(live.same(before) && (!enable || (target.mib<=memory(snapshot,"MemTotal")/1024
                    && algorithms(live.device).contains(target.algorithm))),"State changed before write.");
            if (before.active) {
                require(enough(memory(snapshot,"MemTotal"),memory(snapshot,"MemAvailable"),live.used),
                        "Insufficient available RAM or missing memory data. Close apps and try again.");
                step="swapoff";
                require(authorized.getAsBoolean(),"Authorization changed.");
                attempted=true;
                boolean ok=io.command(guard+"/system/bin/swapoff \"$b\")",true);
                live=new Live(io.read(),path);
                require(ok && !live.active && live.bytes==before.bytes && live.algorithm.equals(before.algorithm),
                        "Could not verify swapoff. Reset skipped.");
            }
            if (initialized) {
                step="reset";
                require(before.active || empty(live),"Disk contents changed.");
                require(authorized.getAsBoolean(),"Authorization changed.");
                attempted=true;
                boolean ok=io.command(guard+inactive(path)+
                        (before.active?"":"set -- $(cat \"$p/mm_stat\") && [ \"$1\" = 0 ] && ")+
                        "echo 1 > \"$p/reset\")",false);
                live=new Live(io.read(),path);
                require(ok && !live.active && live.bytes==0,"Reset could not be verified.");
            }
            if (enable) {
                step="compression";
                require(algorithms(live.device).contains(target.algorithm),"Compression unavailable after reset.");
                if (!target.algorithm.equals(live.algorithm)) {
                    require(authorized.getAsBoolean(),"Authorization changed.");
                    attempted=true;
                    boolean ok=io.command(guard+inactive(path)+"echo '"+target.algorithm+"' > \"$p/comp_algorithm\")",false);
                    live=new Live(io.read(),path);
                    require(ok && !live.active && live.bytes==0 && target.algorithm.equals(live.algorithm),
                            "Compression could not be verified.");
                }
                step="disk size";
                require(authorized.getAsBoolean(),"Authorization changed.");
                attempted=true;
                boolean sized=io.command(guard+inactive(path)+"echo "+(target.mib*MIB)+" > \"$p/disksize\")",false);
                live=new Live(io.read(),path);
                require(sized && !live.active && live.bytes==target.mib*MIB && target.algorithm.equals(live.algorithm)
                        && empty(live),"New disk is not verified empty.");
                step="mkswap";
                require(authorized.getAsBoolean(),"Authorization changed.");
                boolean formatted=io.command(guard+inactive(path)+"[ \"$(cat \"$p/disksize\")\" = "+live.bytes+
                        " ] && set -- $(cat \"$p/mm_stat\") && [ \"$1\" = 0 ] && /system/bin/mkswap \"$b\")",false);
                live=new Live(io.read(),path);
                String header="n=$(getconf PAGESIZE) && [ \"$(dd if=\"$b\" bs=1 skip=$((n-10)) count=10 2>/dev/null)\" = SWAPSPACE2 ]";
                require(formatted && !live.active && live.bytes==target.mib*MIB && target.algorithm.equals(live.algorithm)
                        && io.command(guard+inactive(path)+header+")",false),"Swap header could not be verified.");
                step="swapon";
                require(authorized.getAsBoolean(),"Authorization changed.");
                String priority=before.priority>=0?" -p "+before.priority:"";
                boolean on=io.command(guard+inactive(path)+header+" && /system/bin/swapon"+priority+" \"$b\")",false);
                live=new Live(io.read(),path);
                require(on && live.matches(target) && (before.priority<0 || live.priority==before.priority),
                        "Activation could not be verified.");
            }
            require(live.matches(target),"Final ZRAM state changed.");
            return new Result(true,attempted,"Verified · "+target.label());
        } catch (IOException | RuntimeException e) {
            return new Result(false,attempted,step+" — "+(e instanceof IOException?e.getMessage():"Invalid device data.")+
                    (attempted?" Check current state. Swap may be off.":""));
        }
    }

    private static boolean empty(Live live) {
        return "0".equals(live.device.value("mm_stat").trim().split("\\s+")[0]);
    }
    private static String inactive(String path) {
        String name=path.substring(path.lastIndexOf('/')+1);
        return "sw=$(cat /proc/swaps) && case \"$sw\" in Filename*"+name+
                "[[:space:]]*) false;; Filename*) true;; *) false;; esac && ";
    }
    // Recheck the block node's major/minor, mounts, holders and writeback before every command.
    private static String guard(String path) {
        String name=path.substring(path.lastIndexOf('/')+1);
        return "(PATH=/system/bin; p="+path+"; b=/dev/block/"+name+"; [ -b \"$b\" ] || b=/dev/"+name+
                "; [ -b \"$b\" ] && dev=$(cat \"$p/dev\") && "+
                "[ \"$(stat -L -c '%t:%T' \"$b\")\" = \"$(printf '%x:%x' \"${dev%:*}\" \"${dev#*:}\")\" ] && "+
                "[ -r \"$p/holders\" ] && holders=$(ls -A \"$p/holders\") && [ -z \"$holders\" ] && "+
                "{ [ ! -e \"$p/backing_dev\" ] || [ \"$(cat \"$p/backing_dev\")\" = none ]; } && "+
                "mounts=$(cat /proc/self/mountinfo) && case \"$mounts\" in *\" $dev \"*) false;; *) true;; esac && ";
    }
}
