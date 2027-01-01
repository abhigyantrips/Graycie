package now.abhi.graycie

import org.junit.Assert.*
import org.junit.Test

class SnoozeCoordinatorTest {
    private class Store(initial: ManagerState) : StateStore {
        var state = initial
        override fun read() = state
        override fun write(state: ManagerState) { this.state = state }
    }
    private class Color(private val order: MutableList<String>) : GrayscaleSettings {
        var cleanupWorks = true
        var releases = 0
        override fun hasPermission() = true
        override fun setGrayscale(enabled: Boolean) = true
        override fun release(): Boolean { releases++; order += "color"; return cleanupWorks }
    }
    private class Notifications(private val order: MutableList<String>) : SnoozeNotifications {
        var ready = true
        var postWorks = true
        var posts = 0
        var cancels = 0
        var lastReenableManager: Boolean? = null
        override fun isReady() = ready
        override fun post(packageName: String, reenableManager: Boolean): Boolean {
            posts++
            lastReenableManager = reenableManager
            order += "notification"
            return ready && postWorks
        }
        override fun cancel() { cancels++ }
    }
    private class Access(private val order: MutableList<String>) : AccessibilityComponentControl {
        var enabled = true
        var accepts = true
        var throwSecurityOnDisable = false
        override fun enableOwnService(): Boolean { order += "enable"; if (accepts) enabled = true; return accepts }
        override fun disableOwnService(): Boolean {
            if (throwSecurityOnDisable) throw SecurityException("missing permission")
            order += "disable"
            if (accepts) enabled = false
            return accepts
        }
        override fun isOwnServiceEnabled() = enabled
    }
    private class Launcher(private val order: MutableList<String>) : SnoozeAppLauncher {
        var launches = 0
        override fun launch(packageName: String): Boolean { launches++; order += "launch"; return true }
    }

    private val order = mutableListOf<String>()
    private val store = Store(ManagerState(managerEnabled = true,
        ownsColorCorrection = true, snoozePackages = setOf("bank")))
    private val color = Color(order)
    private val engine = PolicyEngine("manager", store, color, { true })
    private val notifications = Notifications(order)
    private val access = Access(order)
    private val launcher = Launcher(order)
    private val phases = mutableListOf<ManagerStatus>()
    private val subject = SnoozeCoordinator(engine, notifications, access, launcher, phases::add)

    @Test fun automaticSnoozeIsIdempotentAndExpectedDisconnectPreservesMaster() {
        var disables = 0
        assertTrue(subject.automatic("bank") { disables++; order += "disableSelf" })
        assertFalse(subject.automatic("bank") { disables++ })
        engine.onDisconnected()
        engine.onDisconnected()
        assertEquals(1, disables)
        assertEquals(1, notifications.posts)
        assertEquals(1, color.releases)
        assertTrue(engine.state.managerEnabled)
        assertEquals("bank", engine.state.snoozedForPackage)
        assertEquals(listOf("notification", "color", "disableSelf"), order)
        assertEquals(true, notifications.lastReenableManager)
    }

    @Test fun automaticSnoozeWorksWhileManagerIsOffAndOnlyRestoresPermission() {
        engine.setEnabled(false)
        order.clear()
        val releasesBeforeSnooze = color.releases

        var disables = 0
        assertTrue(subject.automatic("bank") { disables++; order += "disableSelf" })
        engine.onDisconnected()

        assertEquals(1, disables)
        assertFalse(engine.state.managerEnabled)
        assertEquals("bank", engine.state.snoozedForPackage)
        assertEquals(false, notifications.lastReenableManager)
        assertTrue(subject.resume())
        assertTrue(subject.onServiceConnected())
        assertFalse(engine.state.managerEnabled)
        assertNull(engine.state.snoozedForPackage)
        engine.onConnected()
        assertEquals(releasesBeforeSnooze, color.releases)
        assertEquals(listOf("notification", "disableSelf", "enable"), order)
    }

    @Test fun safeLaunchWhileManagerIsOffDoesNotTouchColorCorrection() {
        engine.setEnabled(false)
        order.clear()
        val releasesBeforeSnooze = color.releases

        assertTrue(subject.openSafely("bank"))
        assertEquals(listOf("notification", "disable", "launch"), order)
        assertEquals(releasesBeforeSnooze, color.releases)
        assertFalse(engine.state.managerEnabled)
    }

    @Test fun missingNotificationNeverDisablesOrPersistsSnooze() {
        notifications.ready = false
        var disabled = false
        assertFalse(subject.automatic("bank") { disabled = true })
        assertFalse(disabled)
        assertNull(engine.state.snoozedForPackage)
        assertNotNull(engine.state.error)
    }

    @Test fun notificationDeliveryFailureRollsBackBeforeDisabling() {
        notifications.postWorks = false
        var disabled = false
        assertFalse(subject.automatic("bank") { disabled = true })
        assertFalse(disabled)
        assertNull(engine.state.snoozedForPackage)
        assertTrue(engine.state.managerEnabled)
    }

    @Test fun cleanupFailureStillDisablesAndKeepsRecoveryError() {
        color.cleanupWorks = false
        assertTrue(subject.automatic("bank") { order += "disableSelf" })
        assertEquals(listOf("notification", "color", "disableSelf"), order)
        assertEquals("bank", engine.state.snoozedForPackage)
        assertTrue(engine.state.error!!.contains("Color"))
    }

    @Test fun safeLaunchDisablesAndConfirmsBeforeLaunching() {
        assertTrue(subject.openSafely("bank"))
        assertEquals(listOf("notification", "color", "disable", "launch"), order)
        assertEquals(1, launcher.launches)
    }

    @Test fun safeLaunchNeverLaunchesWhenDisableFails() {
        access.accepts = false
        assertFalse(subject.openSafely("bank"))
        assertEquals(0, launcher.launches)
        assertNull(engine.state.snoozedForPackage)
        assertEquals(1, notifications.cancels)
    }

    @Test fun resumeOnlyClearsAfterReconnect() {
        subject.automatic("bank") {}
        assertTrue(subject.resume())
        assertEquals("bank", engine.state.snoozedForPackage)
        assertTrue(subject.onServiceConnected())
        assertNull(engine.state.snoozedForPackage)
        assertEquals(1, notifications.cancels)
    }

    @Test fun resumeTimeoutRetainsSnoozeAndRecovery() {
        subject.automatic("bank") {}
        subject.resume()
        subject.resumeTimedOut()
        assertEquals("bank", engine.state.snoozedForPackage)
        assertEquals(0, notifications.cancels)
        assertTrue(engine.state.error!!.contains("did not reconnect"))
    }

    @Test fun persistedSnoozeSurvivesProcessRestartAndMissingServiceCheck() {
        subject.automatic("bank") {}
        val restarted = PolicyEngine("manager", store, color, { false })
        restarted.checkPrerequisites()
        restarted.onDisconnected()
        assertTrue(restarted.state.managerEnabled)
        assertEquals("bank", restarted.state.snoozedForPackage)
    }

    @Test fun defensiveMasterOffCancelsRecoveryWithoutReenablingAccessibility() {
        subject.automatic("bank") {}
        order.clear()
        subject.cancelByTurningOff()
        assertFalse(engine.state.managerEnabled)
        assertNull(engine.state.snoozedForPackage)
        assertEquals(1, notifications.cancels)
        assertFalse("enable" in order)
    }

    @Test fun fullStopRestoresColorDisablesAccessibilityAndRequiresExplicitReactivation() {
        assertTrue(subject.fullStop())
        assertEquals(listOf("color", "disable"), order)
        assertFalse(access.enabled)
        assertFalse(engine.state.managerEnabled)
        assertFalse(engine.state.ownsColorCorrection)
        assertNull(engine.state.snoozedForPackage)
        assertNull(engine.state.error)
        assertEquals(0, notifications.posts)
        assertEquals(ManagerStatus.DISABLED, phases.last())

        // Disconnect and later manual reconnect must neither repeat cleanup nor auto-enable management.
        engine.onDisconnected()
        assertEquals(1, color.releases)
        assertFalse(subject.onServiceConnected())
        engine.onConnected()
        assertFalse(engine.state.managerEnabled)
        assertEquals(1, color.releases)
    }

    @Test fun fullStopWhileManagerIsOffDisablesServiceWithoutTouchingColor() {
        engine.setEnabled(false)
        order.clear()
        val releasesBeforeStop = color.releases

        assertTrue(subject.fullStop())
        assertEquals(listOf("disable"), order)
        assertFalse(access.enabled)
        assertEquals(releasesBeforeStop, color.releases)
        assertFalse(engine.state.managerEnabled)
        assertNull(engine.state.error)
    }

    @Test fun fullStopWhileSnoozedCancelsRecoveryWithoutReenablingAccessibility() {
        subject.automatic("bank") { access.enabled = false }
        order.clear()

        assertTrue(subject.fullStop(serviceEnabled = false))
        assertFalse(engine.state.managerEnabled)
        assertNull(engine.state.snoozedForPackage)
        assertEquals(1, notifications.cancels)
        assertFalse("enable" in order)
        assertFalse(access.enabled)
    }

    @Test fun fullStopFallsBackToDisableSelfWhenSecureSettingsCannotDisable() {
        engine.setEnabled(false)
        order.clear()
        access.throwSecurityOnDisable = true
        var selfDisabled = 0

        assertTrue(subject.fullStop(serviceEnabled = true) { selfDisabled++; access.enabled = false })
        assertEquals(1, selfDisabled)
        assertFalse(access.enabled)
        assertNull(engine.state.error)
    }

    @Test fun fullStopReportsErrorWhenAccessibilityCannotBeDisabled() {
        access.accepts = false

        assertFalse(subject.fullStop(serviceEnabled = true))
        assertFalse(engine.state.managerEnabled)
        assertEquals(1, color.releases)
        assertEquals(SnoozeCoordinator.DISABLE_ACCESSIBILITY_ERROR, engine.state.error)
        assertEquals(ManagerStatus.DISABLED, phases.last())
    }

    @Test fun fullStopKeepsColorRestoreErrorWhileStillDisablingAccessibility() {
        color.cleanupWorks = false

        assertTrue(subject.fullStop())
        assertFalse(access.enabled)
        assertFalse(engine.state.managerEnabled)
        assertTrue(engine.state.ownsColorCorrection)
        assertTrue(engine.state.error!!.contains("restore", ignoreCase = true))
    }

}
