package com.latools.privilege.ui.component.grantrequest

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.latools.privilege.R
import com.latools.privilege.grant.PendingGrant
import com.latools.privilege.grant.PendingGrantRequests
import com.latools.privilege.privilege.PrivilegeBackend
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.server.GrantRequestNotifier
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode

/**
 * Surfaces authorization requests coming from other applications.
 *
 * Mounted once above the navigation host, so a request can appear whatever page
 * the user happens to be on. When the hub is in the background the request is
 * raised by `GrantRequestActivity` instead, which draws the same sheet on top
 * of the requesting app.
 */
@Composable
fun GrantRequestHost() {
    val requests by PendingGrantRequests.requests.collectAsStateWithLifecycle()
    val request = requests.firstOrNull() ?: return
    val context = LocalContext.current
    val appInfo = rememberApplicationInfo(request.packageName)

    var submitting by remember(request.uid) { mutableStateOf(false) }

    val onDecision: (Boolean) -> Unit = { granted ->
        if (!submitting) {
            submitting = true
            resolveGrantRequest(context, request, granted)
            submitting = false
        }
    }

    when (LocalUiMode.current) {
        UiMode.Miuix -> MiuixGrantRequestSheet(request, appInfo, submitting, onDecision)
        UiMode.Material -> MaterialGrantRequestSheet(request, appInfo, submitting, onDecision)
    }
}

/**
 * Apply the user's answer and hand it back to the client that is waiting on it.
 *
 * Shared by the in-app host and the translucent overlay activity so both paths
 * book-keep identically.
 */
internal fun resolveGrantRequest(context: Context, request: PendingGrant, granted: Boolean) {
    if (granted) {
        PrivilegeManager.grantApp(request.uid, request.packageName, request.label)
    }
    PendingGrantRequests.resolve(request.uid, granted)
    GrantRequestNotifier.cancel(context)
    Toast.makeText(
        context,
        context.getString(
            if (granted) R.string.grant_request_granted else R.string.grant_request_denied,
            request.label,
        ),
        Toast.LENGTH_SHORT,
    ).show()
}

/** Human readable name of the backend the granted privilege would come from. */
@Composable
internal fun backendLabelOf(backend: PrivilegeBackend): String = stringResource(
    when (backend) {
        PrivilegeBackend.SHIZUKU -> R.string.grant_request_backend_shizuku
        PrivilegeBackend.DHIZUKU -> R.string.grant_request_backend_dhizuku
        PrivilegeBackend.NONE -> R.string.grant_request_backend_none
    }
)

/** Resolve the requesting package to an [ApplicationInfo] so we can draw its icon. */
@Composable
internal fun rememberApplicationInfo(packageName: String): ApplicationInfo? {
    val context = LocalContext.current
    return remember(packageName) {
        if (packageName.isBlank()) return@remember null
        runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
        }.getOrNull()
    }
}
