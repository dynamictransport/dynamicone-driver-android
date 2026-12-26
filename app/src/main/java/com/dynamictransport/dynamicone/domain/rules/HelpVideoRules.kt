package com.dynamictransport.dynamicone.domain.rules

import com.dynamictransport.dynamicone.domain.model.HelpVideoStep

/** Which explanation belongs to which moment of a help video (docs/35). */
object HelpVideoRules {

    /** A video the app refuses to download: larger than anything a short screen recording needs. */
    const val MAX_VIDEO_BYTES = 80L * 1024 * 1024

    /** Index of the step shown at [positionMillis]: the last one that has begun; the first before any has. -1 without steps. */
    fun stepIndexAt(steps: List<HelpVideoStep>, positionMillis: Long): Int {
        if (steps.isEmpty()) return -1
        val index = steps.indexOfLast { it.atMillis <= positionMillis }
        return if (index < 0) 0 else index
    }

    /** Where the player jumps to for step [index]; null for an index the video does not have. */
    fun stepStartMillis(steps: List<HelpVideoStep>, index: Int): Long? = steps.getOrNull(index)?.atMillis

    /**
     * The language code the videos are asked for: the app's own language when it has one, otherwise the phone's;
     * English when neither is a plain language code.
     */
    fun requestLanguage(appLanguage: String?, phoneLanguage: String?): String =
        listOf(appLanguage, phoneLanguage).firstNotNullOfOrNull { code ->
            code?.trim()?.lowercase()?.takeIf { it.length in 2..3 && it.all { letter -> letter in 'a'..'z' } }
        } ?: "en"

    fun isSha256(value: String?): Boolean = value != null && value.length == 64 && value.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }

    /** May a file the server says is [sizeBytes] large be downloaded; an unknown size is checked while it arrives. */
    fun isDownloadable(sizeBytes: Long?): Boolean = sizeBytes == null || sizeBytes in 1..MAX_VIDEO_BYTES
}
