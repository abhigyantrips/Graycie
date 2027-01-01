package now.abhi.graycie

enum class ManagerStatus { DISABLED, ACTIVE, SNOOZING, SNOOZED, RESUMING }

interface SnoozeNotifications {
    fun isReady(): Boolean
    fun post(packageName: String, reenableManager: Boolean): Boolean
    fun cancel()
}

interface SnoozeAppLauncher {
    fun launch(packageName: String): Boolean
}

/** Coordinates ordering while keeping Android/provider edges injectable for tests. */
class SnoozeCoordinator(
    private val engine: PolicyEngine,
    private val notifications: SnoozeNotifications,
    private val accessibility: AccessibilityComponentControl,
    private val launcher: SnoozeAppLauncher,
    private val phaseChanged: (ManagerStatus) -> Unit,
) {
    fun automatic(packageName: String, disableSelf: () -> Unit): Boolean {
        if (!engine.state.isAutoSnoozeCandidate(packageName)) return false
        if (!notifications.isReady()) {
            engine.reportError(NOTIFICATION_ERROR)
            return false
        }
        phaseChanged(ManagerStatus.SNOOZING)
        if (!engine.prepareSnooze(packageName)) return finishSnoozed(false)
        // Recovery must exist before the service removes its own access.
        if (!postRecovery(packageName)) {
            engine.abortSnooze(NOTIFICATION_ERROR)
            phaseChanged(ManagerStatus.ACTIVE)
            return false
        }
        engine.restoreColorForSnooze()
        disableSelf()
        return finishSnoozed(true)
    }

    fun openSafely(packageName: String): Boolean {
        if (packageName !in engine.state.snoozePackages ||
            engine.state.snoozedForPackage != null) return false
        if (!notifications.isReady()) {
            engine.reportError(NOTIFICATION_ERROR)
            return false
        }
        phaseChanged(ManagerStatus.SNOOZING)
        if (!engine.prepareSnooze(packageName)) return finishSnoozed(false)
        if (!postRecovery(packageName)) {
            engine.abortSnooze(NOTIFICATION_ERROR)
            phaseChanged(ManagerStatus.ACTIVE)
            return false
        }
        engine.restoreColorForSnooze()
        return try {
            val accepted = accessibility.disableOwnService()
            val stillEnabled = accessibility.isOwnServiceEnabled()
            if (!accepted || stillEnabled) {
                val message = "Accessibility could not be disabled, so the app was not opened."
                if (stillEnabled) {
                    engine.abortSnooze(message)
                    notifications.cancel()
                    phaseChanged(ManagerStatus.ACTIVE)
                    false
                } else {
                    engine.reportError(message)
                    finishSnoozed(false)
                }
            } else if (!launcher.launch(packageName)) {
                engine.reportError("The app has no launcher activity and could not be opened.")
                finishSnoozed(false)
            } else finishSnoozed(true)
        } catch (_: SecurityException) {
            failSafeLaunch("Secure settings permission is missing. The app was not opened.")
        } catch (_: RuntimeException) {
            failSafeLaunch("Accessibility could not be disabled, so the app was not opened.")
        }
    }

    /** Starts re-enable; snooze is cleared only by [onServiceConnected]. */
    fun resume(): Boolean {
        if (engine.state.snoozedForPackage == null) return false
        phaseChanged(ManagerStatus.RESUMING)
        return try {
            if (!accessibility.enableOwnService()) {
                resumeFailed("Android refused to re-enable accessibility.")
            } else true
        } catch (_: SecurityException) {
            resumeFailed("Secure settings permission is missing. Re-enable the service in Accessibility settings.")
        } catch (_: RuntimeException) {
            resumeFailed("Accessibility could not be re-enabled. Try Accessibility settings.")
        }
    }

    fun resumeTimedOut() {
        if (engine.state.snoozedForPackage != null) {
            engine.reportError("Accessibility did not reconnect. Try Accessibility settings.")
            phaseChanged(ManagerStatus.SNOOZED)
        }
    }

    fun onServiceConnected(): Boolean {
        if (engine.state.snoozedForPackage == null) return false
        engine.completeResume()
        notifications.cancel()
        phaseChanged(ManagerStatus.ACTIVE)
        return true
    }

    /** Defensive path for non-UI callers; the Home switch is locked during recovery. */
    fun cancelByTurningOff() {
        engine.setEnabled(false)
        notifications.cancel()
        phaseChanged(ManagerStatus.DISABLED)
    }

    /**
     * Stops management, cancels any pending snooze recovery, restores saved Color correction,
     * and disables Graycie's Accessibility service. Reactivation requires explicit user action.
     */
    fun fullStop(
        serviceEnabled: Boolean = true,
        disableSelf: (() -> Unit)? = null,
    ): Boolean {
        notifications.cancel()
        engine.setEnabled(false)
        val restoreError = if (engine.state.ownsColorCorrection) engine.state.error else null
        if (restoreError == null && engine.state.error != null) engine.clearError()

        var disabled = false
        var disableError: String? = null
        try {
            val accepted = accessibility.disableOwnService()
            val stillEnabled = accessibility.isOwnServiceEnabled()
            disabled = accepted && !stillEnabled
            if (!disabled) {
                disableError = DISABLE_ACCESSIBILITY_ERROR
            }
        } catch (_: SecurityException) {
            if (!serviceEnabled) {
                disabled = true
            } else {
                disableError = MISSING_PERMISSION_DISABLE_ERROR
            }
        } catch (_: RuntimeException) {
            if (!serviceEnabled) {
                disabled = true
            } else {
                disableError = DISABLE_ACCESSIBILITY_ERROR
            }
        }

        if (!disabled && disableSelf != null) {
            runCatching { disableSelf() }.onSuccess {
                disabled = true
                disableError = null
            }
        }

        if (disableError != null) {
            val combined = if (restoreError != null && restoreError != disableError) {
                "$restoreError $disableError"
            } else {
                disableError
            }
            engine.reportError(combined)
        }
        phaseChanged(ManagerStatus.DISABLED)
        return disabled
    }

    fun repostRecovery(): Boolean = engine.state.snoozedForPackage?.let(::postRecovery) ?: false

    private fun postRecovery(packageName: String): Boolean = runCatching {
        notifications.post(packageName, reenableManager = engine.state.managerEnabled)
    }.getOrDefault(false)

    private fun resumeFailed(message: String): Boolean {
        engine.reportError(message)
        phaseChanged(ManagerStatus.SNOOZED)
        return false
    }

    private fun failSafeLaunch(message: String): Boolean {
        val stillEnabled = runCatching { accessibility.isOwnServiceEnabled() }.getOrDefault(true)
        if (stillEnabled) {
            engine.abortSnooze(message)
            notifications.cancel()
            phaseChanged(ManagerStatus.ACTIVE)
            return false
        }
        engine.reportError(message)
        return finishSnoozed(false)
    }

    private fun finishSnoozed(result: Boolean): Boolean {
        phaseChanged(ManagerStatus.SNOOZED)
        return result
    }

    companion object {
        const val NOTIFICATION_ERROR =
            "Recovery notifications are unavailable. Enable notifications before using Auto-snooze."
        const val DISABLE_ACCESSIBILITY_ERROR =
            "Accessibility could not be disabled. Disable Graycie in Accessibility settings."
        const val MISSING_PERMISSION_DISABLE_ERROR =
            "Secure settings permission is missing. Disable Graycie in Accessibility settings."
    }
}
