package com.hydra.kernelmanager.profiles;

/** Wire record from the existing root status pipe, separate from kernel profile state. */
final class ForegroundObservation {
    final long observedMs;
    final int displayId;
    final String pkg;
    final boolean valid,interactive,locked;
    ForegroundObservation(long observedMs,int displayId,String pkg,boolean valid,boolean interactive,boolean locked){
        this.observedMs=observedMs;this.displayId=displayId;this.pkg=pkg;
        this.valid=valid;this.interactive=interactive;this.locked=locked;
    }
    static ForegroundObservation parse(String line){
        String[] parts=line.split(" ",-1);
        if(parts.length!=6)throw new IllegalArgumentException("Invalid observation");
        long at=Long.parseLong(parts[0]);int display=Integer.parseInt(parts[1]);
        boolean valid=bit(parts[2]),interactive=bit(parts[3]),locked=bit(parts[4]);
        String pkg=parts[5];
        if(at<0 || (valid&&(display!=0||!interactive||locked||!packageName(pkg)))
                || (!valid&&!pkg.isEmpty()))throw new IllegalArgumentException("Invalid foreground identity");
        return new ForegroundObservation(at,display,pkg,valid,interactive,locked);
    }
    private static final java.util.regex.Pattern PACKAGE =
            java.util.regex.Pattern.compile("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+");

    static boolean wellFormed(String pkg){
        return pkg!=null && pkg.length()<=255 && PACKAGE.matcher(pkg).matches();
    }

    boolean repeatsInvalid(ForegroundObservation previous){
        return !valid && previous!=null && !previous.valid && displayId==previous.displayId
                && interactive==previous.interactive && locked==previous.locked;
    }

    static boolean packageName(String pkg){
        return wellFormed(pkg) && !"com.android.systemui".equals(pkg);
    }
    private static boolean bit(String value){
        if("1".equals(value))return true;
        if("0".equals(value))return false;
        throw new IllegalArgumentException("Invalid observation flag");
    }
    String encode(){return observedMs+" "+displayId+" "+(valid?1:0)+" "+(interactive?1:0)+" "+(locked?1:0)+" "+pkg;}
}
