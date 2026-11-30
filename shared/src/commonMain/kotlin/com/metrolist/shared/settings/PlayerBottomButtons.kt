package com.metrolist.shared.settings

enum class PlayerBottomButton(
    internal val id: String,
) {
    QUEUE("queue"),
    SLEEP_TIMER("sleepTimer"),
    SHUFFLE("shuffle"),
    LYRICS("lyrics"),
    REPEAT("repeat"),
    CAST("cast"),
    VIDEO("video"),
}

data class PlayerBottomButtons(
    val order: List<PlayerBottomButton>,
    val hidden: Set<PlayerBottomButton>,
) {
    val visibleOrder: List<PlayerBottomButton>
        get() = order.filterNot(hidden::contains)

    internal fun encode(): String =
        order.joinToString(",") { button ->
            if (button in hidden) "-${button.id}" else button.id
        }

    companion object {
        val Default = PlayerBottomButtons(PlayerBottomButton.entries, emptySet())

        internal fun decode(value: String): PlayerBottomButtons {
            val buttons = PlayerBottomButton.entries.associateBy(PlayerBottomButton::id)
            val order = mutableListOf<PlayerBottomButton>()
            val hidden = mutableSetOf<PlayerBottomButton>()
            for (entry in value.split(',')) {
                val button = buttons[entry.removePrefix("-")] ?: continue
                if (button in order) continue
                order.add(button)
                if (entry.startsWith('-')) hidden.add(button)
            }
            return PlayerBottomButtons((order + Default.order).distinct(), hidden)
        }
    }
}
