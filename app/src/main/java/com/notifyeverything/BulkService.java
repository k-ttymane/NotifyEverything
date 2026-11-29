package com.notifyeverything;
public final class BulkService extends IBulk.Stub {
    private String report="";
    @Override public synchronized int run(boolean apply) {
        long token = android.os.Binder.clearCallingIdentity();
        try { report=Engine.run(apply); return report.length(); }
        finally { android.os.Binder.restoreCallingIdentity(token); }
    }
    @Override public synchronized String readReport(int offset,int count) {
        if(offset<0 || offset>report.length() || count<0 || count>16384) throw new IllegalArgumentException();
        return report.substring(offset,Math.min(report.length(),offset+count));
    }
    @Override public void destroy() { System.exit(0); }
}
