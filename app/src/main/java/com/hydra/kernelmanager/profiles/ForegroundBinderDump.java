package com.hydra.kernelmanager.profiles;

import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Bounded read-only system-service dump for foreground lookup; never returns raw dumps over IPC. */
final class ForegroundBinderDump {
    private static final int LIMIT = 512 * 1024;
    private static final int TIMEOUT_MS = 750;
    private final boolean rootFocus;
    private IBinder service;

    ForegroundBinderDump(boolean rootFocus) { this.rootFocus = rootFocus; }
    private final byte[] scratch = new byte[4096];

    private static String error(String reason) {
        return "ERROR: " + reason;
    }

    synchronized String readPackage() { return readPackage(-1); }

    synchronized String readPackage(int displayId) {
        long identity = Binder.clearCallingIdentity();
        ParcelFileDescriptor[] pipe = null;
        try {
            if (service == null || !service.isBinderAlive()) {
                // Hidden service lookup is the only non-SDK operation. Some ROMs
                // restrict it even in a privileged process; normal dumpsys remains available.
                service = (IBinder) Class.forName("android.os.ServiceManager")
                        .getMethod("checkService", String.class).invoke(null, rootFocus ? "window" : "activity");
            }
            if (service == null) return error("foreground service unavailable");
            pipe = ParcelFileDescriptor.createPipe();
            long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
            service.dumpAsync(pipe[1].getFileDescriptor(), new String[]{rootFocus ? "displays" : "activities"});
            pipe[1].close();
            pipe[1] = null;

            StructPollfd poll = new StructPollfd();
            poll.fd = pipe[0].getFileDescriptor();
            poll.events = (short) OsConstants.POLLIN;
            StructPollfd[] fds = {poll};
            ByteArrayOutputStream output = new ByteArrayOutputStream(4096);
            while (true) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                try {
                    if (remaining <= 0 || Os.poll(fds, (int) remaining) <= 0)
                        return error("direct dump pipe timeout");
                } catch (android.system.ErrnoException e) {
                    if (e.errno == OsConstants.EINTR) continue; // retain the original deadline
                    throw e;
                }
                if ((poll.revents & (OsConstants.POLLIN | OsConstants.POLLHUP)) == 0)
                    return error("direct dump pipe poll error " + poll.revents);
                int n = Os.read(poll.fd, scratch, 0, scratch.length);
                if (n == 0) break;
                if (n < 0 || output.size() + n > LIMIT) return error("direct dump exceeds output limit");
                output.write(scratch, 0, n);
            }
            String dump = new String(output.toByteArray(), StandardCharsets.UTF_8);
            return displayId >= 0 ? ForegroundDumpParser.parseDisplay(dump, displayId)
                    : rootFocus ? ForegroundDumpParser.parse(dump, true) : ForegroundDumpParser.parseTopResumed(dump);
        } catch (Exception | LinkageError failure) {
            service = null;
            Throwable cause = failure instanceof java.lang.reflect.InvocationTargetException
                    && failure.getCause() != null ? failure.getCause() : failure;
            return error("direct dump " + cause.getClass().getSimpleName()
                    + (cause instanceof android.system.ErrnoException
                    ? " errno=" + ((android.system.ErrnoException) cause).errno : ""));
        } finally {
            if (pipe != null) for (ParcelFileDescriptor fd : pipe) {
                if (fd != null) try { fd.close(); } catch (Exception ignored) {}
            }
            Binder.restoreCallingIdentity(identity);
        }
    }

}
