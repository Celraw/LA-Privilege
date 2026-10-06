package com.latools.privilege.privilege

import android.content.Context
import com.latools.privilege.grant.GrantStore
import com.rosan.dhizuku.aidl.IDhizukuClient
import com.rosan.dhizuku.server_api.DhizukuProvider
import com.rosan.dhizuku.server_api.DhizukuService

/** Official Dhizuku provider contract exposed by this device-owner app. */
class DhizukuServerProvider : DhizukuProvider() {
    override fun onCreateService(client: IDhizukuClient): DhizukuService =
        LaDhizukuService(requireNotNull(context), client)
}

private class LaDhizukuService(
    context: Context,
    client: IDhizukuClient,
) : DhizukuService(context, DeviceOwnerManager.adminComponent, client) {

    override fun getVersionName(): String = "LA Privilege (Dhizuku 2.6 compatible)"

    override fun checkCallingPermission(func: String?, callingUid: Int, callingPid: Int): Boolean =
        DeviceOwnerManager.isDeviceOwner &&
            GrantStore(mContext).isGranted(callingUid, PrivilegeBackend.DHIZUKU)
}
