package com.latools.privilege.ui.screen.superuser

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.latools.privilege.PrivilegeApi
import com.latools.privilege.privilege.PrivilegeManager
import com.latools.privilege.ui.component.SearchStatus
import com.latools.privilege.ui.LocalUiMode
import com.latools.privilege.ui.UiMode
import com.latools.privilege.ui.navigation3.Navigator
import com.latools.privilege.ui.navigation3.Route
import com.latools.privilege.ui.viewmodel.SuperUserViewModel

@Composable
fun SuperUserPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val viewModel = viewModel<SuperUserViewModel>()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val latestIsCurrentPage by rememberUpdatedState(isCurrentPage)
    val initialResumeHandled = rememberSaveable { mutableStateOf(false) }

    // Access can be granted from the authorization sheet while this list is
    // already composed, so follow the hub's grant revision and reload on change.
    val grantRevision by PrivilegeManager.grantRevision.collectAsStateWithLifecycle()
    var seenGrantRevision by rememberSaveable { mutableIntStateOf(grantRevision) }
    LaunchedEffect(grantRevision, isCurrentPage) {
        if (grantRevision != seenGrantRevision) {
            seenGrantRevision = grantRevision
            if (isCurrentPage) {
                viewModel.loadAppList(force = true)
            } else {
                viewModel.markNeedRefresh()
            }
        }
    }

    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage) {
            val state = viewModel.uiState.value
            if (!state.hasLoaded && !state.isRefreshing) {
                viewModel.initializePreferences()
                viewModel.loadAppList()
            }
        } else if (!uiState.searchStatus.isCollapsed()) {
            viewModel.updateSearchStatus(uiState.searchStatus.copy(searchText = "", current = SearchStatus.Status.COLLAPSED))
        }
    }

    LifecycleResumeEffect(Unit) {
        if (initialResumeHandled.value && latestIsCurrentPage) {
            val state = viewModel.uiState.value
            if (!state.isRefreshing) {
                if (!state.hasLoaded) {
                    viewModel.initializePreferences()
                    viewModel.loadAppList()
                } else if (viewModel.isNeedRefresh) {
                    viewModel.loadAppList(resort = false)
                }
            }
        }
        initialResumeHandled.value = true
        onPauseOrDispose {}
    }

    val onSearchTextChange: (String) -> Unit = viewModel::updateSearchText
    val onToggleShowSystemApps: () -> Unit = {
        viewModel.toggleShowSystemApps()
    }
    val onToggleShowOnlyPrimaryUserApps: () -> Unit = {
        viewModel.toggleShowOnlyPrimaryUserApps()
    }
    // Tapping an app opens the grant dialog: the KernelSU profile page that used
    // to own this was removed with the rest of the dead profile editing.
    var grantTarget by remember { mutableStateOf<GroupedApps?>(null) }
    val onOpenProfile: (GroupedApps) -> Unit = { grantTarget = it }
    val actions = SuperUserActions(
        onRefresh = { viewModel.loadAppList(force = true) },
        onSearchTextChange = onSearchTextChange,
        onSearchStatusChange = viewModel::updateSearchStatus,
        onClearSearch = { onSearchTextChange("") },
        onToggleShowSystemApps = onToggleShowSystemApps,
        onToggleShowOnlyPrimaryUserApps = onToggleShowOnlyPrimaryUserApps,
        onUpdateSortConfig = { viewModel.updateSortConfig(it) },
        onOpenProfile = onOpenProfile,
    )

    when (LocalUiMode.current) {
        UiMode.Miuix -> SuperUserPagerMiuix(
            uiState = uiState,
            actions = actions,
            bottomInnerPadding = bottomInnerPadding,
        )

        UiMode.Material -> SuperUserPagerMaterial(
            uiState = uiState,
            actions = actions,
            bottomInnerPadding = bottomInnerPadding,
        )
    }

    AppGrantDialog(
        group = grantTarget,
        onDismiss = { grantTarget = null },
        onApply = { shizuku, dhizuku ->
            grantTarget?.let { target ->
                // Reconciles against the backends the app declares, so an app
                // that never asked for one of them cannot be granted it.
                PrivilegeApi.setAppProfile(
                    PrivilegeApi.Profile(
                        name = target.primary.displayIdentifier,
                        currentUid = target.uid,
                        allowSu = true,
                        allowShizuku = shizuku,
                        allowDhizuku = dhizuku,
                    )
                )
            }
            grantTarget = null
            viewModel.loadAppList(force = true)
        },
    )
}
