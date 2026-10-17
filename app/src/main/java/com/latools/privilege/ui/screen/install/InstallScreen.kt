package com.latools.privilege.ui.screen.install

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.dropUnlessResumed
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.navigation3.LocalNavigator
import top.yukonga.miuix.kmp.basic.SnackbarHostState as MiuixSnackbarHostState

/**
 * The KernelSU Install page, repurposed as the activation page for the two
 * built-in privilege compatibility layers.
 *
 * The page skeleton is unchanged (same route, same Scaffold / TopBar / cards);
 * only the content changed from installing a kernel to activating privilege.
 */
@Composable
fun InstallScreen() {
    val navigator = LocalNavigator.current
    val state = rememberActivationState()
    val onBack = dropUnlessResumed { navigator.pop() }

    when (LocalUiMode.current) {
        UiMode.Miuix -> {
            val snackbarHost = remember { MiuixSnackbarHostState() }
            ActivationScreenMiuix(state, onBack, snackbarHost)
        }

        UiMode.Material -> {
            val snackbarHost = remember { SnackbarHostState() }
            ActivationScreenMaterial(state, onBack, snackbarHost)
        }
    }
}
