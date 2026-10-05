// Callback channel for the central privilege service.
package com.latools.privilege;

oneway interface IPrivilegeCallback {
    /** Result of a grant request triggered by the client app. */
    void onGrantResult(boolean granted);

    /** Result of an asynchronous command execution. */
    void onResult(int code, String stdout, String stderr);
}
