package com.dynamictransport.dynamicone.core.network

import kotlinx.serialization.Serializable

/** `GET help/videos` (docs/35_HELP_VIDEOS.md): the "how to use the app" videos for the account, in one language. */
@Serializable
data class HelpVideoListDto(val items: List<HelpVideoDto>? = null)

@Serializable
data class HelpVideoDto(
    val id: String? = null,
    val title: String? = null,
    val summary: String? = null,
    /** Language of this recording and of its texts; sent back when the file is asked for. */
    val language: String? = null,
    val durationSeconds: Int? = null,
    val sizeBytes: Long? = null,
    val sha256: String? = null,
    val steps: List<HelpVideoStepDto>? = null,
)

@Serializable
data class HelpVideoStepDto(
    /** Second of the video at which this step begins; decimals allowed. */
    val atSeconds: Double? = null,
    val text: String? = null,
)
