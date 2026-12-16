# WLP master toggle

**Date:** 2026-12-15  
**Status:** approved (chat)  
**Repo:** `call-proxy-ios` branch `feat/android-wlp-car`, package `wlp.car`  
**Related:** [SoftAP stock-first](./2026-12-15-wlp-softap-stock-first-design.md)

## Goal

One master switch so the head unit stays on stock networking until the user turns bypass on. Default off after install and after prefs wipe.

## Pref

| Key | Type | Default |
|---|---|---|
| `wlp_enabled` | boolean | `false` |

## Off (stock)

- `BootReceiver` does not start `OrchestratorService`.
- `OrchestratorService.start` is a no-op when the pref is false.
- Turning the switch off: stop orchestrator (`ACTION_STOP`), stop Direct/WLP engines, clear `TetherVpnShare`, no `tun0`.
- SoftAP / LTE behave without WLP. Share-VPN switch is irrelevant while master is off (UI disabled or ignored).

## On

- Same as SoftAP stock-first: WAN gate → Direct/WLP, hub rules, share SoftAP only if `share_vpn_hotspot` and `tun0` up.

## UI

Top of the left column, above status card:

- Title: «Обход включён»
- Hint off: «Штатная сеть, без туннеля»
- Hint on: «Обход по правилам хаба»
- `MaterialSwitch` bound to `wlp_enabled`

While off: mode toggle, reconnect, and share switch are disabled.

## Non-goals

- `pm disable` of the package (app stays installed; pref gates runtime).
- Per-app VPN allowlists.
- Changing SoftAP share defaults again.
