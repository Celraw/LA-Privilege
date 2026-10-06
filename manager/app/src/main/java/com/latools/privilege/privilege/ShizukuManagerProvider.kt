package com.latools.privilege.privilege

import android.os.Bundle
import android.util.Log
import androidx.core.os.bundleOf
import moe.shizuku.api.BinderContainer
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_TOKEN
import rikka.shizuku.ShizukuProvider
import rikka.shizuku.server.ktx.workerHandler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shizuku's manager-side provider, ported from
 * `moe.shizuku.manager.ShizukuManagerProvider`.
 *
 * A user-service process reports back to `<manager>.shizuku` as soon as it has
 * created its binder (`moe.shizuku.starter.ServiceStarter`), and the manager has
 * to answer that call by attaching the user service and handing back the server
 * binder. The plain client provider only knows the two client methods, so
 * without this the `bindUserService` call never completes and the shell layer
 * stays unusable even though the server is up.
 *
 * This app is its own manager, so it declares this provider on
 * `${applicationId}.shizuku` - the same authority the server pushes binders to.
 */
class ShizukuManagerProvider : ShizukuProvider() {

    companion object {
        private const val TAG = "ShizukuManagerProvider"

        /** Must match [ShizukuProvider] and rikka.shizuku.server.ShizukuService. */
        private const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"

        private const val METHOD_SEND_USER_SERVICE = "sendUserService"

        private const val WAIT_FOR_BINDER_SECONDS = 5L
    }

    override fun onCreate(): Boolean {
        disableAutomaticSuiInitialization()
        return super.onCreate()
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (extras == null) return null

        if (method != METHOD_SEND_USER_SERVICE) {
            return super.call(method, arg, extras)
        }

        return try {
            extras.classLoader = BinderContainer::class.java.classLoader

            val token = extras.getString(USER_SERVICE_ARG_TOKEN) ?: return null
            val binder = extras.getParcelable<BinderContainer>(EXTRA_BINDER)?.binder ?: return null

            val countDownLatch = CountDownLatch(1)
            var reply: Bundle? = Bundle()

            val listener = object : Shizuku.OnBinderReceivedListener {

                override fun onBinderReceived() {
                    try {
                        Shizuku.attachUserService(
                            binder,
                            bundleOf(USER_SERVICE_ARG_TOKEN to token)
                        )
                        reply!!.putParcelable(EXTRA_BINDER, BinderContainer(Shizuku.getBinder()))
                    } catch (e: Throwable) {
                        Log.e(TAG, "attachUserService $token", e)
                        reply = null
                    }

                    Shizuku.removeBinderReceivedListener(this)

                    countDownLatch.countDown()
                }
            }

            Shizuku.addBinderReceivedListenerSticky(listener, workerHandler)

            if (!countDownLatch.await(WAIT_FOR_BINDER_SECONDS, TimeUnit.SECONDS)) {
                Log.e(TAG, "binder not received in ${WAIT_FOR_BINDER_SECONDS}s")
            }
            reply
        } catch (e: Throwable) {
            Log.e(TAG, "sendUserService", e)
            null
        }
    }
}
