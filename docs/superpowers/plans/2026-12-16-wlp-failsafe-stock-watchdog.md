# WLP fail-safe stock watchdog Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When the WAN gate closes or the tunnel is dead, Orchestrator tears down VPN and share immediately so stock LTE/SoftAP stay alive, then retries with backoff.

**Architecture:** Pure `WanGateWatchdog` decides teardown vs tick and backoff delays. `OrchestratorService` calls it each loop iteration and on WAN callback wake. No new service; reuse `DefaultNetworkMonitor.onWanChanged` to cancel the loop delay.

**Tech Stack:** Kotlin, Android `OrchestratorService`, coroutines, JUnit4 unit tests, Gradle `:app:testDebugUnitTest` with `JAVA_HOME` = OpenJDK 17.

## Global Constraints

- Do not write `wifi_on`, SoftAP, airplane, captive, CarPlay.
- Do not set `always_on_vpn_*`.
- Do not add tun health-ping or split-routing.
- SoftAP without cellular/ethernet: `mayStartVpn` false → teardown if engines up.
- Share clear already exists in `DirectVpnService.stopEngine` / `TetherVpnShare`; watchdog must still call `shutdownEngines()`.
- Spec: `docs/superpowers/specs/2026-12-16-wlp-failsafe-stock-watchdog-design.md`.

## File map

| File | Role |
|---|---|
| `android-wlp/app/src/main/java/wlp/car/orch/WanGateWatchdog.kt` | Pure policy: teardown?, allowTick?, nextBackoffMs |
| `android-wlp/app/src/test/java/wlp/car/orch/WanGateWatchdogTest.kt` | Unit tests for policy |
| `android-wlp/app/src/main/java/wlp/car/orch/OrchestratorService.kt` | Wire policy + WAN wake Channel |
| `android-wlp/app/src/main/java/wlp/car/orch/RuntimeActivity.kt` | Label stay «ждёт WAN» (already); optional detail string only if needed |
| `android-wlp/app/src/test/java/wlp/car/orch/RuntimeLabelsTest.kt` | Only if label copy changes |

---

### Task 1: WanGateWatchdog policy (TDD)

**Files:**
- Create: `android-wlp/app/src/main/java/wlp/car/orch/WanGateWatchdog.kt`
- Test: `android-wlp/app/src/test/java/wlp/car/orch/WanGateWatchdogTest.kt`

**Interfaces:**
- Consumes: nothing from other new tasks
- Produces:
  - `enum class WanGateAction { TeardownAndWait, WaitOnly, Tick }`
  - `class WanGateWatchdog` with:
    - `fun decide(mayStartVpn: Boolean, enginesUp: Boolean): WanGateAction`
    - `fun nextBackoffMs(): Long` — after TeardownAndWait / WaitOnly while gate closed; sequence 5_000, 10_000, 20_000, then 60_000 capped
    - `fun onGateOpen()` — reset backoff to start
    - `fun onSuccessfulTunnel()` — reset backoff (same as onGateOpen)

- [x] **Step 1: Write the failing test**

```kotlin
package wlp.car.orch

import org.junit.Assert.assertEquals
import org.junit.Test

class WanGateWatchdogTest {
    @Test
    fun closedGateWithEnginesUp_teardown() {
        val w = WanGateWatchdog()
        assertEquals(
            WanGateAction.TeardownAndWait,
            w.decide(mayStartVpn = false, enginesUp = true),
        )
    }

    @Test
    fun closedGateEnginesDown_waitOnly() {
        val w = WanGateWatchdog()
        assertEquals(
            WanGateAction.WaitOnly,
            w.decide(mayStartVpn = false, enginesUp = false),
        )
    }

    @Test
    fun openGate_tick() {
        val w = WanGateWatchdog()
        assertEquals(
            WanGateAction.Tick,
            w.decide(mayStartVpn = true, enginesUp = false),
        )
    }

    @Test
    fun backoffStepsThenCap() {
        val w = WanGateWatchdog()
        assertEquals(5_000L, w.nextBackoffMs())
        assertEquals(10_000L, w.nextBackoffMs())
        assertEquals(20_000L, w.nextBackoffMs())
        assertEquals(60_000L, w.nextBackoffMs())
        assertEquals(60_000L, w.nextBackoffMs())
    }

    @Test
    fun gateOpenResetsBackoff() {
        val w = WanGateWatchdog()
        w.nextBackoffMs()
        w.nextBackoffMs()
        w.onGateOpen()
        assertEquals(5_000L, w.nextBackoffMs())
    }

    @Test
    fun successfulTunnelResetsBackoff() {
        val w = WanGateWatchdog()
        w.nextBackoffMs()
        w.onSuccessfulTunnel()
        assertEquals(5_000L, w.nextBackoffMs())
    }
}
```

- [x] **Step 2: Run test to verify it fails**

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
cd android-wlp && ./gradlew :app:testDebugUnitTest --tests 'wlp.car.orch.WanGateWatchdogTest'
```

Expected: FAIL (class missing / unresolved reference).

- [x] **Step 3: Write minimal implementation**

```kotlin
package wlp.car.orch

enum class WanGateAction {
    TeardownAndWait,
    WaitOnly,
    Tick,
}

class WanGateWatchdog {
    private var backoffIndex = 0
    private val steps = longArrayOf(5_000L, 10_000L, 20_000L, 60_000L)

    fun decide(mayStartVpn: Boolean, enginesUp: Boolean): WanGateAction =
        when {
            mayStartVpn -> WanGateAction.Tick
            enginesUp -> WanGateAction.TeardownAndWait
            else -> WanGateAction.WaitOnly
        }

    fun nextBackoffMs(): Long {
        val ms = steps[backoffIndex.coerceAtMost(steps.lastIndex)]
        if (backoffIndex < steps.lastIndex) backoffIndex++
        return ms
    }

    fun onGateOpen() {
        backoffIndex = 0
    }

    fun onSuccessfulTunnel() {
        backoffIndex = 0
    }
}
```

- [x] **Step 4: Run test to verify it passes**

Same gradle command as Step 2. Expected: BUILD SUCCESSFUL, all tests PASS.

- [ ] **Step 5: Commit** (only if user asked to commit)

```bash
git add android-wlp/app/src/main/java/wlp/car/orch/WanGateWatchdog.kt \
  android-wlp/app/src/test/java/wlp/car/orch/WanGateWatchdogTest.kt
git commit -m "feat(wlp): WanGateWatchdog teardown and backoff policy"
```

---

### Task 2: Wire teardown into OrchestratorService loop

**Files:**
- Modify: `android-wlp/app/src/main/java/wlp/car/orch/OrchestratorService.kt`
- Test: reuse `WanGateWatchdogTest` (policy covered); manual checklist below

**Interfaces:**
- Consumes: `WanGateWatchdog.decide`, `nextBackoffMs`, `onGateOpen`, `onSuccessfulTunnel`
- Produces: loop that on `TeardownAndWait` calls existing `shutdownEngines()` then waits backoff; on `WaitOnly` waits backoff without tick; on `Tick` runs ModeMachine as today and on stable tunnel calls `onSuccessfulTunnel()`

- [x] **Step 1: Add watchdog field on the service**

```kotlin
private val wanGate = WanGateWatchdog()
```

- [x] **Step 2: Replace the closed-gate branch**

Current code waits 5s and only `TetherVpnShare.apply(..., false)`. Replace with:

```kotlin
val enginesUp =
    runCatching { directPort.isUp() }.getOrDefault(false) ||
        DirectVpnService.isRunning()
val action = wanGate.decide(mayStartVpn = false, enginesUp = enginesUp)
when (action) {
    WanGateAction.TeardownAndWait -> {
        appendLog("wan gate: teardown softap=$softAp wan=${wanPair?.second?.name ?: "none"}")
        runCatching { shutdownEngines() }
        runCatching { TetherVpnShare.clear() }
    }
    WanGateAction.WaitOnly -> {
        appendLog("wan gate: wait softap=$softAp wan=${wanPair?.second?.name ?: "none"}")
        runCatching { TetherVpnShare.apply(this, tunnelStable = false) }
    }
    WanGateAction.Tick -> { /* unreachable here */ }
}
// keep publishFacts waitingWan=true, Mode.OFFLINE, notification as today
delay(wanGate.nextBackoffMs())
continue
```

Call this branch when `!WanNetworks.mayStartVpn(...)`. Do not call `machine.tick` while gate closed.

- [x] **Step 3: On open gate path**

Before `machine.tick`, if previous iteration was waiting:

```kotlin
wanGate.onGateOpen()
```

After computing `tunnelStable == true`:

```kotlin
wanGate.onSuccessfulTunnel()
```

Keep existing share apply and publishFacts.

- [x] **Step 4: Compile + unit tests**

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
cd android-wlp && ./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --tests 'wlp.car.orch.*' --tests 'wlp.car.net.WanMayStartVpnTest' --tests 'wlp.car.net.TetherVpnShareTest'
```

Expected: SUCCESS.

- [ ] **Step 5: Commit** (only if user asked)

```bash
git commit -m "fix(wlp): tear down VPN when WAN gate closes"
```

---

### Task 3: WAN callback wakes the loop early

**Files:**
- Modify: `android-wlp/app/src/main/java/wlp/car/orch/OrchestratorService.kt`
- Uses existing: `DefaultNetworkMonitor.onWanChanged`

**Interfaces:**
- Consumes: `DefaultNetworkMonitor.onWanChanged`
- Produces: `CompletableDeferred` / `Channel<Unit>` that `delay` races against so SoftAP/WAN flips do not wait full backoff

- [x] **Step 1: Add wake channel**

```kotlin
private val wanWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
```

- [x] **Step 2: Register / clear callback around loop**

In `onCreate` or start of `runLoop`:

```kotlin
DefaultNetworkMonitor.onWanChanged = {
    wanWake.trySend(Unit)
}
```

In `onDestroy` / ACTION_STOP after cancel:

```kotlin
if (DefaultNetworkMonitor.onWanChanged != null) {
    // only clear if we own it — set to null when stopping orchestrator
    DefaultNetworkMonitor.onWanChanged = null
}
```

If VPN monitor also sets `onWanChanged`, chain: save previous, call previous then wake, restore on stop. Prefer:

```kotlin
val previous = DefaultNetworkMonitor.onWanChanged
DefaultNetworkMonitor.onWanChanged = { net ->
    previous?.invoke(net)
    wanWake.trySend(Unit)
}
// on stop: DefaultNetworkMonitor.onWanChanged = previous
```

- [x] **Step 3: Race delay with wake**

```kotlin
private suspend fun waitGate(ms: Long) {
    val wake = scope.async { wanWake.receive() }
    try {
        kotlinx.coroutines.withTimeoutOrNull(ms) { wake.await() }
    } finally {
        wake.cancel()
    }
}
```

Use `waitGate(wanGate.nextBackoffMs())` instead of `delay(...)` in the closed-gate branch. Keep normal mode delays as today (optional: also wake on open so SoftAP drop resumes faster — do wake for both closed-gate wait and post-tick wait).

- [x] **Step 4: Build APK**

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
cd android-wlp && ./gradlew :app:assembleDebug
# optional: from Zelensky/CC3Tool
make vendor-wlp && make app
```

Expected: SUCCESS; `wlp-car.apk` refreshed.

- [ ] **Step 5: Commit** (only if user asked)

```bash
git commit -m "fix(wlp): wake orchestrator on WAN change during gate wait"
```

---

### Task 4: Spec status + manual checklist

**Files:**
- Modify: `docs/superpowers/specs/2026-12-16-wlp-failsafe-stock-watchdog-design.md` status → `implemented` when code lands

- [x] **Step 1: Mark spec implemented** after Tasks 1–3 green

- [ ] **Step 2: Manual checklist (when ADB to HU is up)**

1. Install via CC3Tool (purge + install).  
2. `wlp_enabled=false` → no tun0, LTE OK.  
3. Enable bypass with LTE → Direct/WLP up.  
4. SoftAP without LTE (or kill cell) → within ~2–5 s tun0 down, SoftAP/ADB alive.  
5. Restore LTE → after backoff tunnel returns.  
6. Share off throughout unless testing share clear.

---

## Spec coverage self-check

| Spec item | Task |
|---|---|
| Teardown on `!mayStartVpn` | Task 2 |
| Clear share with teardown | Task 2 |
| Backoff 5→10→20→60 | Task 1 |
| NetworkCallback wake | Task 3 |
| UI waiting WAN | already RuntimeActivity; Task 2 keeps publishFacts |
| No wifi/SoftAP/airplane writes | Global Constraints |
| Unit tests | Task 1 |
| Manual SoftAP/ADB | Task 4 |

## Placeholder scan

None intentional. Commits gated on user ask (workspace rule).
