package com.dynamictransport.dynamicone.domain.model

/** What the video shows from [atMillis] until the next step begins. */
data class HelpVideoStep(val atMillis: Long, val text: String)

/**
 * One "how to use the app" video (docs/35). The video is silent and recorded with the app in [language]; [steps]
 * explain it in the same language.
 */
data class HelpVideo(
    val id: String,
    val title: String,
    val summary: String?,
    /** Language of the recording, as the server named it; asked for again when the file is downloaded. */
    val language: String,
    val durationSeconds: Int?,
    val sizeBytes: Long?,
    /** Upper-case hex SHA-256 of the file: names the file on the phone and proves the download. */
    val sha256: String,
    val steps: List<HelpVideoStep>,
)

/** Where the file of a video stands on this phone. */
sealed interface HelpVideoFile {
    data object NotDownloaded : HelpVideoFile

    /** [fraction] 0..1, or null while the size is unknown. */
    data class Downloading(val fraction: Float?) : HelpVideoFile

    data class Ready(val path: String) : HelpVideoFile

    /** The last download did not finish; [reason] says why. */
    data class Failed(val reason: RefreshResult) : HelpVideoFile
}

data class HelpVideoEntry(val video: HelpVideo, val file: HelpVideoFile)
