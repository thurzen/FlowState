# FlowState

A phone that looks after itself. The main screen is a short list of switches in plain language: flip one, answer a short question or two, done. No Shizuku, no root, no rules to write.

| Switch | What it does |
|---|---|
| Bunyikan HP kalau lama tidak dipegang | Silent while in use, loud after 30 seconds, 1 or 3 minutes locked, so a misplaced phone can be called |
| Senyap saat tidur | Silent during sleep hours, alarms still ring, calls from starred contacts can still ring through |
| Internet siap di rumah dan di luar | Within a radius of home: reminds you to turn Wi-Fi on. Outside it: mobile data. One tap each, automatic with Shizuku |
| Beri tahu kalau sinyal hilang | Notification and vibration when mobile service is gone |
| Redupkan layar saat baterai hampir habis | Dims the screen below 15, 20 or 30%, undone when charging |
| Ingatkan cabut charger | Vibration or a 30-second alarm at 80, 90 or 100%. Only vibrates during sleep hours |
| Volume aman saat pakai earphone | Sets a safe media volume when earphones connect |

Each switch asks for its permissions only when it is turned on. Turning it off gives back the settings you had before. The home position stays on the phone and is read from Wi-Fi and cell towers, with GPS only as a fallback.

**Untuk ahli** (bottom of the main screen) holds the full engine: Basic Mode (one trigger, then a list of actions, with Auto-Revert), Advanced Mode (AND/OR/NOT contexts, IF/ELSE IF/ELSE, FOR/WHILE, variables, HTTP, intents, shell), 15 templates, system control through Shizuku, JSON backup/restore, and Glance home-screen widgets. Built with Kotlin and Jetpack Compose.

## Build

- Android Studio Ladybug or newer, JDK 17
- Gradle 8.10.2 via the included wrapper: `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`)
- compileSdk / targetSdk 35, minSdk 29

## Expert area

Open **Untuk ahli**, then the **Izin** tab, and grant only what your own rules use. Each card says what it unlocks.

### Shizuku (no root)

Mobile data, airplane mode, GPS, Private DNS, Wi-Fi/Bluetooth on Android 13+, and force-stop are blocked for normal apps. FlowState runs them through Shizuku:

1. Install Shizuku from the Play Store.
2. Start it with Wireless debugging (Android 11+) as the Shizuku app explains. Repeat after every reboot, unless the device is rooted.
3. In FlowState, tap **Beri izin Shizuku** on the banner under **Untuk ahli**.

Without Shizuku or root, those actions post a notification that opens the right settings panel in one tap.

### ADB alternative for Private DNS and location

```
adb shell pm grant com.flowstate.app android.permission.WRITE_SECURE_SETTINGS
```

## Backup and restore

**Untuk ahli**, menu (three dots): **Ekspor aturan ke JSON** / **Impor aturan dari JSON**. Files go through the system file picker, so Google Drive and other document providers work without storage permission. Import validates the file first, then offers **Gabungkan** (skip exact duplicates) or **Timpa semua** (current rules are reverted and deleted).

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
| `simple` | The main-screen switches and the engine rules behind them |
| `widget` | Glance widget, receivers, `ExecuteRoutineActionCallback`, `WidgetConfigActivity` |
| `ui` | Main screen (`simple`), expert Home, Templates, Rule Builder, Setup |
