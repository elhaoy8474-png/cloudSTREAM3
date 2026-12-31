package com.kodastream.app.downloads

import java.io.File

/**
 * Where a transfer's bytes go, and from which byte it may resume.
 *
 * Deciding this is the whole of the seek-ahead rule, and it is pure so it can be tested
 * without a phone: stage in private storage when the device can hold the file twice for the
 * moment the copy runs, otherwise write straight to his folder exactly as before. The
 * resume point always comes from the file the bytes are really in, never from a saved
 * number, so a torn tail is cut back instead of being spliced over.
 */
internal object StagePlanner {

    /** True when this transfer should assemble its file in private storage first. */
    data class Plan(
        val staged: Boolean,
        /** Byte the transfer starts at. */
        val startOffset: Long,
        /** Cut the target back to this before writing, 0 when nothing is cut. */
        val truncateTo: Long,
        /** Why it is not staged, for the log and the card. Null when it is. */
        val refusal: String?,
    )

    /**
     * [free] is what the data partition has now, [remaining] what this transfer still needs
     * when the size is known (0 when the host stated none), [stagedLength] the part file's
     * real size, [recordedBytes] the number the last run saved, [directLength] the size of
     * the file in his folder when that is what we would write to.
     */
    fun plan(
        free: Long,
        remaining: Long,
        stagedLength: Long,
        recordedBytes: Long,
        directLength: Long,
    ): Plan {
        val refusal = StageBudget.refusal(free, remaining)
        if (refusal != null) {
            // Not enough room to hold the file twice: write to the folder as before.
            // The durable byte still decides the resume, and a target longer than it is cut.
            val start = recordedBytes.coerceAtMost(directLength).coerceAtLeast(0L)
            return Plan(
                staged = false,
                startOffset = start,
                truncateTo = if (directLength > start) start else 0L,
                refusal = refusal,
            )
        }
        // Staged: the part file is the only truth. A saved number larger than the file is
        // ignored (the bytes are not there), and a file longer than the saved number is cut
        // back, because the tail past it was never confirmed.
        val start = if (stagedLength <= 0L) {
            0L
        } else {
            recordedBytes.coerceAtMost(stagedLength).coerceAtLeast(0L)
        }
        return Plan(
            staged = true,
            startOffset = start,
            truncateTo = if (stagedLength > start) start else 0L,
            refusal = null,
        )
    }

    /**
     * The resume point for a transfer that always assembles in private storage, which is
     * what every path does now: there is no partial file in his folder to fall back to.
     * The part file is the only truth, so a saved number larger than the file is ignored
     * and a file longer than the saved number is cut back to it.
     */
    fun staged(stagedLength: Long, recordedBytes: Long): Plan {
        val start = if (stagedLength <= 0L) 0L else recordedBytes.coerceIn(0L, stagedLength)
        return Plan(
            staged = true,
            startOffset = start,
            truncateTo = if (stagedLength > start) start else 0L,
            refusal = null,
        )
    }

    /** The target a plan names, created but not opened. */
    fun target(plan: Plan, stagedFile: File, saf: () -> TransferTarget): TransferTarget =
        if (plan.staged) StagedTarget(stagedFile) else saf()
}
