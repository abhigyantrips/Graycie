# Local state and lifecycle

## Persisted configuration

Graycie stores configuration locally in the `grayscale_manager` preferences file. The durable user intent consists of:

- whether grayscale management is enabled;
- the active grayscale policy;
- selected grayscale packages;
- selected Auto-snooze packages; and
- the package for a pending stable snooze.

The controller also records limited operational state, such as the last recognized package, last applied grayscale value, and a recoverable error. These values help avoid redundant writes and surface failures, but are reset when a service reconnection makes them unreliable.

A separate persisted flag records whether Graycie took control of Color correction. It is saved before attempting a managed setting change and cleared only after successful cleanup. It survives service reconnections and failed cleanup, so Graycie can clean up its own changes without disabling an unrelated correction while management is off.

There is no database, account, cloud sync, analytics, or network storage.

## State ownership

`ManagerController` is the single state owner. It serializes mutations on Android's main thread and publishes immutable `ManagerSnapshot` values through a read-only `StateFlow`. `ManagerViewModel` combines those snapshots with transient interface state such as search, loading, and mutation feedback.

Policy evaluation and secure-setting access are kept behind small, tested boundaries. This allows policy decisions, foreground classification, safe setting edits, and snooze transitions to be tested without depending on the full Android UI.

## Lifecycle behavior

On activity resume, Graycie marks its own screen as the current color destination, refreshes permissions and Accessibility status, and reloads the installed-app catalog.

An unexpected Accessibility service removal disables active management and attempts to restore the previous Color correction only if Graycie took control of Color correction. A disconnect caused by an intentional snooze preserves the user's enabled preference and pending recovery instead, including when that preference was already off. A **Full Stop** from Setup cancels any pending snooze, disables management, restores previous Color correction when owned, and disables Graycie's Accessibility service without posting recovery; re-enabling Accessibility later does not automatically re-enable management. When the service reconnects, Graycie clears stale foreground/applied-state assumptions and completes any pending recovery without changing the user's master-switch preference. Off-state service connections, disconnections, and snooze leave existing Color correction alone unless cleanup from earlier management remains pending.

A separate recovery preference file stores the original correction, the last values written, and any pending write, including whether either setting was originally absent. Each entry is saved synchronously before changing secure settings. Restoration disables correction before switching modes, then restores the saved on/off state. A newer manual correction is left alone. Completed recovery is recorded so repeated cleanup cannot undo a restored grayscale preference.

Provider failures are fail-safe: normal management is stopped, previous Color correction is restored when permission remains available, and the error is exposed to the interface. Unchanged secure-setting values are not rewritten.
