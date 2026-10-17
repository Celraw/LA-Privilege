// Central privilege service exported to other applications. A client binds to
// it, gets checked against the grant list, and can then run commands through
// whichever backend (Shizuku / Dhizuku) the user selected.
package com.latools.privilege;

import android.content.Intent;
import com.latools.privilege.IPrivilegeCallback;

interface IPrivilegeService {
    /** API contract version, bumped whenever the AIDL changes. */
    int getApiVersion();

    /** Human readable name of the backend currently in use. */
    String getBackendName();

    /** Whether the calling package is allowed to use this service. */
    boolean isGranted();

    /** Ask the user to grant the calling package; the answer arrives async. */
    void requestGrant(IPrivilegeCallback callback);

    /**
     * Run a command with the backend privilege (blocking).
     * Returns exactly three elements: [exitCode, stdout, stderr].
     */
    String[] exec(String command);

    /** Run a command and report the result through the callback. */
    void execAsync(String command, IPrivilegeCallback callback);

    /**
     * API v2: Intent the foreground client starts immediately after
     * requestGrant(). Kept last so v1 Binder transaction numbers stay stable.
     */
    Intent getGrantIntent();
}
