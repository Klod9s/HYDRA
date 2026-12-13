package com.hydra.kernelmanager.advisor;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.os.Build;
import java.security.MessageDigest;
import com.hydra.kernelmanager.R;

/** Authenticate the installed companion. Separate-key trust is pinned to its
 * current APK signer, not an arbitrary package name or a runtime-supplied hash. */
public final class CompanionTrust {
    private CompanionTrust(){}
    public static boolean trusted(Context context,String peer){
        PackageManager pm=context.getPackageManager();
        if(pm.checkSignatures(context.getPackageName(),peer)==PackageManager.SIGNATURE_MATCH)
            return true;
        if(Build.VERSION.SDK_INT<31)return false;
        String pin=context.getString(R.string.companion_cert_sha256);
        if(!pin.matches("[0-9A-F]{64}"))return false;
        try{
            PackageInfo info=pm.getPackageInfo(peer,PackageManager.GET_SIGNING_CERTIFICATES);
            Signature[] signers=info.signingInfo==null?null:info.signingInfo.getApkContentsSigners();
            if(signers==null||signers.length!=1)return false;
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray());
            byte[] expected=new byte[32];
            for(int i=0;i<expected.length;i++)expected[i]=(byte)Integer.parseInt(pin.substring(i*2,i*2+2),16);
            return MessageDigest.isEqual(expected,digest);
        }catch(PackageManager.NameNotFoundException | java.security.NoSuchAlgorithmException | RuntimeException e){
            return false;
        }
    }
}
