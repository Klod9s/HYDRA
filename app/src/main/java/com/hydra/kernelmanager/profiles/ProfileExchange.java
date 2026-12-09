// SPDX-License-Identifier: GPL-3.0-or-later
package com.hydra.kernelmanager.profiles;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;

/** Strict bounded interchange. Imported records never reuse a local profile ID. */
public final class ProfileExchange {
    private ProfileExchange() {}
    public static TuningProfile read(InputStream input) throws IOException {
        if (input==null) throw new IOException("Cannot open profile");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        byte[] buffer=new byte[4096];
        int n;
        while ((n=input.read(buffer))!=-1) {
            if (n==0) throw new IOException("Profile stream made no progress");
            if (bytes.size()+n>TuningProfile.MAX_ENCODED) throw new IOException("Profile file too large");
            bytes.write(buffer,0,n);
        }
        String data=StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        // Import accepts only the public v1 record, not internal preference envelopes.
        return TuningProfile.decode(data);
    }
    public static void write(OutputStream output,TuningProfile profile) throws IOException {
        if (output==null || profile==null) throw new IOException("Cannot export profile");
        output.write(profile.encode().getBytes(StandardCharsets.UTF_8));
        output.flush();
    }
    public static TuningProfile copyForImport(TuningProfile original,String name) {
        return TuningProfile.create(name,original.device,original.values);
    }
    public static final class Difference {
        public final String key,left,right;
        Difference(String key,String left,String right) {
            this.key=key; this.left=left; this.right=right;
        }
        public boolean same() { return Objects.equals(left,right); }
    }
    public static List<Difference> compare(TuningProfile left,TuningProfile right) {
        Set<String> keys=new TreeSet<>(left.values.keySet());
        keys.addAll(right.values.keySet());
        List<Difference> out=new ArrayList<>();
        for (String key:keys) out.add(new Difference(key,left.values.get(key),right.values.get(key)));
        return Collections.unmodifiableList(out);
    }
}
