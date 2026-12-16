package wlp.car.orch

/**
 * What the orchestrator is doing right now. Shown in UI and dumps.
 */
enum class RuntimeActivity {
    OFF,
    WAITING_WAN,
    STARTING,
    DIRECT,
    WLP,
    STOPPING,
    ERROR,
}

data class RuntimeFacts(
    val activity: RuntimeActivity,
    val activityLabel: String,
    val wanLabel: String,
    val softApLabel: String,
    val tunLabel: String,
    val shareLabel: String,
)

object RuntimeLabels {
    fun activity(a: RuntimeActivity): String =
        when (a) {
            RuntimeActivity.OFF -> "выключен"
            RuntimeActivity.WAITING_WAN -> "ждёт WAN"
            RuntimeActivity.STARTING -> "поднимает туннель"
            RuntimeActivity.DIRECT -> "Direct работает"
            RuntimeActivity.WLP -> "звонок работает"
            RuntimeActivity.STOPPING -> "останавливается"
            RuntimeActivity.ERROR -> "ошибка"
        }

    fun fromMode(
        enabled: Boolean,
        waitingWan: Boolean,
        mode: Mode,
        lastError: String,
    ): RuntimeActivity {
        if (!enabled) return RuntimeActivity.OFF
        if (waitingWan) return RuntimeActivity.WAITING_WAN
        return when (mode) {
            Mode.CONNECTING -> RuntimeActivity.STARTING
            Mode.DIRECT -> RuntimeActivity.DIRECT
            Mode.WLP -> RuntimeActivity.WLP
            Mode.OFFLINE ->
                if (lastError.isNotBlank()) RuntimeActivity.ERROR else RuntimeActivity.WAITING_WAN
        }
    }
}
