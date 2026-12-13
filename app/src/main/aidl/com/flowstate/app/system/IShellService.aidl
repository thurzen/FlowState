package com.flowstate.app.system;

import android.os.Bundle;

interface IShellService {
    /** Shizuku reserves this transaction code to tear the user service down. */
    void destroy() = 16777114;

    /** Runs `sh -c command` with Shizuku's shell (or root) uid. Bundle keys: exitCode, stdout, stderr. */
    Bundle execute(String command) = 1;
}
