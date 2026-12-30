package com.example.zincdrop.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

data class PermissionSpec(
    val permission: String,
    val title: String,
    val rationale: String,
    val requiredForPairing: Boolean,
)

object PermissionHelper {
    const val ACCESS_LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    fun requiredPermissions(): List<PermissionSpec> {
        val list = mutableListOf<PermissionSpec>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list += PermissionSpec(
                permission = Manifest.permission.NEARBY_WIFI_DEVICES,
                title = "Nearby Wi-Fi Devices",
                rationale = "Creates and joins a direct Wi-Fi Direct link between phones with no router or location tracking.",
                requiredForPairing = true,
            )
        } else {
            list += PermissionSpec(
                permission = Manifest.permission.ACCESS_FINE_LOCATION,
                title = "Location",
                rationale = "Required by Android 12 and older to manage Wi-Fi Direct peer connections. ZincDrop never stores or sends your location.",
                requiredForPairing = true,
            )
        }

        if (Build.VERSION.SDK_INT >= 37) {
            list += PermissionSpec(
                permission = ACCESS_LOCAL_NETWORK_PERMISSION,
                title = "Local Network",
                rationale = "Required on Android 17 to open direct TCP sockets between the two paired phones over Wi-Fi Direct.",
                requiredForPairing = true,
            )
        }

        list += PermissionSpec(
            permission = Manifest.permission.CAMERA,
            title = "Camera",
            rationale = "Scans the receiver's QR code to pair automatically in one step.",
            requiredForPairing = false,
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list += PermissionSpec(
                permission = Manifest.permission.POST_NOTIFICATIONS,
                title = "Notifications",
                rationale = "Shows live transfer speed, progress, and a cancel button while sending in the background.",
                requiredForPairing = false,
            )
        }

        return list
    }

    fun isGranted(context: Context, permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun missingPermissions(context: Context): List<PermissionSpec> {
        return requiredPermissions().filterNot { isGranted(context, it.permission) }
    }

    fun pairingPermissionsGranted(context: Context): Boolean {
        return requiredPermissions()
            .filter { it.requiredForPairing }
            .all { isGranted(context, it.permission) }
    }
}
