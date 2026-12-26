package com.dynamictransport.dynamicone.testing

import com.dynamictransport.dynamicone.domain.model.HelpVideo
import com.dynamictransport.dynamicone.domain.model.HelpVideoEntry
import com.dynamictransport.dynamicone.domain.model.HelpVideoFile
import com.dynamictransport.dynamicone.domain.model.HelpVideoStep
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.repository.HelpVideoRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

fun helpVideo(
    id: String = "trip-flow",
    title: String = "Trip flow",
    steps: List<HelpVideoStep> = listOf(HelpVideoStep(0, "Open the trip"), HelpVideoStep(11_600, "Take the container photo"), HelpVideoStep(50_400, "Take the slip")),
    durationSeconds: Int? = 135,
) = HelpVideo(
    id = id,
    title = title,
    summary = "From the new trip to the last stop",
    language = "en",
    durationSeconds = durationSeconds,
    sizeBytes = 9_000_000,
    sha256 = id.hashCode().toString(16).uppercase().padStart(64, 'A'),
    steps = steps,
)

class FakeHelpVideoRepository : HelpVideoRepository {
    val entries = MutableStateFlow<List<HelpVideoEntry>>(emptyList())
    var refreshResult = RefreshResult.SUCCESS
    var reads = 0
    val downloads = mutableListOf<String>()

    /** What the server names on the next read; null leaves [entries] as they are. */
    var onRefresh: List<HelpVideoEntry>? = null

    /** State a download leaves the file in. */
    var downloadOutcome: (String) -> HelpVideoFile = { HelpVideoFile.Ready("/files/$it.mp4") }

    override fun observe(): Flow<List<HelpVideoEntry>> = entries

    override suspend fun refresh(): RefreshResult {
        reads++
        if (refreshResult == RefreshResult.SUCCESS) onRefresh?.let { entries.value = it }
        return refreshResult
    }

    override suspend fun download(videoId: String) {
        downloads += videoId
        entries.update { list -> list.map { if (it.video.id == videoId) it.copy(file = downloadOutcome(videoId)) else it } }
    }
}
