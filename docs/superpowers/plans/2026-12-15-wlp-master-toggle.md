# WLP master toggle Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Pref `wlp_enabled` default false gates boot and VPN so stock networking stays until the user opts in.

**Architecture:** Mirror `share_vpn_hotspot` in `Prefs`. Gate `BootReceiver` and `OrchestratorService.start`. MainActivity master switch starts/stops orchestrator and disables child controls when off.

**Tech Stack:** Kotlin, SharedPreferences, MaterialSwitch, JUnit4

## Global Constraints

- Default `wlp_enabled` is `false`.
- Russian UI copy from the design doc only.
- Do not `pm disable` the package from app code.
- SoftAP share behavior unchanged.

---

### Task 1: Pref default false + unit test

**Files:**
- Modify: `android-wlp/app/src/main/java/wlp/car/prefs/Prefs.kt`
- Create: `android-wlp/app/src/test/java/wlp/car/prefs/PrefsWlpEnabledDefaultTest.kt`

- [x] **Step 1: Write failing test** asserting `Prefs.wlpEnabledDefault() == false`
- [x] **Step 2: Run test, confirm fail**
- [x] **Step 3: Add `KEY_WLP_ENABLED`, `wlpEnabledDefault()`, `wlpEnabled()`, `setWlpEnabled()`**
- [x] **Step 4: Run test, confirm pass**
- [x] **Step 5: Commit** `feat: wlp_enabled pref defaults off`

### Task 2: Gate boot and OrchestratorService.start

**Files:**
- Modify: `android-wlp/app/src/main/java/wlp/car/orch/BootReceiver.kt`
- Modify: `android-wlp/app/src/main/java/wlp/car/orch/OrchestratorService.kt`

- [x] **Step 1: BootReceiver returns early if `!Prefs.wlpEnabled(context)`**
- [x] **Step 2: `OrchestratorService.start` no-ops when disabled; log once**
- [x] **Step 3: `shutdownEngines` also calls `TetherVpnShare.clear()`**
- [x] **Step 4: Commit** `fix: skip WLP boot and start when master off`

### Task 3: UI master switch

**Files:**
- Modify: `android-wlp/app/src/main/res/layout/activity_main.xml`
- Modify: `android-wlp/app/src/main/java/wlp/car/MainActivity.kt`

- [x] **Step 1: Add master switch row at top of left column**
- [x] **Step 2: Wire checked → set pref; on → start orch; off → ACTION_STOP + clear share**
- [x] **Step 3: Do not auto-start orch in onCreate when pref false**
- [x] **Step 4: Disable mode group, reconnect, share switch while master off**
- [x] **Step 5: Commit** `feat: WLP master switch on main screen`

### Task 4: Build and device check

- [x] **Step 1: `./gradlew :app:assembleDebug` with JDK 17**
- [ ] **Step 2: `pm enable wlp.car`, install APK, confirm pref default false, no tun0 after reboot path** (ADB down 2026-12-15 16:50)
- [ ] **Step 3: Toggle on → orch starts; toggle off → tun0 gone**
