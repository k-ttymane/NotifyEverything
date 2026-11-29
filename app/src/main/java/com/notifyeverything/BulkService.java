package com.notifyeverything;

import android.content.Context;
import android.os.Binder;
import android.os.Process;

/** Privileged Shizuku worker. Never expose arbitrary commands through this Binder. */
public final class BulkService extends IBulk.Stub {
    private static final int MAX_CHUNK = 16_384;
    private static final int SHELL_UID = 2000;
    private final int ownerUid;
    private String report = "";

    // Shizuku v13+ supplies the context of the requesting app (not the shell UID).
    // No no-arg fallback: fail closed if the owner cannot be identified.
    public BulkService(Context context) {
        if (context == null || !"com.notifyeverything".equals(context.getPackageName())) {
            throw new SecurityException("Unexpected service owner");
        }
        ownerUid = context.getApplicationInfo().uid;
        if (ownerUid % 100000 < 10000 || Process.myUid() != SHELL_UID) {
            throw new SecurityException("This utility requires non-root Shizuku (ADB shell)");
        }
    }

    private void enforceOwner() {
        if (Binder.getCallingUid() != ownerUid) {
            throw new SecurityException("Only the owning app may access this service");
        }
    }

    @Override public synchronized int run(boolean apply) {
        enforceOwner(); // MUST run before clearing the calling identity.
        report = "";
        long token = Binder.clearCallingIdentity();
        try {
            report = Engine.run(apply);
            return report.length();
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    @Override public synchronized String readReport(int offset, int count) {
        enforceOwner();
        if (offset < 0 || offset > report.length() || count < 1 || count > MAX_CHUNK) {
            throw new IllegalArgumentException("Invalid report range");
        }
        return report.substring(offset, offset + Math.min(count, report.length() - offset));
    }

    @Override public synchronized void destroy() {
        // Shizuku's shell controller may tear down the service, but may not read/run it.
        int caller = Binder.getCallingUid();
        if (caller != ownerUid && caller != SHELL_UID) {
            throw new SecurityException("Unauthorized shutdown");
        }
        report = "";
        System.exit(0);
    }
}
