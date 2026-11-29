package com.netz.notifix;

interface IShizukuShellService {
    void destroy() = 16777114;
    String runCommands(in String[] commands) = 1;
    String putSystemSetting(String key, String value) = 2;
    String ensureGmsNoRestrict() = 3;
    String startGmsWatchdog(long intervalMillis) = 4;
    String stopGmsWatchdog() = 5;
    /**
     * Idempotent diff-apply:
     *  - For each package in [toAdd]: applies WAKE_LOCK/RUN_ANY_IN_BACKGROUND appops and
     *    deviceidle whitelist only if not already set.
     *  - For each package in [toRemove]: reverts the same ops back to "default" and removes the
     *    package from the deviceidle whitelist, only if currently set.
     * Returns the same "succeeded/total\nfailures…" format as runCommands.
     */
    String applyOptimizations(in String[] toAdd, in String[] toRemove) = 6;
}
