// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

/** Conservative support for named Android leaf groups on the canonical unified hierarchy. */
public final class CgroupV2 {
    public static final String ROOT="/sys/fs/cgroup";
    private CgroupV2(){}
    public static boolean clampGroup(String path){
        return path!=null&&path.matches("/sys/fs/cgroup/(top-app|foreground|background|system-background)");
    }
    public static boolean cpusetGroup(String path){
        return clampGroup(path)|| (ROOT+"/restricted").equals(path);
    }
    /** Verify the mount, exact path, domain and leaf status. Reject submounts. */
    public static String clampGuard(String path){
        if(!clampGroup(path))throw new IllegalArgumentException("Unsupported unified clamp group");
        return guard(path,"cpu.uclamp.min cpu.uclamp.max",false);
    }
    public static String cpusetGuard(String path){
        if(!cpusetGroup(path))throw new IllegalArgumentException("Unsupported unified cpuset group");
        return guard(path,"cpuset.cpus cpuset.cpus.effective",true);
    }
    private static String guard(String path,String nodes,boolean cpuset){
        return "(d='"+path+"'; set -f; found=0; [ -r /proc/self/mountinfo ] || exit 1; "+
                "while IFS= read -r line; do set -- $line; [ \"$#\" -ge 6 ] || exit 1; "+
                "case \"$5\" in /sys/fs/cgroup) "+
                "case \"$line\" in *' - cgroup2 '*) [ \"$4\" = / ] || exit 1; found=$((found+1));; *) exit 1;; esac;; "+
                "\"$d\"|\"$d/\"*|/sys/fs/cgroup/cpuset.cpus.effective) exit 1;; esac; done < /proc/self/mountinfo; "+
                "[ \"$found\" = 1 ] || exit 1; set +f; "+
                "[ \"$(readlink -f \"$d\" 2>/dev/null)\" = \"$d\" ] && [ -r \"$d\" ] && [ -x \"$d\" ] || exit 1; "+
                "[ \"$(/system/bin/cat \"$d/cgroup.type\" 2>/dev/null)\" = domain ] || exit 1; "+
                (cpuset?"[ -f /sys/fs/cgroup/cpuset.cpus.effective ] && [ \"$(readlink -f /sys/fs/cgroup/cpuset.cpus.effective 2>/dev/null)\" = /sys/fs/cgroup/cpuset.cpus.effective ] || exit 1; "+
                "if [ -e \"$d/cpuset.cpus.partition\" ]; then [ \"$(/system/bin/cat \"$d/cpuset.cpus.partition\")\" = member ] || exit 1; fi; "+
                "for k in cpuset.cpus.exclusive cpuset.cpus.exclusive.effective; do if [ -e \"$d/$k\" ]; then v=$(/system/bin/cat \"$d/$k\") || exit 1; [ -z \"$v\" ] || exit 1; fi; done; ":"")+
                "for k in "+nodes+"; do [ -f \"$d/$k\" ] && "+
                "[ \"$(readlink -f \"$d/$k\" 2>/dev/null)\" = \"$d/$k\" ] || exit 1; done; "+
                "for child in \"$d/\"* \"$d/\".[!.]* \"$d/\"..?*; do [ ! -d \"$child\" ] || exit 1; done; exit 0)";
    }
}
