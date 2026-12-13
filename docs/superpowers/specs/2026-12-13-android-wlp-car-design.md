# Android WLP for car head unit

**Date:** 2026-12-13  
**Status:** draft for review  
**Repo:** `call-proxy-ios`  
**Product name:** WLP  
**Reference:** iOS app `ios-vpn-app` (display name WLP)

## Goal

APK for Android 10 head unit that starts with the unit, keeps internet for allowed destinations without taps, and switches path when the operator whitelist blocks the VPN server.

Default path is Direct VPN with the same hub client artifact used by Shadowrocket / Happ / sing-box. Fallback path is WLP through a VK call, with hub `proxy-routes` only in the tunnel.

## Decisions

| Topic | Choice |
|---|---|
| Product shape | New APK `android-wlp/`, UX like iPhone WLP |
| Phone joiner | `android-app` stays as is |
| Direct config | Existing hub files/URLs under `/network/clients/...`, no new format |
| WLP routes | Same as iOS: `proxy-routes.txt` from hub, split tunnel by domain/CIDR |
| Switch marker | Handshake to VPN server from config. Not Telegram |
| Default mode | Direct. Return to Direct when the server is reachable again |
| Privileges | Root or system app: silent VpnService, boot start, no consent dialogs |
| First ship | Full loop: boot, Direct, fail to WLP, recover to Direct |
| Bundled config | APK ships with the latest hub client config and proxy-routes at build time |

## Modes

### Direct

RKN-style blocks only. The head unit can reach the VPN server.

1. Load client config: hub fetch, else disk cache, else APK bundle.  
2. Start Direct tunnel with rules from that config.  
3. Stay while the tunnel reports connected to the server.

### WLP

Operator whitelist. The VPN server is unreachable directly. VK stays reachable.

1. Stop Direct attempt.  
2. `POST /exit/call` with car `sub_id`, get join link.  
3. Headless join through existing Go AAR stack.  
4. Apply `proxy-routes.txt`. Only those domains and CIDRs enter the call tunnel.

## Orchestrator

Foreground service. Starts on `BOOT_COMPLETED` and when connectivity returns.

```
network up (or boot with no network)
  → load config: fresh from hub if reachable, else last cache, else bundled in APK
  → try Direct (handshake to server)
  → success: mode = Direct
  → fail: mode = WLP (call + bundled or cached proxy-routes)
while mode = WLP:
  → probe VPN server outside the call tunnel
  → reachable: stop WLP, start Direct
while mode = Direct:
  → if tunnel drops and server unreachable: switch to WLP
```

Probe and handshake mean: TCP/TLS or the protocol in the config reaches the server endpoint and the engine reports connected. Raising an empty VpnService interface is not success.

### Bundled assets

The APK includes the latest known hub artifacts at build time:

- Direct client config for the car slug (default: Shadowrocket `.conf`)
- `proxy-routes.txt`

Priority at runtime: hub fetch → on-disk cache from a previous successful fetch → bundled assets. Fresh install with hub unreachable still has rules in the APK and can attempt Direct. WLP still needs a call link; routes themselves come from cache or the bundle. Release build pulls the latest files from the hub into `android-wlp` assets before packaging.

While in WLP, Reachability must not send the probe through the call tunnel. Bind the probe to the physical network or exclude the server address from the WLP tunnel the same way iOS keeps the join path on the normal network until routes apply.

## Hub identity

Car gets its own client, not `admin-iphone`.

- Direct: `/network/clients/<slug>.conf` (or the same public URL the hub already publishes for that client).  
- WLP call: `POST https://ruserverhub.ru/exit/call` with `{"sub_id": "<same slug>"}`.  
- Routes: `https://ruserverhub.ru/network/clients/proxy-routes.txt`.

Default slug example: `admin-car`. Overridable in settings or at install.

## Architecture

New module: `android-wlp/`.

| Module | Does | Does not |
|---|---|---|
| `OrchestratorService` | Boot, mode selection, switch, retries | Parse config, VK join |
| `DirectVpnEngine` | Resolve config (hub / cache / bundle), run Direct tunnel, emit connected/failed | Calls, proxy-routes |
| `WlpEngine` | `/exit/call`, headless join, load proxy-routes (hub / cache / bundle), split TUN | Direct VLESS/HY2 |
| `Reachability` | Probe host:port from config outside WLP tunnel | Choose mode |
| `HubClient` | Hub URLs for config, routes, call; write disk cache after fetch | UI |
| UI | Status, log, manual override Direct/WLP, slug | Own the tunnel |

Reuse Go AAR / headless / tun2socks from the joiner tree. Do not change the phone `android-app` product behavior.

### Direct engine note

First ship uses one existing hub artifact for the car client. Default assumption: Shadowrocket `.conf` at `/network/clients/<slug>.conf`. The implementation plan pins the real URL and format after checking what the hub publishes for that slug. The same file is copied into the APK assets at release build. No new hub API in this spec.

## UI

Same language as iOS WLP: status ring, mode label (Direct / WLP / Connecting / Offline), log, settings.

Head unit layout: large status and mode, readable at a glance. Normal operation needs no taps.

Debug overrides stay available: reconnect, force Direct, force WLP.

## Errors

| Case | Behavior |
|---|---|
| No network | Wait for connectivity; keep bundled/cached rules ready |
| Hub config fetch fails | Use last good cache; if none, use APK bundled assets; retry fetch in background |
| Direct handshake fails | Switch to WLP |
| `/exit/call` 404 / 409 / timeout | Retry with backoff, show status, no dialogs |
| Recover to Direct fails after probe ok | Fall back to WLP and retry later |

## Out of scope

- Changing phone `android-app` UX or package id  
- New hub provision formats  
- Telegram as a mode probe  
- Non-root silent VPN on stock phones  
- Sharing a hotspot for passengers as a separate product goal  

## Tests

Unit, no device:

- Mode machine: Direct ok, Direct fail → WLP, WLP + server reachable → Direct  
- Config resolve order: hub → cache → bundle  
- Parse server endpoint from hub config  
- Reachability mock: reachable / timeout  

On head unit or rooted emulator:

- Fresh install, hub blocked, bundled config present → Direct still attempts with bundled rules  
- Boot → Direct when server reachable  
- Block server → WLP with proxy-routes from bundle/cache  
- Unblock server → back to Direct without taps  

## Success

After install as system/root app, powering the head unit yields a working path without user action: rules exist even before the first hub fetch, Direct when the VPN server answers, WLP when it does not, and return to Direct when the operator whitelist lifts.
