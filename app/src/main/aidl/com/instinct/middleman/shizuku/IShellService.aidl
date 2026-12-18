// Runs inside the process Shizuku starts for us, with the shell (ADB) identity.
// Only these three calls exist; the app decides what to run, never the caller.
package com.instinct.middleman.shizuku;

interface IShellService {
    String execText(in String[] cmd) = 1;
    byte[] execBytes(in String[] cmd) = 2;
    void destroy() = 16777114;
}
