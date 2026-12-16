package wlp.car.ui

import wlp.car.config.ConfigSource
import wlp.car.orch.Mode

enum class StatusDot {
    GREEN,
    BLUE,
    GRAY,
    RED,
}

data class StatusCopy(
    val headline: String,
    val reason: String,
    val configLabel: String,
    val forceLabel: String,
    val errorLabel: String,
    val dot: StatusDot,
) {
    companion object {
        fun of(
            mode: Mode,
            source: ConfigSource,
            force: String,
            lastError: String,
        ): StatusCopy {
            val headline =
                when (mode) {
                    Mode.DIRECT -> "Direct"
                    Mode.WLP -> "Звонок ВК"
                    Mode.CONNECTING -> "Подключение"
                    Mode.OFFLINE -> "Нет сети"
                }
            val dot =
                when (mode) {
                    Mode.DIRECT -> StatusDot.GREEN
                    Mode.WLP -> StatusDot.BLUE
                    Mode.CONNECTING -> StatusDot.GRAY
                    Mode.OFFLINE -> StatusDot.RED
                }
            val configLabel =
                when (source) {
                    ConfigSource.HUB -> "хаб"
                    ConfigSource.CACHE -> "диск"
                    ConfigSource.BUNDLE -> "приложение"
                }
            val forceLabel =
                when (force) {
                    "direct" -> "Direct"
                    "wlp" -> "звонок"
                    else -> "авто"
                }
            val errorLabel = lastError.trim().ifEmpty { "ошибок нет" }
            val reason = reasonLine(mode, source, force, lastError)
            return StatusCopy(headline, reason, configLabel, forceLabel, errorLabel, dot)
        }

        private fun reasonLine(mode: Mode, source: ConfigSource, force: String, lastError: String): String {
            val err = lastError.trim()
            when {
                err.contains("vpn_permission", ignoreCase = true) -> return "Нужно разрешение VPN"
                err.contains("9005") || err.contains("нужна авторизация", ignoreCase = true) ->
                    return "Звонок ВК: нужна авторизация"
                mode == Mode.OFFLINE && err.contains("туннель", ignoreCase = true) ->
                    return "Туннель не поднялся"
            }
            val src =
                when (source) {
                    ConfigSource.HUB -> "Конфиг с хаба"
                    ConfigSource.CACHE -> "Конфиг с диска, хаб недоступен"
                    ConfigSource.BUNDLE -> "Конфиг из приложения, хаб недоступен"
                }
            val forced =
                when (force) {
                    "direct" -> ", принудительно Direct"
                    "wlp" -> ", принудительно звонок"
                    else -> ""
                }
            return src + forced
        }
    }
}
