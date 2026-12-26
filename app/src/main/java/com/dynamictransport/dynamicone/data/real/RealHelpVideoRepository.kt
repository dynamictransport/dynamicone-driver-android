package com.dynamictransport.dynamicone.data.real

import androidx.appcompat.app.AppCompatDelegate
import com.dynamictransport.dynamicone.core.common.AppDirectories
import com.dynamictransport.dynamicone.core.common.IoDispatcher
import com.dynamictransport.dynamicone.core.network.HelpVideoDto
import com.dynamictransport.dynamicone.core.network.MobileApi
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.core.security.SessionPreferences
import com.dynamictransport.dynamicone.domain.model.HelpVideo
import com.dynamictransport.dynamicone.domain.model.HelpVideoEntry
import com.dynamictransport.dynamicone.domain.model.HelpVideoFile
import com.dynamictransport.dynamicone.domain.model.HelpVideoStep
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.domain.repository.HelpVideoRepository
import com.dynamictransport.dynamicone.domain.rules.HelpVideoRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.ResponseBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The language the app is shown in right now, as the code the help videos are asked for: the app's own language
 * (docs/30) first. The phone language counts only while the app has none of its own: on a phone set to English an app
 * shown in Turkish must not ask for English videos.
 */
open class AppLanguageTag @Inject constructor() {
    open fun current(): String {
        val own = AppCompatDelegate.getApplicationLocales().takeIf { !it.isEmpty }?.get(0)?.language
        return HelpVideoRules.requestLanguage(appLanguage = own, phoneLanguage = Locale.getDefault().language)
    }
}

/**
 * Help videos from the Mobile API (docs/35_HELP_VIDEOS.md). The last list is kept in a small file and every video
 * under its SHA-256, in app-private storage: what was downloaded once plays offline and is not downloaded again. A
 * file is kept only when its bytes hash to the value the list named. Files the list no longer names are removed after
 * a successful read. The videos show invented data only, so they stay on the phone when the session ends.
 */
@Singleton
class RealHelpVideoRepository @Inject constructor(
    private val api: MobileApi,
    private val tracker: ApiActivityTracker,
    private val sessionPreferences: SessionPreferences,
    private val directories: AppDirectories,
    private val language: AppLanguageTag,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) : HelpVideoRepository {

    private data class Listing(val userId: String, val videos: List<HelpVideo>)

    @Serializable
    private data class StoredListing(val userId: String, val items: List<HelpVideoDto>)

    private val listing = MutableStateFlow<Listing?>(null)

    /** SHA-256 of the files on the phone. */
    private val onPhone = MutableStateFlow<Set<String>>(emptySet())

    /** Running and failed downloads by SHA-256. */
    private val transfers = MutableStateFlow<Map<String, HelpVideoFile>>(emptyMap())

    private val loading = Mutex()
    private var loaded = false
    private val reading = Mutex()
    private val downloading = Mutex()

    private val directory: File get() = File(directories.filesDir, DIRECTORY)

    override fun observe(): Flow<List<HelpVideoEntry>> =
        combine(sessionPreferences.userIdChanges, listing, onPhone, transfers) { userId, current, files, moving ->
            current?.takeIf { userId != null && it.userId == userId }?.videos.orEmpty().map { video ->
                val state = when {
                    video.sha256 in files -> HelpVideoFile.Ready(file(video.sha256).path)
                    else -> moving[video.sha256] ?: HelpVideoFile.NotDownloaded
                }
                HelpVideoEntry(video, state)
            }
        }.onStart { load() }.distinctUntilChanged()

    override suspend fun refresh(): RefreshResult {
        val userId = sessionPreferences.userId() ?: return RefreshResult.SESSION_EXPIRED
        load()
        if (!reading.tryLock()) return RefreshResult.SUCCESS
        try {
            var answer: List<HelpVideoDto>? = null
            val result = driverRead(tracker) {
                answer = tracker.call { api.helpVideos(language.current()) }.items.orEmpty()
            }
            val items = answer
            // An answer that arrives after another account signed in belongs to nobody on screen.
            if (items != null && sessionPreferences.userId() == userId) {
                val videos = HelpVideoMapping.videos(items)
                listing.value = Listing(userId, videos)
                withContext(io) {
                    runCatching {
                        directory.mkdirs()
                        File(directory, LIST).writeText(json.encodeToString(StoredListing.serializer(), StoredListing(userId, items)))
                    }
                    val wanted = videos.map { it.sha256 }.toSet()
                    onPhone.value = stored().filter { sha -> sha in wanted || !file(sha).delete() }.toSet()
                }
            }
            return result
        } finally {
            reading.unlock()
        }
    }

    override suspend fun download(videoId: String) {
        load()
        val video = listing.value?.videos?.firstOrNull { it.id == videoId } ?: return
        val sha = video.sha256
        if (sha in onPhone.value) return
        downloading.withLock {
            if (sha in onPhone.value) return
            if (!HelpVideoRules.isDownloadable(video.sizeBytes)) {
                transfers.update { it + (sha to HelpVideoFile.Failed(RefreshResult.FAILED)) }
                return
            }
            transfers.update { it + (sha to HelpVideoFile.Downloading(null)) }
            val outcome = try {
                store(tracker.call { api.helpVideoContent(video.id, video.language) }, video)
            } catch (e: CancellationException) {
                transfers.update { it - sha }
                throw e
            } catch (e: RemoteException) {
                e.toRefreshResult()
            } catch (_: IOException) {
                RefreshResult.OFFLINE
            }
            if (outcome == RefreshResult.SUCCESS) {
                onPhone.update { it + sha }
                transfers.update { it - sha }
            } else {
                transfers.update { it + (sha to HelpVideoFile.Failed(outcome)) }
            }
        }
    }

    /** Shows what an earlier run left on the phone before the server answers. */
    private suspend fun load() = loading.withLock {
        if (loaded) return@withLock
        withContext(io) {
            onPhone.value = stored().toSet()
            val stored = try {
                File(directory, LIST).takeIf(File::isFile)?.readText()?.let { json.decodeFromString(StoredListing.serializer(), it) }
            } catch (_: IOException) {
                null
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
            if (stored != null && listing.value == null) listing.value = Listing(stored.userId, HelpVideoMapping.videos(stored.items))
        }
        loaded = true
    }

    /** Writes the body to a temporary file while hashing it; it becomes the video only when the hash is the named one. */
    private suspend fun store(body: ResponseBody, video: HelpVideo): RefreshResult = withContext(io) {
        val folder = directory.apply { mkdirs() }
        val part = File(folder, "${video.sha256}$PART")
        try {
            val expected = body.contentLength().takeIf { it > 0 } ?: video.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var shown = 0
            body.use { response ->
                response.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > HelpVideoRules.MAX_VIDEO_BYTES) return@withContext RefreshResult.FAILED
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            val percent = expected?.let { (total * 100 / it).toInt().coerceIn(0, 100) }
                            if (percent != null && percent != shown) {
                                shown = percent
                                transfers.update { it + (video.sha256 to HelpVideoFile.Downloading(percent / 100f)) }
                            }
                        }
                    }
                }
            }
            if (total == 0L || digest.digest().toHex() != video.sha256) return@withContext RefreshResult.FAILED
            val target = file(video.sha256)
            if (!part.renameTo(target)) part.copyTo(target, overwrite = true)
            RefreshResult.SUCCESS
        } finally {
            part.delete()
        }
    }

    private fun stored(): List<String> =
        directory.listFiles { file -> file.name.endsWith(MP4) && file.length() > 0 }.orEmpty().map { it.name.removeSuffix(MP4) }

    private fun file(sha256: String) = File(directory, "$sha256$MP4")

    private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }

    private companion object {
        const val DIRECTORY = "help_videos"
        const val LIST = "list.json"
        const val MP4 = ".mp4"
        const val PART = ".part"
        const val BUFFER_BYTES = 64 * 1024
        val json = Json { ignoreUnknownKeys = true }
    }
}

object HelpVideoMapping {

    /** Videos the app can show, in the server's order; an item without id, title or a usable SHA-256 is left out. */
    fun videos(items: List<HelpVideoDto>): List<HelpVideo> = items.mapNotNull(::video).distinctBy { it.id }

    fun video(dto: HelpVideoDto): HelpVideo? {
        val id = dto.id?.takeIf(String::isNotBlank) ?: return null
        val title = dto.title?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val sha256 = dto.sha256?.trim()?.takeIf(HelpVideoRules::isSha256)?.uppercase() ?: return null
        return HelpVideo(
            id = id,
            title = title,
            summary = dto.summary?.trim()?.takeIf(String::isNotEmpty),
            language = dto.language?.trim().orEmpty(),
            durationSeconds = dto.durationSeconds?.takeIf { it > 0 },
            sizeBytes = dto.sizeBytes?.takeIf { it > 0 },
            sha256 = sha256,
            steps = dto.steps.orEmpty().mapNotNull { step ->
                val text = step.text?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val at = step.atSeconds?.takeIf { it.isFinite() && it >= 0 } ?: return@mapNotNull null
                HelpVideoStep(atMillis = (at * 1000).toLong(), text = text)
            }.sortedBy { it.atMillis },
        )
    }
}
