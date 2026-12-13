// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.hardware;

/** Conservative support for named Android leaf groups on the canonical unified hierarchy. */
public final class CgroupV2 {
    public static final String ROOT="/sys/fs/cgroup";
    private CgroupV2(){}
    public static boolean clampGroup(String path){
        return path!=null&&path.matches("/sys/fs/cgroup/(top-app|foreground|background|system-background)");
    }
    /** Verify the mount, exact path, domain and leaf status. Reject submounts. */
    public static String clampGuard(String path){
        if(!clampGroup(path))throw new IllegalArgumentException("Unsupported unified clamp group");
        return "(d='"+path+"'; set -f; found=0; [ -r /proc/self/mountinfo ] || exit 1; "+
                "while IFS= read -r line; do set -- $line; [ \"$#\" -ge 6 ] || exit 1; "+
                "case \"$5\" in /sys/fs/cgroup) "+
                "case \"$line\" in *' - cgroup2 '*) [ \"$4\" = / ] || exit 1; found=$((found+1));; *) exit 1;; esac;; "+
                "\"$d\"|\"$d/\"*) exit 1;; esac; done < /proc/self/mountinfo; "+
                "[ \"$found\" = 1 ] || exit 1; set +f; "+
                "[ \"$(readlink -f \"$d\" 2>/dev/null)\" = \"$d\" ] && [ -r \"$d\" ] && [ -x \"$d\" ] || exit 1; "+
                "[ \"$(/system/bin/cat \"$d/cgroup.type\" 2>/dev/null)\" = domain ] || exit 1; "+
                "for k in cpu.uclamp.min cpu.uclamp.max; do [ -f \"$d/$k\" ] && "+
                "[ \"$(readlink -f \"$d/$k\" 2>/dev/null)\" = \"$d/$k\" ] || exit 1; done; "+
                "for child in \"$d/\"* \"$d/\".[!.]* \"$d/\"..?*; do [ ! -d \"$child\" ] || exit 1; done; exit 0)";
    }
}
