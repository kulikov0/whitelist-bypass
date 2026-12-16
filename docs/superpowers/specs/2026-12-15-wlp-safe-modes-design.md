# WLP: safe-default режимы и статусы на ГУ

**Дата:** 2026-12-15  
**Статус:** implemented (режимы + activity/WAN/SoftAP/tun/share в UI; CC3Tool contract snapshot)  
**Репо:** `call-proxy-ios` worktree `android-wlp-car`, пакет `wlp.car`; контракт-снимки в `CC3Tool`

## Цель

Сток по умолчанию. Обход только после явного включения. На экране видно режим, активность и сетевые факты. SoftAP / `wifi_on` / airplane WLP не трогает.

## Режимы

| Режим | Pref | Поведение |
|---|---|---|
| Сток | `wlp_enabled=false` (default) | Нет оркестратора, нет tun0, BootReceiver молчит |
| Обход | `wlp_enabled=true` | Auto / Direct / Звонок как раньше |
| Share | `share_vpn_hotspot` (default false) | iptables SoftAP→tun только при живом Direct/WLP |

## Гварды

1. Не поднимать VPN, пока SoftAP активен и нет здорового WAN (cellular/ethernet VALIDATED). Иначе ADB по точке ГУ и сток LTE ломаются.
2. Share apply только если `direct.isUp()` / WLP up и pref on. Иначе clear.
3. Не писать `wifi_on`, SoftAP, airplane.

## UI статусы

Карточка:

- Заголовок режима (Штатная сеть / Direct / Звонок / Ждёт WAN / …)
- Активность: одна строка (ожидание / поднимает туннель / работает / стоп / share)
- Факты: WAN, SoftAP, tun, share

## CC3Tool

Снимок WAN-check дополняется: `wlp_enabled`, `activity`, `softap`, `share`, `wan_ok`. До/после «Починить + лог» сравнимы по этим полям.

## Вне скоупа

Полный редизайн ModeMachine. Интерактивный VK login. Смена CarPlay Magisk-модуля (отдельный трек).
