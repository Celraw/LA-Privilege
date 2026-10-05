package com.latools.privilege.server

import android.app.Service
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
import com.latools.privilege.ui.MainActivity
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

        override fun getBackendName(): String = PrivilegeManager.refresh().activeBackend.displayName

        override fun isGranted(): Boolean = PrivilegeManager.isGrantedFor(Binder.getCallingUid())

        override fun requestGrant(callback: IPrivilegeCallback) {
            val uid = Binder.getCallingUid()
            if (PrivilegeManager.isGrantedFor(uid)) {
                runCatching { callback.onGrantResult(true) }
                return
            }
            // Do not let an app spam the user with prompts right after a rejection.
            if (PendingGrantRequests.isCoolingDown(uid)) {
                runCatching { callback.onGrantResult(false) }
                return
            }
            val (packageName, label) = PrivilegeManager.describeUid(uid)
            PendingGrantRequests.add(uid, packageName, label, callback)
            promptUser(packageName)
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

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Bring our own UI forward so the user can approve the request. */
    private fun promptUser(packageName: String) {
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            )
        }.onFailure { Log.w(TAG, "cannot prompt user for $packageName", it) }
    }

    companion object {
        private const val TAG = "PrivilegeService"

        const val ACTION_BIND = "com.latools.privilege.action.PRIVILEGE_SERVICE"

        /** Backend name reported to clients when nothing is connected. */
        val DISCONNECTED: PrivilegeBackend = PrivilegeBackend.NONE
    }
}
