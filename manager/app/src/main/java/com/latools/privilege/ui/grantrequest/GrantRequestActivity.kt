package com.latools.privilege.ui.grantrequest

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.latools.privilege.data.repository.SettingsRepositoryImpl
import com.latools.privilege.grant.PendingGrantRequests
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.component.grantrequest.MaterialGrantRequestSheet
import com.latools.privilege.ui.component.grantrequest.MiuixGrantRequestSheet
import com.latools.privilege.ui.component.grantrequest.rememberApplicationInfo
import com.latools.privilege.ui.component.grantrequest.resolveGrantRequest
import com.latools.privilege.ui.theme.PrivilegeTheme
import com.latools.privilege.ui.theme.ThemeController

/**
 * Half-screen authorization sheet drawn on top of the app that asked for
 * privilege.
 *
 * The activity is themed translucent and paints no background of its own, so
 * the app underneath stays visible while the sheet covers the lower half - the
 * same shape InstallerX-Revived uses for its install sheet. Starting an
 * activity from the background is otherwise forbidden, which is why the hub
 * needs the overlay permission before it can rely on this path.
 */
class GrantRequestActivity : ComponentActivity() {

    private var shownUid: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.action != ACTION_REQUEST_PERMISSION) {
            finish()
            return
        }
        val requestedUid = intent.getIntExtra(EXTRA_REQUEST_UID, -1)
        val launchToken = intent.getStringExtra(EXTRA_LAUNCH_TOKEN)
        if (requestedUid < 0 || launchToken.isNullOrBlank()) {
            finish()
            return
        }
        setContent {
            GrantRequestOverlay(
                requestedUid = requestedUid,
                launchToken = launchToken,
                onShown = { shownUid = it },
                onFinished = { finish() },
            )
        }
    }

    companion object {
        const val ACTION_REQUEST_PERMISSION =
            "com.latools.privilege.action.REQUEST_PERMISSION"
        const val EXTRA_REQUEST_UID = "com.latools.privilege.extra.REQUEST_UID"
        const val EXTRA_LAUNCH_TOKEN = "com.latools.privilege.extra.LAUNCH_TOKEN"

        fun createIntent(context: Context, uid: Int, launchToken: String): Intent =
            Intent(context, GrantRequestActivity::class.java).apply {
                action = ACTION_REQUEST_PERMISSION
                putExtra(EXTRA_REQUEST_UID, uid)
                putExtra(EXTRA_LAUNCH_TOKEN, launchToken)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_USER_ACTION,
                )
            }
    }

    override fun onDestroy() {
        // Dismissed without an answer (back gesture, or the task going away):
        // deny it so the client is never left waiting on a callback forever.
        shownUid?.let { uid ->
            PendingGrantRequests.peek(uid)?.let { PendingGrantRequests.resolve(uid, false) }
        }
        super.onDestroy()
    }
}

@Composable
private fun GrantRequestOverlay(
    requestedUid: Int,
    launchToken: String,
    onShown: (Int) -> Unit,
    onFinished: () -> Unit,
) {
    val requests by PendingGrantRequests.requests.collectAsStateWithLifecycle()
    val request = requests.firstOrNull {
        it.uid == requestedUid && it.launchToken == launchToken
    }

    // Nothing left to ask: drop the overlay instead of showing an empty sheet.
    LaunchedEffect(request) {
        if (request == null) onFinished()
    }
    if (request == null) return

    LaunchedEffect(request.uid) { onShown(request.uid) }

    val context = LocalContext.current
    val appInfo = rememberApplicationInfo(request.packageName)
    val settingsRepo = remember { SettingsRepositoryImpl() }
    val appSettings = remember { ThemeController.getAppSettings() }
    val uiMode = remember { UiMode.fromValue(settingsRepo.uiMode) }

    var submitting by remember(request.uid) { mutableStateOf(false) }

    val onDecision: (Boolean) -> Unit = { granted ->
        if (!submitting) {
            submitting = true
            resolveGrantRequest(context, request, granted)
            onFinished()
        }
    }

    PrivilegeTheme(appSettings = appSettings, uiMode = uiMode) {
        // Deliberately no background here: the window is translucent and the
        // sheet brings its own scrim, so the requesting app stays visible.
        Box(modifier = Modifier.fillMaxSize()) {
            when (uiMode) {
                UiMode.Miuix -> MiuixGrantRequestSheet(request, appInfo, submitting, onDecision)
                UiMode.Material -> MaterialGrantRequestSheet(request, appInfo, submitting, onDecision)
            }
        }
    }
}
