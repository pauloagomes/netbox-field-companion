package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.AesGcmPlanImageCipher
import br.com.fieldcompanion.data.local.DirectoryPlanImages
import br.com.fieldcompanion.data.local.PlanImageType
import javax.crypto.KeyGenerator
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.local.LocalStore
import br.com.fieldcompanion.data.local.SiteSnapshot
import br.com.fieldcompanion.data.model.DownloadEvent
import br.com.fieldcompanion.data.model.DownloadSpace
import br.com.fieldcompanion.data.model.PlanBackground
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Plan backgrounds downloaded with the site: same host only, PNG/JPEG/WebP only, size-limited. */
class PlanBackgroundDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var https: HttpsTestServer
    private val netbox = FakeNetBox45()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var imagesDir: File
    private var now = 1_000L
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val images by lazy { DirectoryPlanImages(imagesDir, AesGcmPlanImageCipher { key }) }

    @Before fun start() {
        https = HttpsTestServer(temp.newFolder("tls"))
        https.server.dispatcher = netbox
        imagesDir = File(temp.root, "plan-backgrounds")
    }

    @After fun stop() {
        scope.cancel()
        https.shutdown()
    }

    private suspend fun repo(
        store: LocalStore = InMemoryLocalStore(),
        maxImageBytes: Long = MAX,
        download: FetchLimits = FetchLimits.DOWNLOAD,
    ) = NetBoxFieldRepository(
        https.client(TOKEN), store, scope, connection = MutableStateFlow(true), clock = { now },
        planImages = images, maxImageBytes = maxImageBytes, downloadLimits = download,
    ).also { it.awaitReady() }

    private suspend fun NetBoxFieldRepository.download(siteId: Long): DownloadEvent {
        val event = scope.async(start = CoroutineStart.UNDISPATCHED) { downloadEvents.first { it.siteId == siteId } }
        runDownload(siteId)
        return withTimeout(5_000) { event.await() }
    }

    private fun imageRequests() = netbox.requests.filter { it.requestUrl!!.encodedPath.startsWith("/media/") }
    private fun files() = imagesDir.listFiles().orEmpty().map { it.name }

    @Test fun theReserveIsKeptWhileSavingBackgroundsAndTheEstimateCountsThem() = runBlocking {
        val inner = InMemoryLocalStore()
        repo(inner).download(1)
        val before = inner.site(1)!!
        val beforeFiles = files()
        // Plenty of space at the start; the phone fills up just as the background arrives.
        var free = 10L * 1024 * 1024 * 1024
        val filling = object : LocalStore by inner {
            override suspend fun freeBytes(): Long = free
        }
        val png = FakeNetBox45.PNG
        // What lands on disk is the encrypted file: header, nonce, image and GCM tag.
        val stored = AesGcmPlanImageCipher.sealedSize(png.size.toLong())
        assertTrue(stored > png.size)
        var leftAtImage = DownloadSpace.RESERVE_BYTES + stored - 1 // one byte short of the file + reserve
        netbox.image = {
            free = leftAtImage
            MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(png))
        }
        now = 2_000
        val r = repo(filling)
        val event = r.download(1) as DownloadEvent.NotEnoughSpace
        assertEquals(DownloadSpace.RESERVE_BYTES + stored, event.neededBytes)
        assertEquals(before, inner.site(1))          // the previous copy stays
        assertEquals(beforeFiles, files())           // and no new image was written
        // Exactly the encrypted size plus the reserve is enough.
        free = 10L * 1024 * 1024 * 1024
        leftAtImage = DownloadSpace.RESERVE_BYTES + stored
        now = 3_000
        assertTrue(r.download(1) is DownloadEvent.Completed)
        // The estimate includes a bound for the backgrounds: one plan × the largest accepted image.
        free = 10L * 1024 * 1024 * 1024
        val estimate = r.downloadEstimate(1)
        assertEquals(1, estimate.counts.floorPlans)
        val withoutBackgrounds = br.com.fieldcompanion.data.DownloadEstimates.estimate(1, estimate.counts, 100).estimatedBytes
        assertEquals(estimate.counts.floorPlans * MAX, estimate.estimatedBytes - withoutBackgrounds)
    }

    @Test fun savesThePngWithTheTokenAndDrawsItFromTheFile() = runBlocking {
        val store = InMemoryLocalStore()
        val r = repo(store)
        assertTrue(r.download(1) is DownloadEvent.Completed)
        val saved = store.site(1)!!
        val path = saved.backgroundFiles.getValue(50)
        assertEquals(PlanBackground.Image(path), saved.floorPlans.single().background)
        assertArrayEquals(FakeNetBox45.PNG, images.read(1, path))           // decrypted in memory
        assertTrue(!PlanImageType.PNG.matches(File(path).readBytes()))      // encrypted on disk
        assertTrue(File(path).canonicalPath.startsWith(imagesDir.canonicalPath))
        val request = imageRequests().single()
        assertEquals("Token $TOKEN", request.getHeader("Authorization"))
        assertTrue(request.getHeader("Accept")!!.contains("image/png"))
        assertEquals(PlanBackground.Image(path), r.floorPlans().single().background) // online, from the saved file
    }

    @Test fun anotherHostIsNeverContacted() = runBlocking {
        netbox.backgroundImage = "https://elsewhere.invalid/plan-50.png"
        val store = InMemoryLocalStore()
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertNull(store.site(1)!!.floorPlans.single().background) // the map draws its grid
        assertTrue(imageRequests().isEmpty())
        assertTrue(files().isEmpty())
        // Plain HTTP on the same host is refused too.
        netbox.backgroundImage = https.baseUrl.replace("https://", "http://") + "media/x.png"
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertTrue(imageRequests().isEmpty())
    }

    @Test fun oversizedImagesAreRefused() = runBlocking {
        val store = InMemoryLocalStore()
        val big = FakeNetBox45.PNG + ByteArray(MAX.toInt())
        netbox.image = { MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(big)) }
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertNull(store.site(1)!!.floorPlans.single().background)
        // Without Content-Length (chunked), the limit applies while reading.
        netbox.image = { MockResponse().setHeader("Content-Type", "image/png").setChunkedBody(Buffer().write(big), 256) }
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertNull(store.site(1)!!.floorPlans.single().background)
        assertTrue(files().isEmpty())
    }

    @Test fun onlyPngJpegAndWebpWithAMatchingSignature() = runBlocking {
        val store = InMemoryLocalStore()
        for (response in listOf(
            MockResponse().setHeader("Content-Type", "image/svg+xml").setBody("<svg xmlns='http://www.w3.org/2000/svg'/>"),
            MockResponse().setHeader("Content-Type", "text/html").setBody("<html>login</html>"),
            MockResponse().setHeader("Content-Type", "image/png").setBody("<html>not a png</html>"),
            MockResponse().setBody(Buffer().write(FakeNetBox45.PNG)).removeHeader("Content-Type"),
            MockResponse().setResponseCode(404),
        )) {
            netbox.image = { response }
            assertTrue(repo(store).download(1) is DownloadEvent.Completed)
            assertNull(store.site(1)!!.floorPlans.single().background)
        }
        assertTrue(files().isEmpty())
        val jpeg = FakeNetBox45.jpeg(800, 600)
        netbox.image = { MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(jpeg)) }
        repo(store).download(1)
        assertTrue(store.site(1)!!.backgroundFiles.getValue(50).endsWith(".jpg.enc"))
    }

    @Test fun rejectedTokenFailsTheDownloadAndKeepsThePreviousCopy() = runBlocking {
        val store = InMemoryLocalStore()
        repo(store).download(1)
        val before = store.site(1)
        now = 2_000
        netbox.image = { MockResponse().setResponseCode(401) }
        assertEquals(DownloadEvent.Failed(1, FieldError.Unauthorized), repo(store).download(1))
        assertEquals(before, store.site(1))
        assertTrue(File(before!!.backgroundFiles.getValue(50)).exists())
    }

    @Test fun aFailedSaveDeletesTheNewImages() = runBlocking {
        val inner = InMemoryLocalStore()
        repo(inner).download(1)
        val before = inner.site(1)!!
        val broken = inner.onCommit { _, _ -> throw IllegalStateException("disk full") }
        now = 2_000
        assertTrue(repo(broken).download(1) is DownloadEvent.Failed)
        assertEquals(before, inner.site(1))
        assertEquals(listOf(File(before.backgroundFiles.getValue(50)).name), files()) // only the old copy's file
    }

    @Test fun imagesShareTheDownloadBudget() = runBlocking {
        val store = InMemoryLocalStore()
        repo(store).download(1)
        val before = store.site(1)!!
        // Two plans with a 6 MB image each: each is under the 10 MB image limit, but together they
        // pass a 10 MB operation budget, so the download fails and keeps the previous copy.
        val plan = { id: Int -> """{"id": $id, "site": {"id": 1, "name": "HQ Test"}, "name": "Plan $id", "grid_width": 20,
            "grid_height": 10, "tile_size": 60, "background_image": "/media/netbox-map/plan-$id.png"}""" }
        netbox.override = { req ->
            // Lists only: the download's `?limit=1` count gets the fake's own (one-plan) answer.
            if (req.requestUrl!!.encodedPath == "/api/plugins/map/floorplans/" && req.requestUrl!!.queryParameter("limit") != "1") {
                MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("""{"count": 2, "next": null, "previous": null, "results": [${plan(50)}, ${plan(51)}]}""")
            } else null
        }
        val big = FakeNetBox45.PNG + ByteArray(6 * 1024 * 1024)
        netbox.image = { MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(big)) }
        now = 2_000
        val budget = FetchLimits.DOWNLOAD.copy(maxBytes = 10L * 1024 * 1024)
        val event = repo(store, maxImageBytes = 10L * 1024 * 1024, download = budget).download(1)
        assertEquals(DownloadEvent.Failed(1, FieldError.Server()), event)
        assertEquals(before, store.site(1))
        assertEquals(listOf(File(before.backgroundFiles.getValue(50)).name), files()) // the new image was removed
        // Image requests count too: with room for the JSON requests only, the download fails.
        netbox.image = { MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(FakeNetBox45.PNG)) }
        val requests = netbox.requests.size
        assertTrue(repo(store, maxImageBytes = 10L * 1024 * 1024).download(1) is DownloadEvent.Completed)
        val perDownload = netbox.requests.size - requests
        val images = 2
        assertEquals(DownloadEvent.Failed(1, FieldError.Server()),
            repo(store, download = FetchLimits.DOWNLOAD.copy(maxRequests = perDownload - images)).download(1))
    }

    /* ---------- security review 2 ---------- */

    @Test fun aHugeDeclaredBitmapIsNotSaved() = runBlocking {
        val store = InMemoryLocalStore()
        netbox.image = { MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(FakeNetBox45.png(10_000, 10_000))) }
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertNull(store.site(1)!!.floorPlans.single().background) // the grid is drawn instead
        assertTrue(files().isEmpty())
    }

    @Test fun aFailureAfterTheCommitKeepsTheReferencedFiles() = runBlocking {
        val inner = InMemoryLocalStore()
        val afterCommit = inner.onCommit { _, commit ->
            commit()
            throw IllegalStateException("failed while cleaning up after the commit")
        }
        assertTrue(repo(afterCommit).download(1) is DownloadEvent.Failed)
        val path = inner.site(1)!!.backgroundFiles.getValue(50)
        assertTrue(File(path).exists())                       // committed, so never deleted
        assertArrayEquals(FakeNetBox45.PNG, images.read(1, path))
        // Same when the download is cancelled right after the commit.
        val cancelling = inner.onCommit { _, commit ->
            commit()
            throw kotlinx.coroutines.CancellationException("left the screen")
        }
        now = 2_000
        runCatching { repo(cancelling).runDownload(1) }
        assertTrue(File(inner.site(1)!!.backgroundFiles.getValue(50)).exists())
    }

    @Test fun orphansAreReconciledAtStartAndBeforeEachDownload() = runBlocking {
        val store = InMemoryLocalStore()
        repo(store).download(1)
        val saved = store.site(1)!!.backgroundFiles.getValue(50)
        // A process killed mid-download leaves a half-written file and an image never committed.
        val part = File(imagesDir, "plan-1-50-dead.png.enc.part").apply { writeBytes(byteArrayOf(1, 2)) }
        val loose = images.save(1, 51, PlanImageType.PNG, FakeNetBox45.PNG)
        repo(store) // start-up
        withTimeout(2_000) { while (part.exists() || File(loose).exists()) kotlinx.coroutines.delay(10) }
        assertTrue(File(saved).exists())
        val again = images.save(1, 52, PlanImageType.PNG, FakeNetBox45.PNG)
        now = 2_000
        assertTrue(repo(store).download(1) is DownloadEvent.Completed)
        assertTrue(!File(again).exists())
        // The previous copy's image is unreferenced now (the in-memory store keeps files); the next
        // start-up removes it and keeps only what the saved copy uses.
        val current = File(store.site(1)!!.backgroundFiles.getValue(50)).name
        repo(store)
        withTimeout(2_000) { while (files() != listOf(current)) kotlinx.coroutines.delay(10) }
    }

    @Test fun theBudgetStopsAnImageMidBodyAndCountsRefusedBytes() = runBlocking {
        val client = https.client(TOKEN)
        val url = https.baseUrl + "media/netbox-map/plan-50.png"
        val big = FakeNetBox45.png(100, 100) + ByteArray(5_000)
        // No Content-Length: the read stops at the budget, mid-body, and fails the operation.
        netbox.image = { MockResponse().setHeader("Content-Type", "image/png").setChunkedBody(Buffer().write(big), 256) }
        val small = FetchBudget(FetchLimits.DOWNLOAD.copy(maxBytes = 1_000), clock = { 0L })
        assertTrue(runCatching { withContext(small) { client.getImage(url, maxBytes = 1_000_000) } }.exceptionOrNull() is BudgetExceeded)
        assertTrue(small.remainingBytes() == 0L)
        // Refused for its own size without Content-Length: the bytes read are still debited.
        val roomy = FetchBudget(FetchLimits.DOWNLOAD.copy(maxBytes = 100_000), clock = { 0L })
        val refused = withContext(roomy) { client.getImage(url, maxBytes = 2_000) }
        assertEquals(NetBoxClient.ImageFetch.Rejected(NetBoxClient.ImageRejection.TOO_LARGE), refused)
        assertEquals(100_000L - 2_001, roomy.remainingBytes())
    }

    @Test fun theDeadlineAlsoHoldsWhileTheBodyArrives() = runBlocking {
        val client = https.client(TOKEN)
        val url = https.baseUrl + "media/netbox-map/plan-50.png"
        // 600 bytes at 64 bytes every 100 ms: about one second, longer than the 300 ms left.
        netbox.image = {
            MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(FakeNetBox45.PNG + ByteArray(560)))
                .throttleBody(64, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        val budget = FetchBudget(FetchLimits.DOWNLOAD.copy(maxMillis = 300), clock = { 0L })
        val started = System.nanoTime()
        val error = runCatching { withContext(budget) { client.getImage(url, maxBytes = 1_000_000) } }.exceptionOrNull()
        assertTrue(error is BudgetExceeded)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_200) // stopped at the deadline, not the call timeout
    }

    @Test fun anUnavailableStoreStopsTheDownloadBeforeAnyImageIsWritten() = runBlocking {
        val inner = InMemoryLocalStore()
        var failNext = false
        val store = object : LocalStore by inner {
            override suspend fun backgroundFiles(): Set<String> {
                if (failNext) {
                    failNext = false // passing: the store could reopen before the commit
                    throw br.com.fieldcompanion.data.local.LocalStoreUnavailable(br.com.fieldcompanion.data.local.ImageCleanupPending())
                }
                return inner.backgroundFiles()
            }
        }
        val r = repo(store)
        failNext = true
        val event = r.download(1)
        assertTrue(event is DownloadEvent.Failed)
        assertTrue(imageRequests().isEmpty())   // stopped before fetching or writing any image
        assertTrue(files().isEmpty())
        assertNull(inner.site(1))
        assertTrue(r.download(1) is DownloadEvent.Completed) // the next try works once the store opens
    }

    private companion object {
        const val TOKEN = "fedcba9876543210fedcba9876543210fedcba98" // fictitious v1 token
        const val MAX = 1024L
    }
}
