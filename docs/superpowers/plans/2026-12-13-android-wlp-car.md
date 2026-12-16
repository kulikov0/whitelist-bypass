# Android WLP for car head unit — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** APK WLP на Android 10 магнитоле: автозапуск, Direct по Shadowrocket `.conf` с хаба (с bundle в APK), при недоступности сервера VPN переключение на WLP через ВК и `proxy-routes`, возврат на Direct когда сервер снова отвечает.

**Architecture:** Новый модуль `android-wlp/` с `OrchestratorService` (режим Direct/WLP), `ConfigStore` (hub → cache → bundle), `DirectVpnEngine` (libbox/sing-box после конвертации `.conf`), `WlpEngine` (Go AAR joiner + proxy-routes как iOS), `Reachability` вне WLP-туннеля. Телефонный `android-app` не меняем.

**Tech Stack:** Kotlin, Android Gradle (minSdk 23 / target как у joiner), VpnService, libbox (sing-box), существующий Go `androidbind` AAR, JUnit4.

**Spec:** `docs/superpowers/specs/2026-12-13-android-wlp-car-design.md`

## Global Constraints

- Display name: WLP. Новый `applicationId`, не `bypass.whitelist`.
- Телефонный `android-app` продуктом не менять.
- Конфиг Direct: существующий `/network/clients/<slug>.conf`, без нового API хаба.
- Маркер переключения: handshake к серверу VPN из конфига, не Telegram.
- Режим по умолчанию: Direct. Из WLP возвращаться на Direct при доступности сервера.
- Bundle в APK: `.conf` и `proxy-routes.txt` на момент сборки.
- Resolve: hub fetch → disk cache → APK assets.
- Root/system: silent VpnService, BOOT автозапуск, без диалогов после установки.
- Default slug: `admin-car` (переопределяется в настройках). Пока на хабе нет клиента, build script падает с явной ошибкой или временно качает указанный `WLP_SLUG`.
- Секреты из живого `.conf` не коммитить в git: `assets/bundled/` в `.gitignore`, подтягивать скриптом сборки.
- Проба Reachability в режиме WLP не идёт через звонковый туннель.

## Scope note

Спека = три подсистемы. Этот план — одна очередь из трёх фаз. После фазы 1 уже есть APK с автоматом режимов на фейках. Фаза 2 даёт живой Direct. Фаза 3 — WLP и полный цикл на магнитоле.

## File structure

- Create: `android-wlp/` — Gradle app (копия каркаса с `android-app`, свой package `wlp.car`)
- Create: `android-wlp/app/src/main/java/wlp/car/config/ConfigStore.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/config/ShadowrocketConf.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/config/SingBoxFromShadowrocket.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/orch/Mode.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/orch/ModeMachine.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/orch/OrchestratorService.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/orch/BootReceiver.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/net/Reachability.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/hub/HubClient.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/direct/DirectVpnEngine.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/wlp/WlpEngine.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/ui/...` — Main / Logs / Settings
- Create: `android-wlp/app/src/main/assets/bundled/.gitkeep` + ignore реальных файлов
- Create: `android-wlp/scripts/bundle-hub-assets.sh`
- Create: `build-android-wlp.sh`
- Create: unit tests under `android-wlp/app/src/test/java/wlp/car/...`
- Modify: `relay/pion/ios/fakeip.go` → вынести общую логику в `relay/pion/proxyroutes/` и экспорт в `androidbind` (фаза 3)
- Do not modify: phone product behavior in `android-app/`

---

## Phase 1 — Foundation

### Task 1: Gradle scaffold `android-wlp`

**Files:**
- Create: `android-wlp/` (settings, app module, manifests)
- Create: `build-android-wlp.sh`
- Test: `./build-android-wlp.sh` produces APK path

**Interfaces:**
- Consumes: nothing
- Produces: package `wlp.car`, `applicationId` `wlp.car`, `minSdk = 23`, display name WLP

- [ ] **Step 1: Scaffold app**

Скопировать каркас Gradle из `android-app` (wrapper, libs.versions.toml). В `app/build.gradle.kts`:

```kotlin
android {
    namespace = "wlp.car"
    defaultConfig {
        applicationId = "wlp.car"
        minSdk = 23
        versionName = "0.1.0"
        versionCode = 1
    }
}
```

`AndroidManifest.xml`: `MAIN`/`LAUNCHER`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` / VPN, permission `INTERNET`. Пока без `VpnService` subclass (добавим в фазе 2/3).

- [ ] **Step 2: Empty MainActivity + strings**

`MainActivity` показывает Text `WLP` и `mode=offline`. `strings.xml`: `app_name` = `WLP`.

- [ ] **Step 3: Build script**

```sh
#!/bin/sh
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT/android-wlp"
./gradlew assembleDebug
APK="app/build/outputs/apk/debug/app-debug.apk"
test -f "$APK"
mkdir -p "$ROOT/prebuilts"
cp "$APK" "$ROOT/prebuilts/wlp-car-debug.apk"
echo "APK ready: prebuilts/wlp-car-debug.apk"
```

- [ ] **Step 4: Run build**

Run: `chmod +x build-android-wlp.sh && ./build-android-wlp.sh`  
Expected: exit 0, file `prebuilts/wlp-car-debug.apk`

- [ ] **Step 5: Commit**

```bash
git add android-wlp build-android-wlp.sh
git commit -m "feat: каркас Android WLP для магнитолы"
```

---

### Task 2: ConfigStore (hub → cache → bundle)

**Files:**
- Create: `android-wlp/app/src/main/java/wlp/car/config/ConfigStore.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/hub/HubClient.kt`
- Create: `android-wlp/app/src/test/java/wlp/car/config/ConfigStoreTest.kt`
- Create: `android-wlp/app/src/test/resources/bundled/client.conf` (fixture, fake secrets)
- Create: `android-wlp/app/src/test/resources/bundled/proxy-routes.txt`

**Interfaces:**
- Consumes: `HubClient.fetchText(url: String): String?`, `AssetReader.read(name: String): String?`
- Produces:
  - `data class ResolvedConfig(val clientConf: String, val proxyRoutes: String, val source: ConfigSource)`
  - `enum class ConfigSource { HUB, CACHE, BUNDLE }`
  - `class ConfigStore(hub: HubClient, cacheDir: File, assets: AssetReader, slug: String, baseUrl: String = "https://ruserverhub.ru")`
  - `suspend fun ConfigStore.resolve(): ResolvedConfig`
  - URLs: `"$baseUrl/network/clients/$slug.conf"`, `"$baseUrl/network/clients/proxy-routes.txt"`

- [ ] **Step 1: Write failing tests**

```kotlin
class ConfigStoreTest {
    @Test
    fun hubWinsOverCacheAndBundle() = runBlocking {
        val hub = FakeHub(mapOf(
            "https://ruserverhub.ru/network/clients/admin-car.conf" to "CONF_HUB",
            "https://ruserverhub.ru/network/clients/proxy-routes.txt" to "ROUTES_HUB",
        ))
        val cache = tempDir()
        cache.resolve("client.conf").writeText("CONF_CACHE")
        cache.resolve("proxy-routes.txt").writeText("ROUTES_CACHE")
        val store = ConfigStore(hub, cache, FakeAssets("CONF_BUNDLE", "ROUTES_BUNDLE"), "admin-car")
        val r = store.resolve()
        assertEquals("CONF_HUB", r.clientConf)
        assertEquals(ConfigSource.HUB, r.source)
        assertEquals("CONF_HUB", cache.resolve("client.conf").readText())
    }

    @Test
    fun cacheWhenHubFails() = runBlocking {
        val cache = tempDir()
        cache.resolve("client.conf").writeText("CONF_CACHE")
        cache.resolve("proxy-routes.txt").writeText("ROUTES_CACHE")
        val store = ConfigStore(FakeHub(emptyMap()), cache, FakeAssets("CONF_BUNDLE", "ROUTES_BUNDLE"), "admin-car")
        val r = store.resolve()
        assertEquals("CONF_CACHE", r.clientConf)
        assertEquals(ConfigSource.CACHE, r.source)
    }

    @Test
    fun bundleWhenNoHubNoCache() = runBlocking {
        val store = ConfigStore(FakeHub(emptyMap()), tempDir(), FakeAssets("CONF_BUNDLE", "ROUTES_BUNDLE"), "admin-car")
        val r = store.resolve()
        assertEquals("CONF_BUNDLE", r.clientConf)
        assertEquals("ROUTES_BUNDLE", r.proxyRoutes)
        assertEquals(ConfigSource.BUNDLE, r.source)
    }
}
```

- [ ] **Step 2: Run tests — expect FAIL**

Run: `cd android-wlp && ./gradlew test --tests wlp.car.config.ConfigStoreTest`  
Expected: FAIL (class missing)

- [ ] **Step 3: Implement ConfigStore + HubClient**

`resolve()`: try fetch both URLs; if both ok, write cache, return HUB. Else if both cache files exist, return CACHE. Else read assets `bundled/client.conf` and `bundled/proxy-routes.txt`, return BUNDLE. If bundle missing, throw `IllegalStateException("no config")`.

- [ ] **Step 4: Run tests — expect PASS**

Run: `cd android-wlp && ./gradlew test --tests wlp.car.config.ConfigStoreTest`  
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add android-wlp/app/src/main/java/wlp/car/config android-wlp/app/src/main/java/wlp/car/hub android-wlp/app/src/test
git commit -m "feat: ConfigStore hub cache bundle для WLP"
```

---

### Task 3: ShadowrocketConf parser (endpoints)

**Files:**
- Create: `android-wlp/app/src/main/java/wlp/car/config/ShadowrocketConf.kt`
- Create: `android-wlp/app/src/test/java/wlp/car/config/ShadowrocketConfTest.kt`
- Create: `android-wlp/app/src/test/resources/fixtures/sample.conf`

**Interfaces:**
- Consumes: raw `.conf` text
- Produces:
  - `data class ProxyEndpoint(val name: String, val type: String, val host: String, val port: Int)`
  - `data class ParsedConf(val updateUrl: String?, val proxies: List<ProxyEndpoint>, val proxyGroupNames: List<String>)`
  - `object ShadowrocketConf { fun parse(text: String): ParsedConf }`
  - `fun ParsedConf.primaryEndpoints(): List<ProxyEndpoint>` — члены первой группы `PROXY` / fallback, иначе все proxies

Fixture `sample.conf` (без боевых секретов):

```
[General]
update-url = https://ruserverhub.ru/network/clients/admin-car.conf

[Proxy]
NodeA = vless,1.2.3.4,443,password=uuid-test,encryption=none,tls=true
NodeB = hysteria2,5.6.7.8,443,password=user:pass,skip-cert-verify=true

[Proxy Group]
PROXY = fallback, NodeA, NodeB, interval=300, timeout=5

[Rule]
FINAL,PROXY
```

- [ ] **Step 1: Failing test**

```kotlin
@Test
fun parsesHostsAndPrimaryGroup() {
    val text = javaClass.getResource("/fixtures/sample.conf")!!.readText()
    val parsed = ShadowrocketConf.parse(text)
    assertEquals(2, parsed.proxies.size)
    assertEquals("1.2.3.4", parsed.proxies[0].host)
    assertEquals(443, parsed.proxies[0].port)
    assertEquals(listOf("NodeA", "NodeB"), parsed.primaryEndpoints().map { it.name })
}
```

- [ ] **Step 2: Run — FAIL**

Run: `./gradlew test --tests wlp.car.config.ShadowrocketConfTest`

- [ ] **Step 3: Implement parser**

Секции `[General]`, `[Proxy]`, `[Proxy Group]`. Строка proxy: `Name = type,host,port,...`. Группа: `PROXY = fallback, Name1, Name2, interval=...` — имена до первого `key=`.

- [ ] **Step 4: Run — PASS**

- [ ] **Step 5: Commit**

```bash
git commit -am "feat: парсер Shadowrocket conf для endpoints"
```

---

### Task 4: ModeMachine

**Files:**
- Create: `android-wlp/app/src/main/java/wlp/car/orch/Mode.kt`
- Create: `android-wlp/app/src/main/java/wlp/car/orch/ModeMachine.kt`
- Create: `android-wlp/app/src/test/java/wlp/car/orch/ModeMachineTest.kt`

**Interfaces:**
- Consumes:
  - `interface DirectPort { suspend fun start(conf: String): Boolean; suspend fun stop() }`
  - `interface WlpPort { suspend fun start(routes: String): Boolean; suspend fun stop() }`
  - `interface ProbePort { suspend fun anyReachable(endpoints: List<ProxyEndpoint>): Boolean }`
- Produces:
  - `enum class Mode { OFFLINE, CONNECTING, DIRECT, WLP }`
  - `class ModeMachine(direct: DirectPort, wlp: WlpPort, probe: ProbePort)`
  - `suspend fun tick(conf: ResolvedConfig): Mode` — один шаг оркестрации
  - `var mode: Mode` (observable later)

Семантика `tick`:

1. Parse endpoints from `conf.clientConf`.
2. If `mode` is OFFLINE or CONNECTING or DIRECT: `direct.start`; on true → DIRECT; on false → `direct.stop`, `wlp.start(routes)` → WLP or OFFLINE.
3. If `mode` is WLP: if `probe.anyReachable(endpoints)` then `wlp.stop()`, `direct.start` → DIRECT on success else stay WLP.
4. Never call probe through WLP tunnel (probe implementation binds outside; machine only calls the port).

- [ ] **Step 1: Failing tests**

```kotlin
@Test
fun directSuccessStaysDirect() = runBlocking {
    val direct = FakeDirect(ok = true)
    val wlp = FakeWlp()
    val m = ModeMachine(direct, wlp, FakeProbe(false))
    assertEquals(Mode.DIRECT, m.tick(bundleConfig()))
    assertEquals(1, direct.starts)
    assertEquals(0, wlp.starts)
}

@Test
fun directFailGoesWlp() = runBlocking {
    val m = ModeMachine(FakeDirect(ok = false), FakeWlp(ok = true), FakeProbe(false))
    assertEquals(Mode.WLP, m.tick(bundleConfig()))
}

@Test
fun wlpRecoversToDirectWhenProbeOk() = runBlocking {
    val direct = FakeDirect(ok = true)
    val wlp = FakeWlp(ok = true)
    val m = ModeMachine(direct, wlp, FakeProbe(false))
    assertEquals(Mode.WLP, m.tick(bundleConfig().also { /* force fail first */ }))
    // manually set: first tick with failing direct
}
```

Уточнить третий тест так:

```kotlin
@Test
fun wlpRecoversToDirectWhenProbeOk() = runBlocking {
    val direct = FakeDirect(results = mutableListOf(false, true))
    val wlp = FakeWlp(ok = true)
    val probe = FakeProbe(false)
    val m = ModeMachine(direct, wlp, probe)
    assertEquals(Mode.WLP, m.tick(bundleConfig()))
    probe.reachable = true
    assertEquals(Mode.DIRECT, m.tick(bundleConfig()))
    assertEquals(1, wlp.stops)
}
```

- [ ] **Step 2: Run — FAIL**

- [ ] **Step 3: Implement ModeMachine**

- [ ] **Step 4: Run — PASS**

- [ ] **Step 5: Commit**

```bash
git commit -am "feat: ModeMachine Direct WLP recover"
```

---

### Task 5: Reachability

**Files:**
- Create: `android-wlp/app/src/main/java/wlp/car/net/Reachability.kt`
- Create: `android-wlp/app/src/test/java/wlp/car/net/ReachabilityTest.kt`

**Interfaces:**
- Consumes: `ProxyEndpoint`
- Produces: `class Reachability(timeoutMs: Int = 5_000) : ProbePort` with `suspend fun anyReachable(endpoints: List<ProxyEndpoint>): Boolean`
- TCP connect to `host:port`. Optional TLS for type `vless` (socket connect достаточно для маркера «оператор пускает до сервера»).
- Для тестов: injectable `SocketFactory` / `Connector` interface:

```kotlin
fun interface Connector {
    fun connect(host: String, port: Int, timeoutMs: Int): Boolean
}
```

- [ ] **Step 1: Test with fake connector**

```kotlin
@Test
fun anyHostOk() = runBlocking {
    val r = Reachability(connector = Connector { host, _, _ -> host == "1.2.3.4" })
    assertTrue(r.anyReachable(listOf(ProxyEndpoint("A","vless","1.2.3.4",443))))
}
```

- [ ] **Step 2–4: FAIL → implement → PASS**

- [ ] **Step 5: Commit**

```bash
git commit -am "feat: Reachability TCP probe для VPN server"
```

---

### Task 6: UI shell + BootReceiver + OrchestratorService (fake engines)

**Files:**
- Create: `OrchestratorService.kt`, `BootReceiver.kt`
- Create: UI Main / status / force Direct / force WLP
- Modify: `AndroidManifest.xml`
- Test: instrumented optional; unit test service wiring with fakes if pure

**Interfaces:**
- Consumes: `ModeMachine`, `ConfigStore`
- Produces: foreground service looping `tick` every 30s (Direct) / 15s (WLP); sticky notification with mode
- `BootReceiver` → `ContextCompat.startForegroundService(OrchestratorService)`
- Settings: `slug` in SharedPreferences, default `admin-car`

- [ ] **Step 1: Wire FakeDirect/FakeWlp into debug build** so service starts and notification shows CONNECTING → DIRECT/WLP based on FakeDirect flag in settings

- [ ] **Step 2: Main UI**

Крупный статус: mode + source (HUB/CACHE/BUNDLE). Кнопки: Reconnect, Force Direct, Force WLP. Лог TextView.

- [ ] **Step 3: Manifest**

`BootReceiver` exported=false with BOOT_COMPLETED. Service `foregroundServiceType="specialUse"` / `dataSync` as needed for API 34; on API 29 head unit use compatible type.

- [ ] **Step 4: Manual check on emulator**

Run: install debug APK, `adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -n wlp.car/.orch.BootReceiver`  
Expected: notification with mode

- [ ] **Step 5: Commit**

```bash
git commit -am "feat: OrchestratorService и UI оболочки WLP"
```

---

## Phase 2 — Direct VPN

### Task 7: Sing-box profile from Shadowrocket

**Files:**
- Create: `SingBoxFromShadowrocket.kt`
- Test: `SingBoxFromShadowrocketTest.kt`

**Interfaces:**
- Consumes: `ParsedConf` + raw rule lines
- Produces: `fun toSingBoxJson(confText: String): String` — JSON 1.8+ compatible with libbox: outbounds for each proxy (vless reality / hysteria2), `urltest` or `fallback` group, route rules from `[Rule]`, DNS from `[General]`

Минимальный контракт теста:

```kotlin
@Test
fun buildsOutboundForVless() {
    val json = SingBoxFromShadowrocket.toSingBoxJson(sampleConf)
    assertTrue(json.contains("\"type\": \"vless\""))
    assertTrue(json.contains("1.2.3.4"))
}
```

Полный маппинг всех типов Shadowrocket rule не нужен в первом проходе: DOMAIN-SUFFIX, DOMAIN, IP-CIDR, FINAL. Остальное логировать и skip.

- [ ] **Steps: FAIL test → implement → PASS → commit**

```bash
git commit -am "feat: конвертер Shadowrocket conf в sing-box JSON"
```

---

### Task 8: DirectVpnEngine + libbox

**Files:**
- Create: `direct/DirectVpnEngine.kt`, `direct/DirectVpnService.kt`
- Modify: `app/build.gradle.kts` — `implementation(files("libs/libbox.aar"))`. Download matching SFA/libbox AAR for sing-box ≥ 1.10 into `android-wlp/app/libs/` and record the exact version filename in the commit message
- Modify: ModeMachine wiring to real Direct

**Interfaces:**
- Consumes: conf text → `toSingBoxJson` → libbox start
- Produces: `DirectVpnEngine.start(conf): Boolean` = true только когда libbox сообщает connected / outbound handshake ok в пределах 20s
- `stop()` рвёт tun

Root/silent: если `VpnService.prepare(context) == null` или app system — стартовать без UI. Иначе записать в лог `vpn_permission_needed` (на целевой магнитоле prepare должен быть пуст).

- [ ] **Step 1: Unit test engine with FakeLibbox**

```kotlin
interface LibboxGateway {
    fun start(json: String): Boolean
    fun stop()
}
```

- [ ] **Step 2: Implement real gateway wrapping libbox**

- [ ] **Step 3: Device test**

На сети без whitelist: Direct connected, `2ip`/curl через устройство показывает exit IP Финляндии/Германии из конфига.

- [ ] **Step 4: Commit**

```bash
git commit -am "feat: DirectVpnEngine на libbox"
```

---

### Task 9: Bundle script

**Files:**
- Create: `android-wlp/scripts/bundle-hub-assets.sh`
- Modify: `build-android-wlp.sh` to call bundle before assembleRelease
- Create: `android-wlp/app/src/main/assets/bundled/.gitignore` ignoring `client.conf` and `proxy-routes.txt`

**Interfaces:**
- Env: `WLP_SLUG` default `admin-car`, `WLP_HUB=https://ruserverhub.ru`
- Script:

```sh
#!/bin/sh
set -e
SLUG="${WLP_SLUG:-admin-car}"
HUB="${WLP_HUB:-https://ruserverhub.ru}"
OUT="android-wlp/app/src/main/assets/bundled"
mkdir -p "$OUT"
curl -fsS "$HUB/network/clients/$SLUG.conf" -o "$OUT/client.conf"
curl -fsS "$HUB/network/clients/proxy-routes.txt" -o "$OUT/proxy-routes.txt"
test -s "$OUT/client.conf"
test -s "$OUT/proxy-routes.txt"
echo "bundled $SLUG $(wc -c < "$OUT/client.conf") bytes"
```

Release build без успешного curl — fail.

- [ ] **Steps: run script → files appear → release build includes assets → commit scripts only (not secrets)**

```bash
git add android-wlp/scripts build-android-wlp.sh android-wlp/app/src/main/assets/bundled/.gitignore
git commit -m "feat: bundle hub conf и proxy-routes при сборке WLP"
```

---

## Phase 3 — WLP path + full loop

### Task 10: Export proxy-routes to Android bind

**Files:**
- Create: `relay/pion/proxyroutes/routes.go` (move logic from `relay/pion/ios/fakeip.go`)
- Modify: `relay/pion/ios/fakeip.go` to call shared package
- Modify: `relay/androidbind/mobile.go` (or new file) export `LoadProxyRoutes`, `ProxyMatchDomains`, `ProxyIPv4CIDRs`
- Test: Go tests move/adapt from `fakeip_test.go`

**Interfaces:**
- Same as iOS: `LoadProxyRoutes(text string) error`, `ProxyIPv4CIDRs() string`, `ProxyMatchDomains() string`

- [ ] **Step 1: Move + keep iOS tests green**

Run: `cd relay && go test ./pion/proxyroutes/ ./pion/ios/`

- [ ] **Step 2: Export to androidbind + rebuild AAR** (`./build-go.sh` or project script)

- [ ] **Step 3: Commit**

```bash
git commit -am "feat: proxy-routes shared + androidbind export"
```

---

### Task 11: WlpEngine

**Files:**
- Create: `wlp/WlpEngine.kt`
- Reuse patterns from `android-app/.../HeadlessSessionService.kt`, `TunnelVpnService.kt`
- Hub call like iOS `HubCall.swift`: `POST /exit/call` body `{"sub_id": slug}`

**Interfaces:**
- Consumes: `subId: String`, `routesText: String`, Go AAR
- Produces: `suspend fun start(routes: String): Boolean`
  1. POST call until link or timeout 90s  
  2. Headless join  
  3. `LoadProxyRoutes(routes)`  
  4. VpnService with included routes = CIDRs from bind (split), not default route  
  5. tun2socks to local socks  
- `stop()` ends join + vpn

- [ ] **Step 1: Unit test HubCall parsing** (200+link, 409, 404)

- [ ] **Step 2: Integrate join + split VPN**

- [ ] **Step 3: On device with whitelist simulation (block VPN IP via iptables/root): mode becomes WLP, proxy-routes traffic works**

- [ ] **Step 4: Commit**

```bash
git commit -am "feat: WlpEngine call join proxy-routes"
```

---

### Task 12: Full orchestrator wiring + car checklist

**Files:**
- Modify: `OrchestratorService` to use real Direct + Wlp + Reachability
- Modify: probe while WLP uses `ConnectivityManager.bindProcessToNetwork` / unprotected socket so probe bypasses VPN

**Interfaces:**
- Consumes: all prior
- Produces: shippable release APK `prebuilts/wlp-car.apk`

Checklist (магнитола root/system):

1. Fresh install, airplane then mobile: bundle source in UI, Direct attempts.  
2. Server reachable: mode Direct, rules from conf.  
3. Block server IPs: mode WLP within one tick interval.  
4. Unblock: back to Direct without taps.  
5. Reboot: BOOT starts orchestrator, mode restores without UI.

- [ ] **Step 1: Wire real ports in service**

- [ ] **Step 2: Bypass VPN for Reachability**

```kotlin
// use NetworkCallback for cellular/wifi and socket on that Network
network.socketFactory.createSocket().connect(...)
```

- [ ] **Step 3: Release build with bundle script**

Run: `WLP_SLUG=admin-car ./build-android-wlp.sh release`  
Expected: `prebuilts/wlp-car.apk`

- [ ] **Step 4: Commit**

```bash
git commit -am "feat: полный цикл Direct WLP на оркестраторе"
```

---

## Self-review vs spec

| Spec item | Task |
|---|---|
| New APK WLP, not phone joiner | 1 |
| Bundle conf + routes at build | 9, 2 |
| Resolve hub → cache → bundle | 2 |
| Direct from existing `.conf` | 3, 7, 8 |
| Switch on VPN server handshake fail | 4, 5, 8 |
| WLP via `/exit/call` + proxy-routes | 10, 11 |
| Recover to Direct | 4, 12 |
| Boot + silent root/system | 6, 8, 12 |
| UI status / overrides | 6 |
| No Telegram probe | 5 |

No TBD left for engine choice: Direct = libbox after Shadowrocket→sing-box JSON. WLP = existing Go AAR + shared proxyroutes.
