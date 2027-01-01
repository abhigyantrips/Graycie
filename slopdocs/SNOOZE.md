# Auto-snooze compatibility

## What the feature does

Some banking and security-sensitive apps refuse to run while any Accessibility service is enabled. Auto-snooze gives users a separate, opt-in compatibility list. Opening a configured app can restore the previous Color correction and disable Graycie's service without turning off the user's grayscale configuration.

The grayscale and Auto-snooze selections are independent. Graycie and the active Home app cannot be selected for snoozing and cannot trigger it.

## Automatic snooze and Open safely

Automatic detection checks window-state events before normal foreground debouncing. If Graycie's Accessibility service is enabled, the package is selected, and recovery notifications are available, Graycie posts recovery, restores the previous Color correction, and calls Android's `disableSelf()` API. Auto-snooze remains active when grayscale management is switched off. Detection is best-effort because the target app may check Accessibility before Graycie receives its event.

**Open safely** is the deterministic entry path. Graycie prepares recovery, restores the previous Color correction, removes only its own component from the current enabled-services setting, confirms that it is gone, and only then launches the selected app. If removal cannot be confirmed, the launch is aborted.

Once snoozing begins, duplicate events and service disconnect callbacks keep the same recovery state and do not repeat cleanup.

## Notification permission and recovery

Recovery must be available before Graycie disables Accessibility. On Android 13 and newer, selecting the first Auto-snooze app requests notification permission; if permission is denied, that selection is not saved. Disabled app notifications or a disabled recovery channel prevent a new snooze and produce a warning.

While snoozed, an active, ongoing notification identifies the triggering app. It alerts when snooze begins, then remains available without repeatedly alerting. If grayscale management was on, its action is **Grant & Re-enable**; otherwise it is **Grant Permission**. Both actions restore Graycie's Accessibility service directly through the secure-settings grant, while only the former resumes grayscale management. The action targets a private broadcast receiver and works without opening the activity. Tapping the notification body only opens Graycie. The Home screen provides the same contextual recovery action in a callout below the master switch.

Boot and package-replacement broadcasts restore the notification for a pending snooze.

## Explicit resume

Resume is always user initiated; a timer or foreground-app change never starts it. Graycie reads the live enabled-services value and appends its component only if absent, preserving the order and spelling of every unrelated service. It then enables the global Accessibility switch and waits for `onServiceConnected` to confirm recovery.

Snooze state and the notification clear only after that connection. A refused write, missing grant, malformed enabled-services value, or eight-second bind timeout leaves recovery available and directs the user toward Accessibility settings. A manual re-enable in Android settings is also accepted when the service reconnects.

The master control reflects the pre-snooze grayscale state and is locked until the user resolves the permission callout.

## Full stop

Because turning the Home master switch OFF leaves the Accessibility service running for Auto-snooze, **Setup** provides a **Full Stop** action whenever the service, management, or a snooze recovery is active. Full Stop cancels any pending snooze notification, turns management off, restores saved Color correction if Graycie owns it, and disables only Graycie's Accessibility service (falling back to `disableSelf()` if secure settings cannot edit the list while connected). Graycie stays completely stopped with no recovery notification until the user explicitly re-enables Accessibility.

## Runtime states

```text
DISABLED -> ACTIVE -> SNOOZING -> SNOOZED -> RESUMING -> ACTIVE
```

`SNOOZING` and `RESUMING` are transient progress states. The stable snoozed package is persisted so recovery survives activity and process restarts.

## Privacy and platform limits

Detection compares only the event's package name with the local Auto-snooze set. Graycie never reads the target app's screen content. OEM timing can delay events, setting propagation, service binding, notifications, or app launch; users can fall back to Open safely or manual Accessibility settings when necessary.
