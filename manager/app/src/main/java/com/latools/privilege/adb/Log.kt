package com.latools.privilege.adb

import android.util.Log

/** Debug helper carried over from the Shizuku starter. */
internal fun String.logd(tag: String = "AdbClient") {
    Log.d(tag, this)
}