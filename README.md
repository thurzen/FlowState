# FlowState

Android automation in Kotlin + Jetpack Compose. Basic Mode (one trigger, then a list of actions, with Auto-Revert) and Advanced Mode (AND/OR/NOT contexts, IF/ELSE IF/ELSE, FOR/WHILE, variables, HTTP, intents, shell), a one-tap template checklist, rootless system control through Shizuku, JSON backup/restore, and Glance home-screen widgets that run routines without opening the app.

## Build

- Android Studio Ladybug or newer, JDK 17
- Gradle 8.10.2 via the included wrapper: `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`)
- compileSdk / targetSdk 35, minSdk 29

## First run

1. Open FlowState. The engine (foreground service) starts on its own.
2. **Setup** tab: grant Notifications, "Ignore battery optimization" and "Exact alarms" first. They keep the engine alive in Doze.
3. Grant the rest only for the features you use. Each card says what it unlocks.

### Shizuku (recommended, no root)

Mobile data, airplane mode, GPS, Private DNS, Wi-Fi/Bluetooth on Android 13+, and force-stop are blocked for normal apps. FlowState runs them through Shizuku:

1. Install Shizuku from the Play Store.
2. Start it with Wireless debugging (Android 11+) as the Shizuku app explains. Repeat after every reboot, unless the device is rooted.
3. In FlowState, tap **Beri izin Shizuku** on the home banner.

Without Shizuku or root, those actions post a notification that opens the right settings panel in one tap.

### ADB alternative for Private DNS and location

```
adb shell pm grant com.flowstate.app android.permission.WRITE_SECURE_SETTINGS
```

## Backup and restore

Home screen, menu (three dots): **Ekspor aturan ke JSON** / **Impor aturan dari JSON**. Files go through the system file picker, so Google Drive and other document providers work without storage permission. Import validates the file first, then offers **Gabungkan** (skip exact duplicates) or **Timpa semua** (current rules are reverted and deleted).

## Layout

| Path | Contents |
|---|---|
| `domain/model` | Serializable triggers, condition tree, actions, script blocks |
| `data/db`, `data/repo` | Room entities and DAOs, repositories, settings DataStore |
| `data/backup` | `BackupRestoreManager`, versioned JSON schema |
| `engine` | `RuleEngine`, `ConditionEvaluator`, `ScriptInterpreter`, `VariableStore`, `AutoRevertManager` |
| `service` | `RuleEngineService`, `ActionExecutor`, accessibility, notification listener, call screening, receivers |
| `system` | `ShizukuManager` + `ShellUserService` (AIDL) |
| `templates` | `SmartTemplatesRepository`, 15 templates |
| `widget` | Glance widget, receivers, `ExecuteRoutineActionCallback`, `WidgetConfigActivity` |
| `ui` | Home, Templates, Rule Builder, Setup |
