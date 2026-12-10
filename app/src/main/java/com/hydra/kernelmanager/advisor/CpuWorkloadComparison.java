// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

import java.util.*;

final class CpuWorkloadComparison {
    enum Status { INCONCLUSIVE, NO_CLEAR_SHIFT, ACTIVITY_REDISTRIBUTION }
    static final class CoreDelta {
        final int id;
        final CpuWorkload.Core baseline,tuned;
        final double utilizationDelta,shareDelta;
        CoreDelta(int id,CpuWorkload.Core baseline,CpuWorkload.Core tuned){
            this.id=id;this.baseline=baseline;this.tuned=tuned;
            utilizationDelta=tuned.utilization-baseline.utilization;
            shareDelta=tuned.share-baseline.share;
        }
    }
    final Status status;
    final String message;
    final List<CoreDelta> cores;
    final List<Integer> lessActive,moreActive;
    final double baselineBusyCores,tunedBusyCores,baselineCoverage,tunedCoverage;
    private CpuWorkloadComparison(Status status,String message,List<CoreDelta> cores,
            List<Integer> less,List<Integer> more,CpuWorkload a,CpuWorkload b){
        this.status=status;this.message=message;
        this.cores=Collections.unmodifiableList(new ArrayList<>(cores));
        lessActive=Collections.unmodifiableList(new ArrayList<>(less));
        moreActive=Collections.unmodifiableList(new ArrayList<>(more));
        baselineBusyCores=a.busyCores;tunedBusyCores=b.busyCores;
        baselineCoverage=a.coverage;tunedCoverage=b.coverage;
    }
    static CpuWorkloadComparison assess(CpuWorkload a,CpuWorkload b,boolean comparable){
        String blocker=null;
        if(!comparable)blocker="Session comparability checks did not pass.";
        else if(a.cores.size()<2||!a.cores.keySet().equals(b.cores.keySet()))
            blocker="Record the same set of at least two CPU cores in both sessions.";
        else if(a.coverage<.90||b.coverage<.90)
            blocker="Need at least 90% simultaneous valid utilization coverage across the recorded cores.";
        else if(!Double.isFinite(a.busyCores)||!Double.isFinite(b.busyCores)||Math.min(a.busyCores,b.busyCores)<.25)
            blocker="Too little recorded CPU activity for a meaningful distribution comparison.";
        if(blocker!=null)return new CpuWorkloadComparison(Status.INCONCLUSIVE,blocker,
                Collections.emptyList(),Collections.emptyList(),Collections.emptyList(),a,b);
        List<CoreDelta> cores=new ArrayList<>();
        List<Integer> less=new ArrayList<>(),more=new ArrayList<>();
        // Require a five-percentage-point change in both absolute utilization and
        // relative share. A denominator change alone does not establish a shift.
        for(int id:a.cores.keySet()){
            CoreDelta d=new CoreDelta(id,a.cores.get(id),b.cores.get(id));
            cores.add(d);
            if(d.utilizationDelta<=-5&&d.shareDelta<=-5)less.add(id);
            if(d.utilizationDelta>=5&&d.shareDelta>=5)more.add(id);
        }
        boolean shifted=!less.isEmpty()&&!more.isEmpty();
        return new CpuWorkloadComparison(shifted?Status.ACTIVITY_REDISTRIBUTION:Status.NO_CLEAR_SHIFT,
                shifted?"Possible redistribution of CPU activity. Check whether the receiving cores are less efficient and whether energy per frame worsened."
                        :"No clear opposing per-core activity shifts at the current detection thresholds.",
                cores,less,more,a,b);
    }
}
