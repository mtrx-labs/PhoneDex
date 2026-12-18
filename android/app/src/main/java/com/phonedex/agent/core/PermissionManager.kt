package com.phonedex.agent.core

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import androidx.core.content.ContextCompat
import com.phonedex.agent.accessibility.PhoneDexAccessibilityService
import com.phonedex.agent.projection.MediaProjectionPromptActivity
import com.phonedex.agent.projection.ScreenCaptureService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class CapabilitySnapshot(
    val accessibilityEnabled: Boolean,
    val overlayGranted: Boolean,
    val micGranted: Boolean,
    val contactsGranted: Boolean,
    val dndPolicyGranted: Boolean,
    val notificationsGranted: Boolean,
    val mediaProjectionActive: Boolean
)

@Singleton
class PermissionManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun snapshot(): CapabilitySnapshot {
        return CapabilitySnapshot(
            accessibilityEnabled = isAccessibilityServiceEnabled(),
            overlayGranted = Settings.canDrawOverlays(context),
            micGranted = hasPermission(Manifest.permission.RECORD_AUDIO),
            contactsGranted = hasPermission(Manifest.permission.READ_CONTACTS),
            dndPolicyGranted = isDndAccessGranted(),
            notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                true
            },
            mediaProjectionActive = ScreenCaptureService.isActive
        )
    }

    fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun isAccessibilityServiceEnabled(): Boolean {
        val expected = ComponentName(context, PhoneDexAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            val comp = ComponentName.unflattenFromString(splitter.next())
            if (comp == expected) return true
        }
        return false
    }

    fun isDndAccessGranted(): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        return nm?.isNotificationPolicyAccessGranted == true
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openDndPolicySettings() {
        val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun launchMediaProjectionPrompt() {
        val intent = Intent(context, MediaProjectionPromptActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
