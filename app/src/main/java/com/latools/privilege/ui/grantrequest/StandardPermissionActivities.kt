package com.latools.privilege.ui.grantrequest

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.latools.privilege.data.repository.SettingsRepositoryImpl
import com.latools.privilege.grant.PendingGrant
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.component.grantrequest.MaterialGrantRequestSheet
import com.latools.privilege.ui.component.grantrequest.MiuixGrantRequestSheet
import com.latools.privilege.ui.theme.PrivilegeTheme
import com.latools.privilege.ui.theme.ThemeController
import com.rosan.dhizuku.aidl.IDhizukuRequestPermissionListener
import com.rosan.dhizuku.shared.DhizukuVariables
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED
import rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME


/**
 * 当前这个授权页是被谁拉起来的（API 34 公开方法，低版本反射）。
 *
 * Shizuku/Dhizuku 的授权页本来就该由**服务端**拉起：服务端→uid/pid→弹窗→回信。
 * 但如果第三方应用自己 startActivity 拉起本页，它就能带着自己的 uid 骗用户点“允许”，
 * 而本页会直接 grantApp —— 这是一条绕过“服务端发起”的提权路径。
 *
 * 返回 -1 表示读不到（低版本/反射被拦），此时保持原行为，避免误伤正常授权流程。
 */
private fun launchedFromUidCompat(activity: android.app.Activity): Int {
    return try {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            activity.launchedFromUid
        } else {
            @Suppress("PrivateApi")
            (android.app.Activity::class.java.getMethod("getLaunchedFromUid").invoke(activity) as? Int) ?: -1
        }
    } catch (_: Throwable) {
        -1
    }
}

/**
 * 普通第三方应用直接拉起授权页 → 视为可疑。
 * 系统/root/shell（0/1000/2000）、本应用自身、Dhizuku 所有者允许。
 */
private fun isSelfLaunched(activity: android.app.Activity): Boolean {
    val from = launchedFromUidCompat(activity)
    if (from < 0) return false
    if (from == 0 || from == 1000 || from == 2000) return false
    if (from == activity.applicationInfo.uid) return false
    val dhizukuOwnerUid = runCatching {
        activity.packageManager.getApplicationInfo(
            com.rosan.dhizuku.api.Dhizuku.getOwnerPackageName(), 0
        ).uid
    }.getOrDefault(-1)
    if (from == dhizukuOwnerUid) return false
    return true
}

/** Permission UI expected by an unmodified Shizuku client. */
class ShizukuPermissionActivity : ComponentActivity() {
    private var answered = false
    private var uid = -1
    private var pid = -1
    private var requestCode = -1
    private var request: PendingGrant? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uid = intent.getIntExtra("uid", -1)
        pid = intent.getIntExtra("pid", -1)
        requestCode = intent.getIntExtra("requestCode", -1)
        val info = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra("applicationInfo", ApplicationInfo::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra("applicationInfo")
        }
        if (uid < 0 || pid < 0 || requestCode < 0 || info == null || info.uid != uid) {
            finish()
            return
        }
        request = PendingGrant(
            uid, info.packageName, packageManager.getApplicationLabel(info).toString(),
            setOf(PrivilegeBackend.SHIZUKU), null,
        )
        setContent { StandardPermissionSheet(requireNotNull(request), info, ::answer) }
    }

    private fun answer(allowed: Boolean) {
        if (answered) return
        answered = true
        Shizuku.dispatchPermissionConfirmationResult(uid, pid, requestCode, Bundle().apply {
            putBoolean(REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
            putBoolean(REQUEST_PERMISSION_REPLY_IS_ONETIME, false)
        })
        request?.let { pending ->
            if (allowed) {
                PrivilegeManager.grantApp(
                    pending.uid,
                    pending.packageName,
                    pending.label,
                    PrivilegeBackend.SHIZUKU,
                )
            } else {
                PrivilegeManager.revokeApp(pending.uid, PrivilegeBackend.SHIZUKU)
            }
        }
        finish()
    }

    override fun onDestroy() {
        if (!answered && uid >= 0 && pid >= 0 && requestCode >= 0) answer(false)
        super.onDestroy()
    }
}

/** Permission UI expected by an unmodified Dhizuku client. */
class DhizukuPermissionActivity : ComponentActivity() {
    private var answered = false
    private var listener: IDhizukuRequestPermissionListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = listOfNotNull(intent.extras, intent.getBundleExtra("bundle"))
            .firstOrNull { it.containsKey(DhizukuVariables.PARAM_CLIENT_UID) }
        val uid = data?.getInt(DhizukuVariables.PARAM_CLIENT_UID, -1) ?: -1
        listener = data?.getBinder(DhizukuVariables.PARAM_CLIENT_REQUEST_PERMISSION_BINDER)
            ?.let(IDhizukuRequestPermissionListener.Stub::asInterface)
        val packageName = packageManager.getPackagesForUid(uid)?.firstOrNull()
        val info = packageName?.let {
            runCatching { packageManager.getApplicationInfo(it, 0) }.getOrNull()
        }
        if (uid < 0 || listener == null || info == null || info.uid != uid) {
            answer(false)
            return
        }
        if (PrivilegeManager.isBlocked(uid)) {
            answer(false)
            return
        }
        val request = PendingGrant(
            uid, info.packageName, packageManager.getApplicationLabel(info).toString(),
            setOf(PrivilegeBackend.DHIZUKU), null,
        )
        setContent {
            StandardPermissionSheet(request, info) { allow ->
                val persisted = allow && PrivilegeManager.grantApp(
                    request.uid, request.packageName, request.label, PrivilegeBackend.DHIZUKU,
                )
                answer(persisted)
            }
        }
    }

    private fun answer(allowed: Boolean) {
        if (answered) return
        answered = true
        runCatching {
            listener?.onRequestPermission(
                if (allowed) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED,
            )
        }
        finish()
    }

    override fun onDestroy() {
        if (!answered) answer(false)
        super.onDestroy()
    }
}

@Composable
private fun StandardPermissionSheet(
    request: PendingGrant,
    appInfo: ApplicationInfo,
    onDecision: (Boolean) -> Unit,
) {
    val settings = remember { SettingsRepositoryImpl() }
    val mode = remember { UiMode.fromValue(settings.uiMode) }
    val appSettings = remember { ThemeController.getAppSettings() }
    var submitting by remember { mutableStateOf(false) }
    val decide: (Boolean) -> Unit = { allowed ->
        if (!submitting) {
            submitting = true
            onDecision(allowed)
        }
    }
    PrivilegeTheme(appSettings = appSettings, uiMode = mode) {
        Box(Modifier.fillMaxSize()) {
            when (mode) {
                UiMode.Miuix -> MiuixGrantRequestSheet(request, appInfo, submitting, decide)
                UiMode.Material -> MaterialGrantRequestSheet(request, appInfo, submitting, decide)
            }
        }
    }
}
