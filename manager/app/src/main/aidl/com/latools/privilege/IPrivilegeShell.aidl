// AIDL used by the Shizuku UserService. The service runs inside a process that
// holds shell (uid 2000) or root identity, so every method here executes with
// that privilege. Docs: https://github.com/RikkaApps/Shizuku-API
package com.latools.privilege;

interface IPrivilegeShell {
    /**
     * Execute a shell command.
     * Returns exactly three elements: [exitCode, stdout, stderr].
     */
    String[] exec(String command);

    /** uid the backing process is running as (2000 for ADB, 0 for root). */
    int getUid();

    /**
     * Write [data] to [path] (parents are created). Used to push module files
     * into the privileged environment without root.
     */
    void writeFile(String path, in byte[] data, boolean append);

    /** Create [path] and every missing parent. */
    void makeDirectory(String path);

    /** Delete [path], recursively when it is a directory. */
    void removePath(String path);

    /** Read a small text file; returns "" when it cannot be read. */
    String readFile(String path);

    /** Called by the client before unbinding so the process can exit. */
    void destroy();
}
