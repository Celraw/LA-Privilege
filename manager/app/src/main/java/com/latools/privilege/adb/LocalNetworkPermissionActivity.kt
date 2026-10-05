package com.latools.privilege.adb

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat

/**
 * Asks for ACCESS_LOCAL_NETWORK, the runtime permission Android 16+ requires
 * before an app may use mDNS ([moe.shizuku.manager.adb.AdbMdns]) to find the
 * wireless-debugging ports.
 *
 * Declaring the permission in the manifest is not enough: without an explicit
 * request the system only shows its transient "access local network devices"
 * consent over and over, and discovery keeps failing. Shizuku's own manager
 * requests it the same way, which is why it only ever asks once.
 *
 * The activity draws nothing; it exists only to own the permission request, and
 * finishes as soon as the user answers. It is a plain Activity on purpose so it
 * keeps working under this app's platform theme.
 */
@RequiresApi(Build.VERSION_CODES.R)
class LocalNetworkPermissionActivity : Activity() {

    companion object {

        private const val TAG = "LocalNetworkPermission"

        private const val REQUEST_CODE = 0x4C4E

        /** Runtime permissions need the name at runtime; the constant is API 36+. */
        private const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

        private const val MIN_API = 36

        /**
         * Request the permission when it is missing. Safe to call from anywhere:
         * it does nothing when the app already holds it or the platform is older.
         */
        fun ensure(context: Context) {
            if (Build.VERSION.SDK_INT < MIN_API) return
            if (context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) return

            try {
                context.startActivity(
                    Intent(context, LocalNetworkPermissionActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Throwable) {
                Log.w(TAG, "cannot ask for $PERMISSION", e)
            }
        }

        fun isGranted(context: Context): Boolean =
            Build.VERSION.SDK_INT < MIN_API ||
                context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (isGranted(this)) {
            finish()
            return
        }

        Log.i(TAG, "requesting $PERMISSION")
        ActivityCompat.requestPermissions(this, arrayOf(PERMISSION), REQUEST_CODE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE) {
            Log.i(TAG, "ACCESS_LOCAL_NETWORK granted=${isGranted(this)}")
        }
        finish()
    }
}