package com.latools.privilege.receiver

import android.app.admin.DeviceAdminReceiver

/**
 * Device admin entry point.
 *
 * Turning this receiver into the **device owner** is what switches the Dhizuku
 * compatibility layer on: once this app owns the device it can hand
 * device-owner privilege to other apps through the exported PrivilegeService.
 *
 * Setting a device owner is deliberately *not* silent — the user triggers it
 * from the activation sheet, and Android only accepts it while the device has
 * no accounts, no app cloning and no secondary user/profile.
 */
class PrivilegeDeviceAdminReceiver : DeviceAdminReceiver()
