// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

import java.io.IOException;

/** Fixed modern CPU governor command. No caller-provided paths or arbitrary writes. */
final class ManualGovernorCommand {
    static final String PREFIX="HYDRA_GOVERNOR_V1 ";
    static final String FALLBACK=PREFIX+"FALLBACK";
    final int policy;
    final String expected,requested;
    private ManualGovernorCommand(int policy,String expected,String requested){
        this.policy=policy;this.expected=expected;this.requested=requested;
    }
    static String request(int policy,String expected,String requested)throws IOException{
        if(policy<0 || policy>999999 || !CpuGovernorTransaction.validName(expected)
                || !CpuGovernorTransaction.validName(requested))throw new IOException("Invalid governor request");
        return "GOV "+policy+" "+expected+" "+requested;
    }
    static ManualGovernorCommand parse(String request)throws IOException{
        if(request==null || !request.matches("GOV (0|[1-9][0-9]{0,5}) [A-Za-z0-9_-]{1,63} [A-Za-z0-9_-]{1,63}"))
            throw new IOException("Invalid governor request");
        String[] parts=request.split(" ");
        return new ManualGovernorCommand(Integer.parseInt(parts[1]),parts[2],parts[3]);
    }
    interface Access extends KernelReadIo {
        boolean write(String path,String value)throws IOException;
    }
    String execute(Access access){
        final String base="/sys/devices/system/cpu/cpufreq/policy"+policy+"/";
        final boolean[] enteredWrite={false},openDenied={false},readFailed={false};
        CpuGovernorTransaction.Result result=CpuGovernorTransaction.run(new CpuGovernorTransaction.Io(){
            @Override public String read(String path)throws IOException{
                if(!path.equals(base+"scaling_governor") && !path.equals(base+"scaling_available_governors"))
                    throw new IOException("Invalid governor node");
                try{return access.read(path);}
                catch(IOException | RuntimeException e){readFailed[0]=true;throw e;}
            }
            @Override public boolean write(String path,String value)throws IOException{
                if(!path.equals(base+"scaling_governor") || !requested.equals(value))
                    throw new IOException("Invalid governor write");
                enteredWrite[0]=true;
                boolean written=access.write(path,value);
                openDenied[0]=!written; // Contract: false means open failed before writing.
                return written;
            }
        },policy,expected,requested);
        // Only proven pre-write access failures may be retried on the shell.
        if((!enteredWrite[0] && readFailed[0]) ||
                (openDenied[0] && result.status==CpuLimitTransaction.Status.REJECTED
                        && expected.equals(result.original) && expected.equals(result.observed)))return FALLBACK;
        return encode(result);
    }
    private static String token(String value){
        return CpuGovernorTransaction.validName(value)?value:"~";
    }
    private static String encode(CpuGovernorTransaction.Result result){
        return PREFIX+result.status.name()+" "+token(result.original)+" "+token(result.requested)+" "+token(result.observed);
    }
    static CpuGovernorTransaction.Result decode(String frame,String expected,String requested)throws IOException{
        if(FALLBACK.equals(frame))return null;
        if(frame==null || !frame.startsWith(PREFIX))throw new IOException("Invalid governor reply");
        String[] fields=frame.substring(PREFIX.length()).split(" ",-1);
        if(fields.length!=4 || !requested.equals(fields[2]))throw new IOException("Invalid governor reply");
        CpuLimitTransaction.Status status;
        try{status=CpuLimitTransaction.Status.valueOf(fields[0]);}
        catch(IllegalArgumentException e){throw new IOException("Invalid governor status",e);}
        for(int i=1;i<4;i++)if(!"~".equals(fields[i]) && !CpuGovernorTransaction.validName(fields[i]))
            throw new IOException("Invalid governor value");
        String original="~".equals(fields[1])?null:fields[1],observed="~".equals(fields[3])?null:fields[3];
        if(status==CpuLimitTransaction.Status.APPLIED || status==CpuLimitTransaction.Status.UNCHANGED){
            if(!expected.equals(original) || !requested.equals(observed)
                    || (status==CpuLimitTransaction.Status.UNCHANGED)!=expected.equals(requested))
                throw new IOException("Inconsistent governor verification");
        }else if(status!=CpuLimitTransaction.Status.REJECTED && status!=CpuLimitTransaction.Status.UNCERTAIN)
            throw new IOException("Unexpected governor status");
        String detail=status==CpuLimitTransaction.Status.APPLIED?"Governor write verified."
                :status==CpuLimitTransaction.Status.UNCHANGED?"Already selected."
                :status==CpuLimitTransaction.Status.REJECTED?"Governor request rejected; rescan."
                :"Governor outcome unknown; rescan before further changes.";
        return new CpuGovernorTransaction.Result(status,detail+" Manual direct transaction.",original,requested,observed);
    }
}
