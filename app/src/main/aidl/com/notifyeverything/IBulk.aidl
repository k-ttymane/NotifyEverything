package com.notifyeverything;
interface IBulk {
    void destroy() = 16777114;
    int run(boolean apply) = 1;
    String readReport(int offset, int count) = 2;
}
