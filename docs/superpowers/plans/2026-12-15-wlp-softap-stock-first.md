# WLP SoftAP stock-first Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** SoftAP guests get carrier internet by default; optional VPN share fails open when `tun0` dies; WLP still boots Direct/WLP for the HU with hub rules.

**Architecture:** Keep `DirectVpnService` + `TetherVpnShare` iptables for guests. Change share pref default to false. Gate share rules on `share && tun0`. Clear rules on VPN stop within the stop path. Gate orchestrator VPN start on `WanNetworks.pick`. Do not touch RIL.

**Tech Stack:** Kotlin, Android VpnService, JUnit4, Magisk `su` for share iptables, existing `WanNetwork` / `WanNetworks`.

**Spec:** [docs/superpowers/specs/2026-12-15-wlp-softap-stock-first-design.md](../specs/2026-12-15-wlp-softap-stock-first-design.md)

**Worktree:** `/Users/admin/Projects/Zelensky/call-proxy-ios/.worktrees/android-wlp-car` on `feat/android-wlp-car`.

## Global Constraints

- Package id stays `wlp.car`.
- SoftAP on this Unisoc HU is often `wlan0` with SoftAP host addresses (`192.168.43.1` / `192.168.42.1`); use existing `WanNetwork.isSoftApAddress` / `isTetherIface`.
- `share_vpn_hotspot` default is **false**.
- Share iptables only when pref true **and** `tun0` is up; otherwise clear `WLP_SHARE` / `WLP_SHARE_NAT`.
- Clear share rules within 2s of tun/VPN stop (call `TetherVpnShare.clear()` from stop path; no separate deadline thread required if clear is synchronous in `stopEngine`).
- Do not `addDisallowedApplication(wlp.car)`.
- Do not rewrite RIL / APN / `cc3_tether_heal` in this plan except documenting coexistence: heal must leave `WLP_*` alone when share is on; when share is off `WLP_*` stay empty.
- Unit tests: `cd android-wlp && ./gradlew test --tests <class>`.
- Device checks need ADB to the HU; skip if no device, note in commit message.

## File map

| File | Role |
|---|---|
| `android-wlp/app/src/main/java/wlp/car/prefs/Prefs.kt` | Share pref default false |
| `android-wlp/app/src/main/java/wlp/car/net/TetherVpnShare.kt` | Pure helpers for apply/clear decision + script; su still here |
| `android-wlp/app/src/test/java/wlp/car/net/TetherVpnShareTest.kt` | Unit tests for helpers |
| `android-wlp/app/src/main/java/wlp/car/net/WanReady.kt` (new) or method on `WanNetworks` | `hasUsableWan(cm): Boolean` |
| `android-wlp/app/src/test/java/wlp/car/net/WanReadyTest.kt` | Unit via fake candidates if pure; or test `WanNetwork` gate helper |
| `android-wlp/app/src/main/java/wlp/car/orch/OrchestratorService.kt` | WAN wait before `machine.tick` starts engines |
| `android-wlp/app/src/main/java/wlp/car/direct/DirectVpnService.kt` | Already calls apply/clear; verify clear on all stop paths |
| `android-wlp/app/src/main/java/wlp/car/MainActivity.kt` | Hint copy already matches; ensure default UI unchecked |
| `android-wlp/app/src/main/res/layout/activity_main.xml` | Switch default unchecked if set in XML |

Note: uncommitted WIP may already contain `TetherVpnShare` / share UI. Align that WIP to this plan; do not leave default `true`.

---

### Task 1: Pref default false + unit test

**Files:**
- Modify: `android-wlp/app/src/main/java/wlp/car/prefs/Prefs.kt`
- Create: `android-wlp/app/src/test/java/wlp/car/prefs/PrefsShareDefaultTest.kt`

**Interfaces:**
- Produces: `Prefs.shareVpnToHotspot(context)` returns false when key never written

- [ ] **Step 1: Write failing test**

```kotlin
package wlp.car.prefs

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

// If Robolectric is not a dependency, use a tiny in-memory Context fake:
// SharedPreferences backed by a MutableMap with no KEY_SHARE_VPN_HOTSPOT.

@RunWith(RobolectricTestRunner::class)
class PrefsShareDefaultTest {
    @Test
    fun shareVpnToHotspot_defaultsFalse() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("wlp_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        assertFalse(Prefs.shareVpnToHotspot(ctx))
    }
}
```

If Robolectric is missing from `android-wlp/app/build.gradle.kts`, skip Robolectric and instead extract:

```kotlin
// in Prefs.kt
internal fun shareVpnToHotspotDefault(): Boolean = false

fun shareVpnToHotspot(context: Context): Boolean =
    context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        .getBoolean(KEY_SHARE_VPN_HOTSPOT, shareVpnToHotspotDefault())
```

Test:

```kotlin
@Test
fun defaultConstantIsFalse() {
    assertFalse(Prefs.shareVpnToHotspotDefault())
}
```

Make `shareVpnToHotspotDefault` `internal` and add to `android-wlp/app/build.gradle.kts` if needed:

```kotlin
android {
  // existing
}
```

Use the constant approach if Robolectric is not already on the classpath (check `libs.versions.toml` / `build.gradle.kts` first; prefer constant to avoid new deps).

- [ ] **Step 2: Run test, expect FAIL** if default still `true`

Run: `cd android-wlp && ./gradlew test --tests wlp.car.prefs.PrefsShareDefaultTest`

- [ ] **Step 3: Change default**

In `Prefs.kt` change:

```kotlin
.getBoolean(KEY_SHARE_VPN_HOTSPOT, false)
```

Update KDoc: default false; SoftAP guests get operator internet unless user enables share.

- [ ] **Step 4: Run test, expect PASS**

- [ ] **Step 5: Commit**

```bash
git add android-wlp/app/src/main/java/wlp/car/prefs/Prefs.kt \
  android-wlp/app/src/test/java/wlp/car/prefs/PrefsShareDefaultTest.kt
git commit -m "fix: SoftAP VPN share defaults off"
```

---

### Task 2: TetherVpnShare fail-open helpers + tests

**Files:**
- Modify: `android-wlp/app/src/main/java/wlp/car/net/TetherVpnShare.kt`
- Create: `android-wlp/app/src/test/java/wlp/car/net/TetherVpnShareTest.kt`

**Interfaces:**
- Produces:
  - `TetherVpnShare.Decision` enum or sealed: `Clear`, `Apply`
  - `fun decide(share: Boolean, tunUp: Boolean, apIfaces: List<String>): Decision`
  - `fun buildShareScript(apIfaces: List<String>, wanIfaces: List<String>): String`
- Consumes: existing chain names `WLP_SHARE`, `WLP_SHARE_NAT`

- [ ] **Step 1: Write failing tests**

```kotlin
package wlp.car.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TetherVpnShareTest {
    @Test
    fun decide_clearsWhenShareOff() {
        assertEquals(
            TetherVpnShare.Decision.Clear,
            TetherVpnShare.decide(share = false, tunUp = true, apIfaces = listOf("wlan0")),
        )
    }

    @Test
    fun decide_clearsWhenTunDown() {
        assertEquals(
            TetherVpnShare.Decision.Clear,
            TetherVpnShare.decide(share = true, tunUp = false, apIfaces = listOf("wlan0")),
        )
    }

    @Test
    fun decide_clearsWhenNoAp() {
        assertEquals(
            TetherVpnShare.Decision.Clear,
            TetherVpnShare.decide(share = true, tunUp = true, apIfaces = emptyList()),
        )
    }

    @Test
    fun decide_appliesWhenShareTunAndAp() {
        assertEquals(
            TetherVpnShare.Decision.Apply,
            TetherVpnShare.decide(share = true, tunUp = true, apIfaces = listOf("wlan0")),
        )
    }

    @Test
    fun script_masqueradesTunAndDropsWan() {
        val script = TetherVpnShare.buildShareScript(listOf("wlan0"), listOf("seth_lte8"))
        assertTrue(script.contains("iptables -t nat -A WLP_SHARE_NAT -o tun0 -j MASQUERADE"))
        assertTrue(script.contains("-i wlan0 -o tun0 -j ACCEPT"))
        assertTrue(script.contains("-i wlan0 -o seth_lte8 -j DROP"))
        assertFalse(script.contains("WLP_SHARE_NAT -o seth_lte8"))
    }
}
```

- [ ] **Step 2: Run tests, expect FAIL**

Run: `cd android-wlp && ./gradlew test --tests wlp.car.net.TetherVpnShareTest`

- [ ] **Step 3: Implement helpers and wire `apply`**

In `TetherVpnShare.kt`:

```kotlin
enum class Decision { Clear, Apply }

fun decide(share: Boolean, tunUp: Boolean, apIfaces: List<String>): Decision =
    if (share && tunUp && apIfaces.isNotEmpty()) Decision.Apply else Decision.Clear

fun buildShareScript(apIfaces: List<String>, wanIfaces: List<String>): String = buildString {
    // move existing script body here; FILTER_CHAIN / NAT_CHAIN constants unchanged
}

fun apply(context: Context) {
    val share = Prefs.shareVpnToHotspot(context)
    val ap = findApIfaces()
    val tunUp = ifaceUp("tun0")
    val decision = decide(share, tunUp, ap)
    val key = "$decision|${ap.sorted().joinToString(",")}|tun=$tunUp|share=$share"
    if (key == lastApplied) return
    lastApplied = key
    if (decision == Decision.Clear) {
        clearRules()
        Log.i(TAG, "share=off-or-idle ap=${ap.joinToString(",").ifEmpty { "none" }} tun=$tunUp")
        return
    }
    val res = su(buildShareScript(ap, findWanIfaces()))
    // existing logging; on failure lastApplied = ""
}
```

Ensure `clear()` still resets `lastApplied` and flushes chains (already present). `stopEngine` already calls `clear()`; keep that.

- [ ] **Step 4: Run tests, expect PASS**

- [ ] **Step 5: Commit**

```bash
git add android-wlp/app/src/main/java/wlp/car/net/TetherVpnShare.kt \
  android-wlp/app/src/test/java/wlp/car/net/TetherVpnShareTest.kt
git commit -m "fix: SoftAP VPN share only while tun0 is up"
```

---

### Task 3: WAN gate before orchestrator tick starts tunnels

**Files:**
- Modify: `android-wlp/app/src/main/java/wlp/car/net/WanNetworks.kt` (or new `WanReady.kt`)
- Modify: `android-wlp/app/src/main/java/wlp/car/orch/OrchestratorService.kt`
- Create: `android-wlp/app/src/test/java/wlp/car/net/WanNetworkGateTest.kt` (extend existing `WanNetworkTest` if cleaner)

**Interfaces:**
- Produces: `WanNetworks.hasUsableWan(cm: ConnectivityManager): Boolean` = `pick(cm) != null`
- Spec usable WAN: cellular or validated non-AP Wi-Fi already encoded in `WanNetwork.pick`

- [ ] **Step 1: Add test that pick returns null for SoftAP-only**

Already covered in `WanNetworkTest` (`assertNull` for ap0 / unvalidated wifi). Add:

```kotlin
@Test
fun cellularBeatsWifiForHuUpstream() {
    val wifi = cand("wlan0", WanTransport.WIFI, validated = true)
    val cell = cand("seth_lte8", WanTransport.CELLULAR, validated = false, hasInternet = true)
    assertEquals("seth_lte8", WanNetwork.pick(listOf(wifi, cell))?.name)
}
```

(Confirm current `WanNetwork.pick` already prefers cellular; if test fails, fix pick to match spec: prefer cellular over Wi-Fi for underlying.)

- [ ] **Step 2: Run `WanNetworkTest`, fix pick if needed**

Run: `cd android-wlp && ./gradlew test --tests wlp.car.net.WanNetworkTest`

- [ ] **Step 3: Gate `runLoop`**

In `OrchestratorService.runLoop`, before `machine.tick`:

```kotlin
val cm = getSystemService(ConnectivityManager::class.java)
if (WanNetworks.pick(cm) == null) {
    status = Mode.OFFLINE
    detail = "Нет сети для обхода"
    appendLog("wan gate: wait")
    val nm = getSystemService(NotificationManager::class.java)
    nm.notify(NOTIFICATION_ID, buildNotification(Mode.OFFLINE))
    delay(5_000L)
    continue
}
```

Import `android.net.ConnectivityManager` and `WanNetworks`.

Do not call `directPort.start` / WLP start while gate fails (`ModeMachine.tick` must not run).

- [ ] **Step 4: Unit-test ModeMachine unchanged** (gate is in service; optional fake later)

Run: `cd android-wlp && ./gradlew test --tests wlp.car.orch.ModeMachineTest`

- [ ] **Step 5: Commit**

```bash
git add android-wlp/app/src/main/java/wlp/car/net/WanNetwork.kt \
  android-wlp/app/src/main/java/wlp/car/net/WanNetworks.kt \
  android-wlp/app/src/main/java/wlp/car/orch/OrchestratorService.kt \
  android-wlp/app/src/test/java/wlp/car/net/WanNetworkTest.kt
git commit -m "fix: wait for WAN before WLP Direct start"
```

---

### Task 4: Verify VPN stop clears share; UI default

**Files:**
- Modify if needed: `DirectVpnService.kt` (`stopEngine`, `onDestroy`, `onRevoke`, failed start)
- Modify if needed: `MainActivity.kt` / `activity_main.xml`
- Modify if needed: `DefaultNetworkMonitor.kt` (re-apply on WAN change must respect decide())

- [ ] **Step 1: Audit clear call sites**

Every path that tears down tun must call `TetherVpnShare.clear()`:
- `stopEngine()` (already)
- failed start after partial tun (already clears via stopEngine)
- `onRevoke` / `onDestroy` via stopEngine

Add clear at the top of failed-start catch if stopEngine order ever skips it.

- [ ] **Step 2: UI**

`shareVpnSwitch` loads from prefs (false default). Hint strings already correct in MainActivity. If XML has `android:checked="true"`, set to false or remove.

- [ ] **Step 3: DefaultNetworkMonitor**

On WAN change it calls `TetherVpnShare.apply`. After Task 2, apply is fail-open; no change required unless it forced share on.

- [ ] **Step 4: Run all android-wlp unit tests**

Run: `cd android-wlp && ./gradlew test`

- [ ] **Step 5: Commit**

```bash
git add android-wlp/app/src/main/java/wlp/car/direct \
  android-wlp/app/src/main/java/wlp/car/MainActivity.kt \
  android-wlp/app/src/main/res/layout/activity_main.xml
git commit -m "fix: ensure SoftAP share clears with VPN stop"
```

---

### Task 5: Build APK and device acceptance checklist

**Files:**
- Build via `./build-android-wlp.sh` or `cd android-wlp && ./gradlew assembleDebug`
- Install with CC3Tool or `adb install -r`

- [ ] **Step 1: Assemble debug APK**

Run: `cd /Users/admin/Projects/Zelensky/call-proxy-ios/.worktrees/android-wlp-car && ./build-android-wlp.sh`  
(or gradle assembleDebug if script needs hub assets)

- [ ] **Step 2: Install on HU when ADB available**

```bash
adb connect <hu>:5555
adb -s <serial> install -r path/to/wlp.car-debug.apk
# Magisk allow for wlp.car only needed to test share=on
```

- [ ] **Step 3: Manual checklist (write results in chat, not in repo unless asked)**

1. Share off, SoftAP on, LTE up: guest browses; `su -c 'iptables -S WLP_SHARE'` has no DROP to carrier.
2. Share on + Direct: guest through VPN; logcat `WlpShare` share=on.
3. `adb shell am force-stop wlp.car`: within 2s chains cleared; guest on LTE.
4. Share off, VPN up: HU apps bypass; SoftAP guests on carrier.
5. After boot with no SoftAP: orchestrator waits or starts Direct when LTE/STA WAN exists; no crash loop.
6. ADB via iPhone STA still works with SoftAP off.

- [ ] **Step 4: Commit build/vendor only if repo tracks APK** (CC3Tool `vendor/wlp/wlp-car.apk`); otherwise skip

If updating vendor APK in Zelensky/CC3Tool, do that in the Zelensky repo as a separate commit after copying the APK.

---

## Spec coverage

| Spec item | Task |
|---|---|
| share default false | 1 |
| apply only share+tun+ap; clear otherwise | 2 |
| clear on VPN stop / fail-open | 2, 4 |
| WAN gate before VPN | 3 |
| SoftAP wlan0 / SoftAP address | existing WanNetwork; Task 3 cellular preference |
| UI hint | 4 |
| Device acceptance | 5 |
| RIL out of scope | no task |
| Hub PROXY / no disallow wlp.car | no change; verify Task 4 audit |

## Execution handoff

Plan complete and saved to `docs/superpowers/plans/2026-12-15-wlp-softap-stock-first.md`.

Two execution options:

1. Subagent-Driven (recommended) — fresh subagent per task, review between tasks  
2. Inline Execution — this session with executing-plans and checkpoints  

Which approach?
