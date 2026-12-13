// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.root;

/** Bounded process-local support history, fed only by existing lifecycle events. */
public final class SupportDiagnostics {
    private static final DiagnosticLog EVENTS=new DiagnosticLog();
    private SupportDiagnostics(){}
    public static void event(String category,String detail){EVENTS.add(category+": "+detail);}
    public static String report(){return EVENTS.report();}
}
