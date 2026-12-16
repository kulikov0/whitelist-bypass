# WLP: fail-safe watchdog без поломки штатной сети

**Дата:** 2026-12-16  
**Статус:** implemented  
**Репо:** `call-proxy-ios` worktree `android-wlp-car`, пакет `wlp.car`  
**Related:** [safe-modes](./2026-12-15-wlp-safe-modes-design.md), [SoftAP stock-first](./2026-12-15-wlp-softap-stock-first-design.md), [master toggle](./2026-12-15-wlp-master-toggle-design.md)  
**Approach:** Orchestrator watchdog (вариант 1)

## Цель

При включённом обходе ГУ не остаётся с мёртвым `tun0` или share-правилами, когда штатная сеть должна жить. Закрытый WAN-гейт или мёртвый туннель → сразу teardown VPN + clear share → LTE/SoftAP работают → backoff и retry.

## Проблема

Сейчас при `!mayStartVpn` оркестратор только ждёт и зовёт `TetherVpnShare.apply(..., tunnelStable=false)`. Уже поднятый `DirectVpnService` / `tun0` не гасится. SoftAP без LTE при живом VPN ломает ADB по точке и сток-раздачу.

## Не цели

- Split-routing / per-app VPN  
- Health-ping через tun  
- Правки `wifi_on` / SoftAP / airplane / CarPlay / captive  
- Редизайн ModeMachine  
- Обязательный reboot  
- Запись `always_on_vpn_*`

## Решения

| Тема | Выбор |
|---|---|
| Где teardown | `OrchestratorService` (один источник) |
| Триггер | `!mayStartVpn` или engines должны быть down при OFFLINE/gate |
| Скорость | Sync stop на тике; короткий wake по смене сети, не ждать 15–30 с |
| Retry | Backoff 5 → 10 → 20 с, cap 60 с, сброс после успешного up |
| Share | Уже clear в `stopEngine` / `apply`; watchdog обязан звать teardown, не только clear |
| UI | Activity «ждёт WAN» / «туннель снят, штатная сеть»; tun=down, share fail-open |

## Поведение

1. `wlp_enabled=false` — без изменений: `shutdownEngines()` + clear share.  
2. `wlp_enabled=true` и `!mayStartVpn` — **новое:** если VPN/WLP ещё up → sync `shutdownEngines()` + `TetherVpnShare.clear()`; статус waiting WAN; SoftAP/LTE не трогать.  
3. Mode OFFLINE или `DirectVpnService` не running при ожидании туннеля — share clear; engines stopped.  
4. WAN снова проходит `mayStartVpn` — после backoff обычный `ModeMachine.tick`.  
5. Share on и tun down — правила сняты не позже teardown (цель: до 2 с от обнаружения).

## Компоненты

| Кусок | Изменение |
|---|---|
| `OrchestratorService.runLoop` | При закрытом гейте — teardown, не только wait |
| Connectivity wake | `NetworkCallback` на смену default/WAN: прерывает текущий `delay` цикла (Channel/Job), без отдельного сервиса |
| `RuntimeActivity` / labels | Явная формулировка «штатная сеть, ждёт WAN» |
| Unit tests | Гейт закрыт при «running» → stop вызван; гейт открыт → start после backoff |
| CC3Tool | Без обязательных правок снимка |

## Ошибки

| Случай | Поведение |
|---|---|
| Teardown упал | Лог; повтор на следующем тике |
| Флапп LTE | Backoff; не крутить start/stop каждый тик |
| Share clear без root | Как сейчас: лог, сток SoftAP не трогаем |

## Тесты

- Unit: при `mayStartVpn=false` и поднятом direct-port → `stop()` вызван, share clear.  
- Unit: backoff не стартует VPN, пока гейт закрыт.  
- Unit: после открытия гейта tick снова идёт (мок ModeMachine / ports).  
- Ручной: SoftAP без LTE при включённом обходе → `tun0` down, ADB по точке жив; LTE появляется → туннель поднимается после backoff.

## Вне скоупа

Ping health через tun. Split. Purge/CC3Tool install (уже отдельно).
