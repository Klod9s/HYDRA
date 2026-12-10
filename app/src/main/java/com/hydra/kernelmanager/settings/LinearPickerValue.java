// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.settings;

import java.math.BigDecimal;

/** Exact bounded numeric input shared by the slider and arrow controls. */
public final class LinearPickerValue {
    private LinearPickerValue(){}
    public static Integer parse(String input,int low,int high,int scale){
        if(input==null || (scale!=1 && scale!=100) || low>high)return null;
        try{
            String raw=input.trim();
            if(!raw.matches("-?[0-9]{1,9}"+(scale==100?"(\\.[0-9]{1,2})?":"")))return null;
            int n=new BigDecimal(raw).multiply(BigDecimal.valueOf(scale)).intValueExact();
            return n>=low && n<=high?n:null;
        }catch(RuntimeException ex){return null;}
    }
    public static String format(int ticks,int scale){
        if(scale==100)return BigDecimal.valueOf(ticks,2).stripTrailingZeros().toPlainString();
        if(scale==1)return Integer.toString(ticks);
        throw new IllegalArgumentException("Invalid scale");
    }
}
