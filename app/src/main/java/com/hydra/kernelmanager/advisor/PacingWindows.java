// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.advisor;

/** Advisor-only evidence. Never trim the recording or change the reported frame lows. */
final class PacingWindows {
    private static final int MAX_FRAMES=4096;
    private static final double SEVERE_MS=100;
    private double[] scratch;
    private double start=Double.NaN,slowdownSum;
    private int index,first,valid,weak,poor,run;
    private final double[] recentHitches=new double[5];
    private int lateHitches,severeCount;
    private boolean clustered;
    private boolean broken,openingBurst,severeLate,lateGapStall,repeated;

    void accept(double seconds,double[] frames,int before,int count,boolean gap){
        if(Double.isNaN(start))start=seconds;
        int window=(int)((seconds-start)/10);
        if(window!=index){
            finish(frames,before);
            if(window!=index+1)run=0;
            first=before;
            index=window;
            broken=false;
        }
        broken|=gap;
        // Catch clusters straddling a window boundary, including a partial final window.
        if(gap){
            // A long interval in the same sample as a capture gap is ambiguous.
            // Keep it separate from verified stalls and never bridge the gap.
            lateHitches=0;
            if(index>0)for(int i=before;i<count;i++)if(frames[i]>=SEVERE_MS)lateGapStall=true;
            return;
        }
        if(index>0)for(int i=before;i<count;i++){
            if(frames[i]<50)continue;
            int slot=lateHitches++%recentHitches.length;
            recentHitches[slot]=seconds;
            if(frames[i]>=SEVERE_MS){severeCount++;severeLate=true;}
            if(lateHitches>=recentHitches.length
                    && seconds-recentHitches[lateHitches%recentHitches.length]<=10)clustered=severeLate=true;
        }
    }

    void finish(double[] frames,int end){
        int n=end-first;
        if(broken||n<200||n>MAX_FRAMES){run=0;return;}
        double elapsed=0;
        for(int i=first;i<end;i++)elapsed+=frames[i];
        if(elapsed<8000||elapsed>12000){run=0;return;}
        if(scratch==null)scratch=new double[MAX_FRAMES];
        System.arraycopy(frames,first,scratch,0,n);
        double ratio=FrameLows.lowForWindow(scratch,n)/(1000*n/elapsed);
        if(index==0){openingBurst=ratio<.50;return;}
        valid++;
        slowdownSum+=1/ratio;
        if(ratio<.70)weak++;
        if(ratio<.60){
            poor++;
            if(++run>=3)repeated=true;
        }else run=0;
    }

    boolean severeLate(){return severeLate;}
    boolean lateGapStall(){return lateGapStall;}

    // Only a single stall in a long, well-covered run can be advisory.
    boolean isolated(double duration){
        return duration>=600 && severeCount==1 && !clustered && !persistent()
                && !openingBurst && valid*10>=.95*(duration-10) && weak<=1;
    }

    boolean persistent(){
        // Three consecutive poor windows, or degraded pacing across much of the run.
        return repeated || (valid>=6 && (weak*3>=valid*2 || poor*3>=valid));
    }

    boolean recovered(double duration){
        // Only excuse a distinct opening burst after at least 90s of well-covered
        // gameplay. Allow a small margin below the usual 70% low for isolated hitches.
        return openingBurst && !severeLate && !persistent() && valid>=9
                && valid*10>=.85*(duration-10) && valid/slowdownSum>=.65;
    }
}
