package com.latools.privilege.server

import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.util.Log
import com.latools.privilege.IPrivilegeCallback
import com.latools.privilege.IPrivilegeService
import com.latools.privilege.grant.PendingGrantRequests
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.ShellResult
import com.latools.privilege.ui.grantrequest.GrantRequestActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The exported half of the module: other applications bind here to borrow the
 * privilege this app holds through Shizuku or Dhizuku.
 *
 * Requested by design, every call is checked against the user managed grant
 * list keyed by the caller's uid, so an app can never silently gain access.
 */
class PrivilegeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val binder = object : IPrivilegeService.Stub() {

        override fun getApiVersion(): Int = PrivilegeManager.API_VERSION

        // Report the cached status: refreshing here would probe both backends on
        // the caller's thread, which can block for seconds while Dhizuku binds.
        override fun getBackendName(): String =
            PrivilegeManager.status.value.activeBackend.displayName

        override fun isGranted(): Boolean = PrivilegeManager.isGrantedFor(Binder.getCallingUid())

        override fun requestGrant(callback: IPrivilegeCallback) {
            val uid = Binder.getCallingUid()
            if (PrivilegeManager.isGrantedFor(uid)) {
                Log.i(TAG, "requestGrant uid=$uid already granted")
                runCatching { callback.onGrantResult(true) }
                return
            }
            // Do not let an app spam the user with prompts right after a rejection.
            if (PendingGrantRequests.isCoolingDown(uid)) {
                Log.i(TAG, "requestGrant uid=$uid in deny cooldown")
                runCatching { callback.onGrantResult(false) }
                return
            }
            val (packageName, label) = PrivilegeManager.describeUid(uid)
            PendingGrantRequests.add(uid, packageName, label, callback)
            Log.i(TAG, "requestGrant uid=$uid pkg=$packageName queued=${PendingGrantRequests.requests.value.size}")
            promptUser(label)
        }

        override fun exec(command: String): Array<String> {
            val uid = Binder.getCallingUid()
            if (!PrivilegeManager.isGrantedFor(uid)) {
                return ShellResult.toTriple(
                    ShellResult.failure("com.latools.privilege: this app is not granted", code = -13)
                )
            }
            PrivilegeManager.touchApp(uid)
            return ShellResult.toTriple(PrivilegeManager.exec(command))
        }

        override fun execAsync(command: String, callback: IPrivilegeCallback) {
            val uid = Binder.getCallingUid()
            if (!PrivilegeManager.isGrantedFor(uid)) {
                runCatching { callback.onResult(-13, "", "com.latools.privilege: this app is not granted") }
                return
            }
            PrivilegeManager.touchApp(uid)
            scope.launch {
                val result = PrivilegeManager.exec(command)
                runCatching { callback.onResult(result.code, result.stdoutText, result.stderrText) }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.i(TAG, "onBind from pid=${Binder.getCallingPid()} uid=${Binder.getCallingUid()}")
        return binder
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Raise the authorization prompt.
     *
     * Always through the overlay activity, which draws the sheet on top of
     * whatever is already on screen. The hub is never navigated: pulling the
     * user into our main page would tear them out of the app they were using,
     * and that is not what an authorization prompt should do.
     *
     * The privileged start is what makes this work from the background - the
     * requesting app is in the foreground, so we are not - and it is exactly
     * how Shizuku raises its own permission prompt. A plain start, then a
     * notification, are the fallbacks for when no backend is active yet.
     */
    private fun promptUser(label: String) {
        if (startOverlayThroughPrivilege()) return
        if (startOverlayDirectly()) return
        GrantRequestNotifier.notify(this, label)
    }

    /**
     * Launch the overlay as the shell user or the device owner. Their activity
     * starts are not subject to the background restriction that applies to us.
     */
    private fun startOverlayThroughPrivilege(): Boolean = runCatching {
        val component = ComponentName(this, GrantRequestActivity::class.java).flattenToShortString()
        PrivilegeManager.exec("am start -n $component").isSuccess
    }.getOrDefault(false)

    /** Plain start, which the system accepts while we still count as visible. */
    private fun startOverlayDirectly(): Boolean = runCatching {
        startActivity(
            Intent(this, GrantRequestActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        true
    }.getOrDefault(false)

    companion object {
        private const val TAG = "PrivilegeService"

        const val ACTION_BIND = "com.latools.privilege.action.PRIVILEGE_SERVICE"

        /** Backend name reported to clients when nothing is connected. */
        val DISCONNECTED: PrivilegeBackend = PrivilegeBackend.NONE
    }
}
