package com.dynamictransport.dynamicone.data.real

import com.dynamictransport.dynamicone.domain.model.HelpVideoEntry
import com.dynamictransport.dynamicone.domain.model.HelpVideoFile
import com.dynamictransport.dynamicone.domain.model.RefreshResult
import com.dynamictransport.dynamicone.testing.RealApiHarness
import com.dynamictransport.dynamicone.testing.RoutingDispatcher.Companion.MOBILE_API
import com.dynamictransport.dynamicone.testing.jsonResponse
import com.dynamictransport.dynamicone.testing.problemResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Help videos (docs/35_HELP_VIDEOS.md) through the production HTTP stack: read in the app's language, downloaded once,
 * kept only when the bytes match the named SHA-256, and still there without a connection and after a restart.
 */
class HelpVideoRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var h: RealApiHarness
    private var appLanguage = "ru"
    private val language = object : AppLanguageTag() {
        override fun current() = appLanguage
    }
    private val listRequests = CopyOnWriteArrayList<String?>()
    private val contentRequests = CopyOnWriteArrayList<String>()

    @Volatile
    private var list: () -> MockResponse = { jsonResponse(listJson(item("trip-flow", SHA_A), item("login-home", SHA_B))) }

    @Volatile
    private var content: (String) -> MockResponse = { id -> video(if (id == "trip-flow") VIDEO_A else VIDEO_B) }

    @Before
    fun setUp() {
        h = RealApiHarness(folder, mobileAccount = true)
        h.signInOffice()
        h.routes.onRequest("GET", "$MOBILE_API/help/videos") { request ->
            listRequests += request.requestUrl?.queryParameter("language")
            list()
        }
        for (id in listOf("trip-flow", "login-home")) {
            h.routes.onRequest("GET", "$MOBILE_API/help/videos/$id/content") { request ->
                contentRequests += "$id?${request.requestUrl?.queryParameter("language")}"
                content(id)
            }
        }
    }

    @After
    fun tearDown() = h.close()

    private fun repository() = RealHelpVideoRepository(h.mobileApi, h.tracker, h.sessionPreferences, h.directories, language, Dispatchers.IO)

    private fun item(id: String, sha256: String, language: String = "ru") =
        """{"id":"$id","title":"Title $id","summary":"About $id","language":"$language","durationSeconds":135,"sizeBytes":${VIDEO_A.size},"sha256":"$sha256",
           "steps":[{"atSeconds":11.6,"text":"second"},{"atSeconds":0,"text":"first"},{"atSeconds":20,"text":"  "}]}"""

    private fun listJson(vararg items: String) = """{"items":[${items.joinToString(",")}]}"""

    private fun video(bytes: ByteArray) = MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(bytes))

    private fun entries(repository: RealHelpVideoRepository): List<HelpVideoEntry> = runBlocking { repository.observe().first() }

    private fun files(): List<String> = File(h.directories.filesDir, "help_videos").listFiles().orEmpty().map { it.name }.sorted()

    @Test
    fun `the list is asked for in the app language and mapped in the server's order`() = runBlocking {
        val repository = repository()

        assertEquals(RefreshResult.SUCCESS, repository.refresh())

        assertEquals(listOf<String?>("ru"), listRequests.toList())
        val videos = entries(repository)
        assertEquals(listOf("trip-flow", "login-home"), videos.map { it.video.id })
        val first = videos.first().video
        assertEquals("Title trip-flow", first.title)
        assertEquals("ru", first.language)
        assertEquals(SHA_A, first.sha256)
        // Steps are put in playing order; one without a text is dropped.
        assertEquals(listOf(0L to "first", 11_600L to "second"), first.steps.map { it.atMillis to it.text })
        assertTrue(videos.all { it.file == HelpVideoFile.NotDownloaded })
    }

    @Test
    fun `items the app could not show or check are left out`() = runBlocking {
        list = {
            jsonResponse(
                listJson(
                    item("trip-flow", SHA_A.lowercase()),
                    item("no-hash", "not-a-hash"),
                    """{"id":"","title":"x","sha256":"$SHA_B"}""",
                    """{"id":"no-title","sha256":"$SHA_B"}""",
                ),
            )
        }
        val repository = repository()
        repository.refresh()

        assertEquals(listOf("trip-flow" to SHA_A), entries(repository).map { it.video.id to it.video.sha256 })
    }

    @Test
    fun `a backend without the endpoint means no videos, not an error screen full of them`() = runBlocking {
        list = { problemResponse(404, "not_found") }
        val repository = repository()

        assertEquals(RefreshResult.NOT_SUPPORTED, repository.refresh())
        assertTrue(entries(repository).isEmpty())
    }

    @Test
    fun `a video is downloaded once, in the language its item named, and kept under its hash`() = runBlocking {
        val repository = repository()
        repository.refresh()

        repository.download("trip-flow")
        repository.download("trip-flow")

        assertEquals(listOf("trip-flow?ru"), contentRequests.toList())
        val file = entries(repository).first { it.video.id == "trip-flow" }.file as HelpVideoFile.Ready
        assertArrayEquals(VIDEO_A, File(file.path).readBytes())
        assertTrue(entries(repository).first { it.video.id == "login-home" }.file == HelpVideoFile.NotDownloaded)
    }

    @Test
    fun `bytes that do not hash to the named value are not kept`() = runBlocking {
        content = { video(VIDEO_B) }
        val repository = repository()
        repository.refresh()

        repository.download("trip-flow")

        assertEquals(HelpVideoFile.Failed(RefreshResult.FAILED), entries(repository).first().file)
        assertFalse(files().any { it.endsWith(".mp4") || it.endsWith(".part") })
    }

    @Test
    fun `a failed download says why and can be tried again`() = runBlocking {
        content = { problemResponse(503, "service_unavailable") }
        val repository = repository()
        repository.refresh()

        repository.download("trip-flow")
        assertEquals(HelpVideoFile.Failed(RefreshResult.SERVICE_UNAVAILABLE), entries(repository).first().file)

        content = { video(VIDEO_A) }
        repository.download("trip-flow")
        assertTrue(entries(repository).first().file is HelpVideoFile.Ready)
    }

    @Test
    fun `a file the server calls too large is never requested`() = runBlocking {
        list = { jsonResponse(listJson(item("trip-flow", SHA_A).replace("\"sizeBytes\":${VIDEO_A.size}", "\"sizeBytes\":90000000"))) }
        val repository = repository()
        repository.refresh()

        repository.download("trip-flow")

        assertTrue(contentRequests.isEmpty())
        assertEquals(HelpVideoFile.Failed(RefreshResult.FAILED), entries(repository).first().file)
    }

    @Test
    fun `after a restart without a connection the list and the downloaded video are still there`() = runBlocking {
        repository().apply {
            refresh()
            download("trip-flow")
        }
        list = { problemResponse(503, "service_unavailable") }

        val restarted = repository()
        assertEquals(RefreshResult.SERVICE_UNAVAILABLE, restarted.refresh())

        val videos = entries(restarted)
        assertEquals(listOf("trip-flow", "login-home"), videos.map { it.video.id })
        assertTrue(videos[0].file is HelpVideoFile.Ready)
        assertEquals(HelpVideoFile.NotDownloaded, videos[1].file)
    }

    @Test
    fun `a video the list no longer names is removed from the phone`() = runBlocking {
        val repository = repository()
        repository.refresh()
        repository.download("trip-flow")
        repository.download("login-home")
        assertEquals(listOf("$SHA_A.mp4", "$SHA_B.mp4", "list.json").sorted(), files())

        list = { jsonResponse(listJson(item("login-home", SHA_B))) }
        repository.refresh()

        assertEquals(listOf("$SHA_B.mp4", "list.json").sorted(), files())
        assertEquals(listOf("login-home"), entries(repository).map { it.video.id })
    }

    @Test
    fun `the list kept for one account is not shown to another`() = runBlocking {
        val repository = repository()
        repository.refresh()
        assertEquals(2, entries(repository).size)

        h.signInOffice(userId = "user-10")

        assertTrue(entries(repository).isEmpty())
    }

    @Test
    fun `changing the app language asks for the recordings in the new language`() = runBlocking {
        val repository = repository()
        repository.refresh()
        appLanguage = "tr"
        list = { jsonResponse(listJson(item("trip-flow", SHA_B, language = "tr"))) }

        repository.refresh()

        assertEquals(listOf<String?>("ru", "tr"), listRequests.toList())
        assertEquals("tr", entries(repository).single().video.language)
    }

    private companion object {
        val VIDEO_A = ByteArray(200_000) { (it % 251).toByte() }
        val VIDEO_B = ByteArray(1_000) { (it % 7).toByte() }
        val SHA_A = sha256(VIDEO_A)
        val SHA_B = sha256(VIDEO_B)

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }
    }
}
