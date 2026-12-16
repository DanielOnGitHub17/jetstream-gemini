package dev.jetstream.core.agent

enum class PlanStatus(val mark: String) {
    PENDING("○"), IN_PROGRESS("▸"), DONE("✓"), SKIPPED("–"), FAILED("✕");

    val wire: String get() = name.lowercase()

    companion object {
        fun of(wire: String): PlanStatus? = entries.firstOrNull { it.wire == wire }
    }
}

/** One goal or step of the checklist the model keeps with update_plan. */
data class PlanItem(val title: String, val status: PlanStatus) {
    override fun toString() = "${status.mark} $title"
}
