package com.latools.privilege.grant

import com.latools.privilege.IPrivilegeCallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * An app that bound to the exported privilege service and is waiting for the
 * user to decide. [callback] is completed once the decision is made so the
 * client can continue without polling.
 */
data class PendingGrant(
    val uid: Int,
    val packageName: String,
    val label: String,
    val callback: IPrivilegeCallback?,
)

/** In-memory queue of grant requests; the UI observes [requests]. */
object PendingGrantRequests {

    private val _requests = MutableStateFlow<List<PendingGrant>>(emptyList())
    val requests: StateFlow<List<PendingGrant>> = _requests.asStateFlow()

    fun add(uid: Int, packageName: String, label: String, callback: IPrivilegeCallback?) {
        _requests.value = _requests.value.filterNot { it.uid == uid } +
            PendingGrant(uid, packageName, label, callback)
    }

    fun remove(uid: Int): PendingGrant? {
        val found = _requests.value.firstOrNull { it.uid == uid }
        _requests.value = _requests.value.filterNot { it.uid == uid }
        return found
    }

    fun peek(uid: Int): PendingGrant? = _requests.value.firstOrNull { it.uid == uid }
}
