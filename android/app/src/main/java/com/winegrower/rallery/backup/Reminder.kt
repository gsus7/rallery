package com.winegrower.rallery.backup

private const val DAY = 86_400_000L
const val SNOOZE = 7 * DAY

/** What is worth a copy now: how many things, and a [mark] that changes with any of them. */
data class Worth(val count: Int, val mark: String)

/** What is known about earlier copies; times are 0 and the mark is null while there is nothing to tell. */
data class CopyHistory(
    val enabled: Boolean,
    /** When the last copy was saved. */
    val saved: Long,
    /** When there was first something to save, or when a copy was loaded. */
    val since: Long,
    val snoozedUntil: Long,
    /** The mark of what is in the last copy. */
    val mark: String?,
)

/** A month after the last copy, if anything has changed; a week after the beginning, if there was none yet. */
fun CopyHistory.isDue(worth: Worth, now: Long): Boolean {
    if (!enabled || worth.count == 0 || worth.mark == mark || now < snoozedUntil) return false
    val from = maxOf(saved, since)
    return from > 0 && now - from >= (if (saved == 0L && mark == null) 7 else 30) * DAY
}
