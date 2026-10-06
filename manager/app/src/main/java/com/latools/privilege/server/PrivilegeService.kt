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
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.privilege.PrivilegeBackend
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
 * Grants are per backend: an app that only declares Dhizuku can never be handed
 * Shizuku, and vice versa.
 */
class PrivilegeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val binder = object : IPrivilegeService.Stub() {

        override fun getApiVersion(): Int = PrivilegeManager.API_VERSION

        // Report the cached status: refreshing here would probe both backends on
        // the caller's thread, which can block for seconds while Dhizuku binds.
        override fun getBackendName(): String =
            PrivilegeManager.status.value.activeBackend.displayName

        override fun isGranted(): Boolean = authorizedBackend(Binder.getCallingUid()) != null

        override fun requestGrant(callback: IPrivilegeCallback) {
            val uid = Binder.getCallingUid()
            val (packageName, label) = PrivilegeManager.describeUid(uid)
            val declared = PrivilegeManager.declaredBackends(packageName)

            if (declared.isEmpty()) {
                // The caller does not declare any privilege API, so there is
                // nothing it could legitimately be granted.
                Log.i(TAG, "requestGrant uid=$uid declares no privilege API")
                runCatching { callback.onGrantResult(false) }
                return
            }

            if (PrivilegeManager.isBlocked(uid)) {
                Log.i(TAG, "requestGrant uid=$uid is explicitly blocked")
                runCatching { callback.onGrantResult(false) }
                return
            }

            if (declared.all { PrivilegeManager.isGrantedFor(uid, it) }) {
                Log.i(TAG, "requestGrant uid=$uid already granted")
                runCatching { callback.onGrantResult(true) }
                return
            }

            PendingGrantRequests.add(uid, packageName, label, declared, callback)
            Log.i(
                TAG,
                "requestGrant uid=$uid pkg=$packageName " +
                    "backends=${declared.joinToString { it.id }} " +
                    "queued=${PendingGrantRequests.requests.value.size}",
            )
            promptUser(label)
        }

        override fun getGrantIntent(): Intent {
            val request = PendingGrantRequests.peek(Binder.getCallingUid()) ?: return Intent()
            return GrantRequestActivity.createIntent(
                this@PrivilegeService,
                request.uid,
                request.launchToken,
            )
        }

        override fun exec(command: String): Array<String> {
            val uid = Binder.getCallingUid()
            val backend = authorizedBackend(uid)
            if (backend == null) {
                return ShellResult.toTriple(
                    ShellResult.failure("com.latools.privilege: this app is not granted", code = -13)
                )
            }
            PrivilegeManager.touchApp(uid)
            return ShellResult.toTriple(PrivilegeManager.exec(command, backend))
        }

        override fun execAsync(command: String, callback: IPrivilegeCallback) {
            val uid = Binder.getCallingUid()
            val backend = authorizedBackend(uid)
            if (backend == null) {
                runCatching { callback.onResult(-13, "", "com.latools.privilege: this app is not granted") }
                return
            }
            PrivilegeManager.touchApp(uid)
            scope.launch {
                val result = PrivilegeManager.exec(command, backend)
                runCatching { callback.onResult(result.code, result.stdoutText, result.stderrText) }
            }
        }
    }

    /**
     * Return the exact backend this caller may use. The returned value is also
     * passed to execution, preventing a backend switch between check and use.
     */
    private fun authorizedBackend(uid: Int): PrivilegeBackend? {
        val backend = PrivilegeManager.refresh().activeBackend
        return BackendAuthorization.select(backend) {
            PrivilegeManager.isGrantedFor(uid, it)
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.i(TAG, "Privilege service bound")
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

        // API v2 clients start getGrantIntent() from their foreground process.
        // Keep this notification for older clients that cannot do that yet.
        GrantRequestNotifier.notify(this, label)
    }

    /**
     * Launch the overlay as the shell user or the device owner. Their activity
     * starts are not subject to the background restriction that applies to us.
     */
    private fun startOverlayThroughPrivilege(): Boolean = runCatching {
        val request = PendingGrantRequests.requests.value.firstOrNull() ?: return false
        val component = ComponentName(this, GrantRequestActivity::class.java).flattenToShortString()
        PrivilegeManager.exec(
            "am start -a ${GrantRequestActivity.ACTION_REQUEST_PERMISSION} " +
                "--ei ${GrantRequestActivity.EXTRA_REQUEST_UID} ${request.uid} " +
                "--es ${GrantRequestActivity.EXTRA_LAUNCH_TOKEN} '${request.launchToken}' " +
                "-n $component"
        ).isSuccess
    }.getOrDefault(false)

    companion object {
        private const val TAG = "PrivilegeService"

        const val ACTION_BIND = "com.latools.privilege.action.PRIVILEGE_SERVICE"
    }
}
