# WLP SoftAP: stock first, VPN overlay

**Date:** 2026-12-15  
**Status:** approved (chat)  
**Repo:** `call-proxy-ios` branch `feat/android-wlp-car`, package `wlp.car`  
**Related:** [android-wlp-car](./2026-12-13-android-wlp-car-design.md), CC3Tool WLP install / logs  
**Approach:** A (stock SoftAP first, VPN on top)

## Goal

On the Teyes CC3 head unit, WLP keeps hub bypass for the unit itself: Direct when the VPN server is reachable, WLP call mode when it is not, with hub client config and `proxy-routes` rules applied.

SoftAP by default shares **carrier internet** via stock Android tethering NAT (plus `cc3_tether_heal` when SoftAP is actually enabled). Sharing the bypass to hotspot clients is an explicit opt-in and only while `tun0` is up.

## Problem this fixes

Embedding WLP broke stock networking on the HU:

- `VpnService` took UID range `0-99999`; snapshots showed `default=none` whenever `tun0` was up.
- `TetherVpnShare` with default `share_vpn_hotspot=true` installed `DROP` SoftAP→carrier. Guests lived only through `tun0`. VPN flap left SoftAP with no internet while LTE could still work.
- SoftAP on this Unisoc unit is `wlan0`, not `wlan1`.
- Orchestrator races (`force=wlp`, async STOP before START) left UI saying Direct with no tunnel.
- Separately, telephony often showed `ERROR_UNSPECIFIED` / modem PDP without a working Android data attach. That stays out of this spec.

## Non-goals

- Fixing RIL / `ERROR_UNSPECIFIED` / modem PDP attach.
- USB ADB.
- Mac WLP / desktop joiner.
- New hub config formats.
- Per-app VPN allowlists or excluding `adbd` from the tunnel (follow-up if ADB STA still suffers).

## Decisions

| Topic | Choice |
|---|---|
| SoftAP default path | Carrier NAT / stock tether (+ `cc3_tether_heal` when AP enabled) |
| Share bypass to guests | Pref `share_vpn_hotspot`, **default false** (was true) |
| Share rules when VPN dies | Clear `WLP_SHARE` / `WLP_SHARE_NAT` immediately (fail-open to carrier) |
| Boot | Still start `OrchestratorService`; do not raise VPN until a usable WAN exists |
| HU bypass | Unchanged Direct / WLP mode machine + hub rules |
| SoftAP detect | Treat Unisoc SoftAP on `wlan0` (existing `WanNetwork` SoftAP address / tether iface logic) |
| `cc3_tether_heal` | AP-only; must not fight empty `WLP_*` when share is off; must not rewrite `WLP_*` when share is on |

## Behavior

### SoftAP without share (default)

1. User enables SoftAP. Stock upstream is cellular when LTE is up.
2. `cc3_tether_heal` may install AP→LTE NAT only while SoftAP is enabled.
3. WLP may run Direct/WLP for apps on the HU. `TetherVpnShare` keeps chains empty. No `DROP` SoftAP→WAN.

### SoftAP with share on

1. Pref true and `tun0` UP.
2. `TetherVpnShare` installs forward SoftAP↔`tun0`, MASQUERADE out `tun0`, and DROP SoftAP→carrier so guests prefer VPN.
3. If `tun0` goes down, VPN service stops, or share is turned off: clear those rules within 2 seconds. Guests fall back to carrier without reboot.

### Boot / orchestrator

1. `BOOT_COMPLETED` starts `OrchestratorService`.
2. Service waits for usable WAN (cellular link up, or validated non-AP Wi-Fi). Backoff + connectivity callbacks. No VPN establish with no WAN.
3. Mode machine stays: load config hub, then cache, then bundle; try Direct handshake, else WLP; probe recovers to Direct.
4. Keep fixes already landed: clear stuck `force=wlp` after failed call; synchronous stop before start so STOP cannot kill a fresh tunnel.
5. `setUnderlyingNetworks` prefers cellular. Do not pin SoftAP iface as underlying.

### VpnService

- Keep current Direct/`libbox` autoRoute and hub PROXY path for `ruserverhub.ru`.
- Do not `addDisallowedApplication(wlp.car)` (hub bind must enter tun).
- Guests never get a second VpnService. Share path is iptables SoftAP→`tun0` only.

## Components to change

| Piece | Change |
|---|---|
| `Prefs.shareVpnToHotspot` | Default `false` |
| `TetherVpnShare` | Gate on share **and** `tun0` up; clear on down; optional short watcher from VPN/orchestrator lifecycle |
| `OrchestratorService` / boot path | WAN gate before Direct/WLP start |
| `DirectVpnService` / engine stop | On stop or tun loss, call `TetherVpnShare.clear()` |
| UI copy | Hint: off = guests get operator internet; on = guests use VPN while tunnel is up |
| CC3Tool install (if needed) | Magisk for `wlp.car` still required only when share is on |

## Errors

| Case | Behavior |
|---|---|
| Share on, no root/`su` | Log `WlpShare` failure; leave stock SoftAP alone (no half-applied DROP) |
| Share on, tun flaps | Clear rules on down; re-apply when tun returns if pref still on |
| No WAN at boot | Wait; SoftAP stock path independent of WLP |
| Hub unreachable on carrier | Use cache/bundle; PROXY path for hub when Direct is up (existing fix) |

## Tests

Unit:

- Pref default share is false.
- `TetherVpnShare` apply with share=false or tun down → clear only.
- apply with share=true and tun up → script includes MASQUERADE out tun0 and DROP to WAN.
- Orchestrator does not call Direct start while WAN gate closed (fake connectivity).

On device (CC3):

1. Boot, share off, SoftAP on, LTE up → guest has internet; `WLP_SHARE` empty or no DROP.
2. Share on + Direct up → guest via VPN; log `share=on`.
3. `am force-stop wlp.car` or kill tun → within 2s share rules gone; guest on LTE again.
4. Share off while VPN up → no DROP; HU still bypasses for apps.
5. Hub fetch shows `source=hub` when PROXY works.
6. ADB over iPhone STA still works with SoftAP off.

## Success

Stock SoftAP works without WLP share. HU still gets Direct/WLP and hub rules. Optional share sends guests through VPN only while the tunnel is healthy, and fails open to carrier when it is not.
