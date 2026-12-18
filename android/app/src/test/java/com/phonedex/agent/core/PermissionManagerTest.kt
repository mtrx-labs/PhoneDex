package com.phonedex.agent.core

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.phonedex.agent.accessibility.PhoneDexAccessibilityService
import com.phonedex.agent.projection.MediaProjectionPromptActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PermissionManagerTest {

    private lateinit var app: Application
    private lateinit var manager: PermissionManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            null
        )
        manager = PermissionManager(app)
    }

    @Test
    fun `snapshot reports missing permissions on fresh install`() {
        val snapshot = manager.snapshot()
        assertFalse(snapshot.accessibilityEnabled)
        assertFalse(snapshot.micGranted)
        assertFalse(snapshot.contactsGranted)
        assertFalse(snapshot.mediaProjectionActive)
        assertFalse(snapshot.dndPolicyGranted)
        assertFalse(snapshot.notificationsGranted)
    }

    @Test
    fun `runtime permissions are reflected in snapshot`() {
        assertFalse(manager.hasPermission(Manifest.permission.RECORD_AUDIO))
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertTrue(manager.hasPermission(Manifest.permission.RECORD_AUDIO))
        assertTrue(manager.snapshot().micGranted)

        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(manager.snapshot().notificationsGranted)

        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        assertTrue(manager.snapshot().contactsGranted)
    }

    @Test
    fun `accessibility service detection matches canonical and shorthand component names`() {
        val expected = ComponentName(app, PhoneDexAccessibilityService::class.java)
        assertFalse(manager.isAccessibilityServiceEnabled())

        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "com.other.app/com.other.app.OtherService:${expected.flattenToString()}"
        )
        assertTrue(manager.isAccessibilityServiceEnabled())

        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${expected.packageName}/.accessibility.PhoneDexAccessibilityService"
        )
        assertTrue(manager.isAccessibilityServiceEnabled())

        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "com.other.app/com.other.app.OtherService"
        )
        assertFalse(manager.isAccessibilityServiceEnabled())
    }

    @Test
    fun `settings intents target the correct system screens`() {
        manager.openAccessibilitySettings()
        val accessibility = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, accessibility.action)
        assertTrue(accessibility.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        manager.openOverlaySettings()
        val overlay = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, overlay.action)
        assertEquals(Uri.parse("package:${app.packageName}"), overlay.data)
        assertTrue(overlay.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        manager.openDndPolicySettings()
        val dnd = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS, dnd.action)
        assertTrue(dnd.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        manager.launchMediaProjectionPrompt()
        val projection = shadowOf(app).nextStartedActivity
        assertEquals(
            ComponentName(app, MediaProjectionPromptActivity::class.java),
            projection.component
        )
    }

    @Test
    fun `dnd policy access state drives snapshot`() {
        val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE)
            as android.app.NotificationManager
        shadowOf(notificationManager).setNotificationPolicyAccessGranted(true)
        assertTrue(manager.isDndAccessGranted())
        assertTrue(manager.snapshot().dndPolicyGranted)
    }
}
