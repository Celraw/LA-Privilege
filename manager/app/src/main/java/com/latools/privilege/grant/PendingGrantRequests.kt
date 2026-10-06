package com.latools.privilege.grant

import com.latools.privilege.IPrivilegeCallback
import com.latools.privilege.privilege.PrivilegeBackend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * An app that bound to the exported privilege service and is waiting for the
 * user to decide. [callback] is completed once the decision is made so the
 * client can continue without polling.
 */
data class PendingGrant(
    val uid: Int,
    val packageName: String,
    val label: String,
    /** The backends the requester declares; those are what can be granted. */
    val backends: Set<PrivilegeBackend>,
    val callback: IPrivilegeCallback?,
    /** One-time capability required to open this request's authorization UI. */
    val launchToken: String = UUID.randomUUID().toString(),
)

/** In-memory queue of grant requests; the UI observes [requests]. */
object PendingGrantRequests {

    private val _requests = MutableStateFlow<List<PendingGrant>>(emptyList())
    val requests: StateFlow<List<PendingGrant>> = _requests.asStateFlow()

    fun add(
        uid: Int,
        packageName: String,
        label: String,
        backends: Set<PrivilegeBackend>,
        callback: IPrivilegeCallback?,
    ) {
        _requests.value = _requests.value.filterNot { it.uid == uid } +
            PendingGrant(uid, packageName, label, backends, callback)
    }

    fun remove(uid: Int): PendingGrant? {
        val found = _requests.value.firstOrNull { it.uid == uid }
        _requests.value = _requests.value.filterNot { it.uid == uid }
        return found
    }

    fun peek(uid: Int): PendingGrant? = _requests.value.firstOrNull { it.uid == uid }

    /**
     * Drop [uid] from the queue and hand the user's decision back to the client
     * that is waiting on it. The callback is best effort: the caller may have
     * died or unbound in the meantime, which must not strand the queue.
     */
    fun resolve(uid: Int, granted: Boolean): PendingGrant? {
        val request = remove(uid) ?: return null
        runCatching { request.callback?.onGrantResult(granted) }
        return request
    }

    /** Drop every queued request, telling each waiting client it was denied. */
    fun clear() {
        _requests.value.forEach { request ->
            runCatching { request.callback?.onGrantResult(false) }
        }
        _requests.value = emptyList()
    }
}
