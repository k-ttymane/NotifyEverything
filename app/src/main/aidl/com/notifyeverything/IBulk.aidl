package com.notifyeverything;

// Minimal, fixed-purpose IPC. All methods enforce caller identity in BulkService.
interface IBulk {
    // Required Shizuku user-service shutdown transaction. Keep the numeric ID stable.
    void destroy() = 16777114;
    int run(boolean apply) = 1;
    // Chunk reports below Binder transaction limits. Offsets count UTF-16 code units.
    String readReport(int offset, int count) = 2;
}
