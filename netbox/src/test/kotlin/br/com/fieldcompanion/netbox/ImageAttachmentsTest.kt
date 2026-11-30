package br.com.fieldcompanion.netbox

import br.com.fieldcompanion.data.FieldError
import br.com.fieldcompanion.data.local.InMemoryLocalStore
import br.com.fieldcompanion.data.model.MAX_PHOTO_UPLOAD_BYTES
import br.com.fieldcompanion.data.model.PhotoAttachment
import br.com.fieldcompanion.data.model.PhotoAttachmentText
import br.com.fieldcompanion.data.model.PhotoObject
import br.com.fieldcompanion.data.model.PhotoTarget
import br.com.fieldcompanion.data.model.PhotoUploadRef
import br.com.fieldcompanion.data.model.PhotoUpload
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageAttachmentsTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var https: HttpsTestServer
    private lateinit var repo: NetBoxFieldRepository
    private val fake = FakeNetBox45()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val online = MutableStateFlow(true)
    private val device = PhotoTarget(PhotoObject.DEVICE, 100)
    private val rack = PhotoTarget(PhotoObject.RACK, 11)
    private val jpeg = FakeNetBox45.jpeg(1600, 900)
    private val reference = requireNotNull(PhotoUploadRef.parse("K3F9QX7P3R"))

    @Before fun start() {
        https = HttpsTestServer(temp.root)
        https.server.dispatcher = fake
        repo = NetBoxFieldRepository(https.client(TOKEN), InMemoryLocalStore(), scope, connection = online, pageSize = 1)
    }

    @After fun stop() {
        scope.cancel()
        https.shutdown()
    }

    @Test fun uploadsTheFourMultipartFieldsForDeviceAndRack() = runBlocking {
        for (target in listOf(device, rack)) {
            assertEquals(PhotoUpload.SENT, repo.uploadPhoto(target, jpeg, reference = reference))
            val request = fake.requests.last()
            assertEquals("POST", request.method)
            assertEquals(PATH, request.path)
            assertNull(request.requestUrl!!.query)
            assertEquals("Token $TOKEN", request.getHeader("Authorization"))
            assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data; boundary="))
            val body = request.body.clone().readString(Charsets.ISO_8859_1)
            val boundary = request.getHeader("Content-Type")!!.substringAfter("boundary=")
            val parts = body.split("--$boundary").drop(1).dropLast(1)
            assertEquals(4, parts.size)
            val form = parts.associate { part ->
                val name = part.substringAfter("name=\"").substringBefore('"')
                name to part.substringAfter("\r\n\r\n").removeSuffix("\r\n")
            }
            assertEquals(mapOf(
                "object_type" to target.type.netBoxType, "object_id" to target.id.toString(),
                "name" to "Field photo #K3F9QX7P3R", "image" to jpeg.toString(Charsets.ISO_8859_1),
            ), form)
            assertTrue("filename=\"photo.jpg\"" in parts.last())
            assertTrue("Content-Type: image/jpeg" in parts.last())
        }
    }

    @Test fun submitsSearchNameAndDescriptionInTheSameMultipart() = runBlocking {
        val text = PhotoAttachmentText("SW-TESTE-01 2026-11-28 18:45", "SW-TESTE-01\nLocal Prédio A")
        assertEquals(PhotoUpload.SENT, repo.uploadPhoto(device, jpeg, text, reference))
        val request = fake.requests.single()
        val body = request.body.clone().readUtf8()
        assertTrue("name=\"name\"\r\n" in body)
        assertTrue("\r\n\r\n${reference.attach(text).name}\r\n" in body)
        assertTrue("name=\"description\"\r\n" in body)
        assertTrue("\r\n\r\n${text.description}\r\n" in body)
    }

    @Test fun mapsPermissionSizeTimeoutAndRedirectWithoutReplay() = runBlocking {
        fun answer(response: () -> MockResponse) {
            fake.override = { if (it.method == "POST") response() else null }
        }
        answer { MockResponse().setResponseCode(403).setBody("remote response") }
        assertEquals(PhotoUpload.NO_PERMISSION, repo.uploadPhoto(device, jpeg))
        answer { MockResponse().setResponseCode(413).setBody("remote response") }
        assertEquals(PhotoUpload.TOO_LARGE, repo.uploadPhoto(device, jpeg))
        answer { MockResponse().setResponseCode(307).setHeader("Location", PATH) }
        assertEquals(PhotoUpload.FAILED, repo.uploadPhoto(device, jpeg))
        answer { MockResponse().setResponseCode(503).setHeader("Retry-After", "0") }
        assertEquals(PhotoUpload.FAILED, repo.uploadPhoto(device, jpeg))
        answer { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        // An unanswered POST stays uncertain when the list has no confirmed match.
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg))
        answer { MockResponse().setResponseCode(504) }
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg))
        assertEquals(6, fake.requests.count { it.method == "POST" })
        // One list check per unanswered upload, two pages each (pageSize = 1).
        assertEquals(4, fake.requests.count { it.method == "GET" })
    }

    @Test fun onlyANewAttachmentWithThisUploadsReferenceConfirmsIt() = runBlocking {
        val text = PhotoAttachmentText("SW-TESTE-01 2026-11-28 18:45", "SW-TESTE-01")
        val sentName = reference.attach(text).name
        fake.storedAttachments += fake.attachment(2, "dcim.device", 100, sentName, 1600, 900)
        assertEquals(listOf(1L, 2L), repo.photos(device).map { it.id })

        fake.override = {
            if (it.method == "POST") {
                fake.storedAttachments += fake.attachment(9, "dcim.device", 100, "${text.name} #0000000001", 1600, 900)
                MockResponse().setResponseCode(504)
            } else null
        }
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg, text, reference))

        fake.override = {
            if (it.method == "POST") {
                fake.storedAttachments += fake.attachment(10, "dcim.device", 100, sentName, 0, 0)
                MockResponse().setResponseCode(504)
            } else null
        }
        assertEquals(PhotoUpload.SENT, repo.uploadPhoto(device, jpeg, text, reference))
        assertTrue(fake.requests.filter { it.method == "POST" }.all { sentName in it.body.clone().readUtf8() })
    }

    @Test fun referenceAllowsConfirmationWithoutAPreviousListing() = runBlocking {
        val text = PhotoAttachmentText("Foto teste")
        fake.override = {
            if (it.method == "POST") {
                fake.storedAttachments += fake.attachment(9, "dcim.device", 100, reference.attach(text).name)
                MockResponse().setResponseCode(504)
            } else null
        }
        assertEquals(PhotoUpload.SENT, repo.uploadPhoto(device, jpeg, text, reference))
    }

    @Test fun anUnansweredUploadIsMaybeSentWhenTheListCannotBeRead() = runBlocking {
        fake.override = {
            if (it.method == "POST") MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            else MockResponse().setResponseCode(500)
        }
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg))
    }

    @Test fun retryFindsAnAlreadyStoredUploadBelowTheHighestListedIdWithoutPosting() = runBlocking {
        val text = PhotoAttachmentText()
        fake.override = {
            if (it.method == "POST") {
                fake.storedAttachments += fake.attachment(9, "dcim.device", 100, reference.attach(text).name)
                MockResponse().setResponseCode(504)
            } else MockResponse().setResponseCode(500)
        }
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg, text, reference))

        fake.storedAttachments += fake.attachment(12, "dcim.device", 100, "Foto de outro envio")
        fake.override = { null }
        assertEquals(12L, repo.photos(device).maxOf { it.id })
        val before = fake.requests.size
        assertEquals(PhotoUpload.SENT, repo.uploadPhoto(device, jpeg, text, reference, confirmBeforeSending = true))
        assertTrue(fake.requests.drop(before).all { it.method == "GET" })
        assertEquals(1, fake.requests.count { it.method == "POST" })
    }

    @Test fun retryPostsOnlyAfterASuccessfulListWithoutTheReference() = runBlocking {
        fake.override = { if (it.method == "POST") MockResponse().setResponseCode(504) else null }
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg, reference = reference))

        fake.override = { null }
        val before = fake.requests.size
        assertEquals(PhotoUpload.SENT, repo.uploadPhoto(device, jpeg, reference = reference, confirmBeforeSending = true))
        assertEquals(listOf("GET", "GET", "POST"), fake.requests.drop(before).map { it.method })
    }

    @Test fun retryReportsConfirmationUnavailableWithoutPostingWhenTheListFails() = runBlocking {
        fake.override = {
            if (it.method == "POST") MockResponse().setResponseCode(504)
            else MockResponse().setResponseCode(503)
        }
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg, reference = reference))
        val before = fake.requests.size
        assertEquals(
            PhotoUpload.CONFIRMATION_UNAVAILABLE,
            repo.uploadPhoto(device, jpeg, reference = reference, confirmBeforeSending = true),
        )
        assertEquals(listOf("GET"), fake.requests.drop(before).map { it.method })
        assertEquals(1, fake.requests.count { it.method == "POST" })
    }

    @Test fun retryReportsMaybeSentWhenTheCheckSucceedsAndTheNewPostIsUncertain() = runBlocking {
        fake.override = { if (it.method == "POST") MockResponse().setResponseCode(504) else null }
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg, reference = reference))

        val before = fake.requests.size
        assertEquals(PhotoUpload.MAYBE_SENT, repo.uploadPhoto(device, jpeg, reference = reference, confirmBeforeSending = true))
        assertEquals(listOf("GET", "GET", "POST", "GET", "GET"), fake.requests.drop(before).map { it.method })
    }

    @Test fun leavingTheScreenDoesNotCancelTheUpload() = runBlocking {
        fake.override = {
            if (it.method == "POST") {
                MockResponse().setResponseCode(201).setBody("{}").setHeadersDelay(600, TimeUnit.MILLISECONDS)
            } else null
        }
        val first = launch(Dispatchers.Default) { repo.uploadPhoto(device, jpeg) }
        withTimeout(2_000) { while (fake.requests.none { it.method == "POST" }) delay(10) }
        first.cancelAndJoin()
        // The first POST still holds the upload: it was not cancelled with its caller.
        assertEquals(PhotoUpload.BUSY, repo.uploadPhoto(device, jpeg))
        withTimeout(3_000) {
            while (repo.uploadPhoto(device, jpeg).also { if (it != PhotoUpload.BUSY) assertEquals(PhotoUpload.SENT, it) } == PhotoUpload.BUSY) {
                delay(50)
            }
        }
        assertEquals(2, fake.requests.count { it.method == "POST" })
    }

    @Test fun refusesUnapprovedTypesIdsPathsMethodsAndOversizeBeforeSending() = runBlocking {
        val client = https.client(TOKEN)
        val url = https.server.url(PATH)
        assertTrue(client.isAllowed("POST", url, "dcim.rack", 10))
        assertTrue(client.isAllowed("POST", url, "dcim.device", 100))
        assertFalse(client.isAllowed("POST", url))
        assertFalse(client.isAllowed("POST", url, "dcim.site", 100))
        assertFalse(client.isAllowed("POST", url, "dcim.device", 0))
        assertFalse(client.isAllowed("POST", url, "dcim.device", -1))
        assertFalse(client.isAllowed("POST", https.server.url("${PATH}?x=1"), "dcim.device", 100))
        assertFalse(client.isAllowed("POST", https.server.url("${PATH}1/"), "dcim.device", 100))
        assertFalse(client.isAllowed("PATCH", url, "dcim.device", 100))
        assertFalse(client.isAllowed("DELETE", url, "dcim.device", 100))
        assertEquals(PhotoUpload.FAILED, repo.uploadPhoto(device.copy(id = 0), jpeg))
        assertEquals(PhotoUpload.TOO_LARGE, repo.uploadPhoto(device, ByteArray(MAX_PHOTO_UPLOAD_BYTES + 1)))
        assertEquals(0, https.server.requestCount)
    }

    @Test fun listsByObjectAndReadsMediaWithTheSameAuthorization() = runBlocking {
        val photos = repo.photos(device)
        assertEquals(listOf(1L, 2L), photos.map { it.id })
        assertEquals(1200 to 600, photos[0].width to photos[0].height)
        assertEquals(listOf(3L), repo.photos(rack).map { it.id })
        val lists = fake.requests.map { it.requestUrl!! }
        assertEquals(listOf("0", "1", "0"), lists.map { it.queryParameter("offset") })
        assertEquals(listOf("dcim.device", "dcim.device", "dcim.rack"), lists.map { it.queryParameter("object_type") })
        assertEquals(listOf("100", "100", "11"), lists.map { it.queryParameter("object_id") })
        assertArrayEquals(FakeNetBox45.PNG, repo.photoImage(photos[0]))
        assertEquals("/media/photo-1.png", fake.requests.last().path)
        assertEquals("Token $TOKEN", fake.requests.last().getHeader("Authorization"))

        val n = https.server.requestCount
        assertTrue(runCatching { repo.photoImage(photos[0].copy(imageUrl = "https://other.example/photo.png")) }.exceptionOrNull() is FieldError.Server)
        online.value = false
        assertTrue(runCatching { repo.photos(device) }.exceptionOrNull() is FieldError.Offline)
        assertTrue(runCatching { repo.photoImage(photos[0]) }.exceptionOrNull() is FieldError.Offline)
        assertEquals(PhotoUpload.RETRYABLE, repo.uploadPhoto(device, jpeg))
        assertEquals(n, https.server.requestCount)
    }

    @Test fun boundsDeclaredMediaSizeAndStreamingBudget() = runBlocking {
        val photo = PhotoAttachment(1, "Foto 1", "/media/photo-1.png")
        fake.image = {
            MockResponse().setHeader("Content-Type", "image/png")
                .setHeader("Content-Length", 10 * 1024 * 1024 + 1)
        }
        assertEquals(FieldError.Server(), runCatching { repo.photoImage(photo) }.exceptionOrNull())

        val limited = NetBoxFieldRepository(
            https.client(TOKEN), InMemoryLocalStore(), scope, connection = online,
            readLimits = FetchLimits.READ.copy(maxBytes = 64),
        )
        fake.image = {
            MockResponse().setHeader("Content-Type", "image/png")
                .setChunkedBody(Buffer().write(ByteArray(65)), 16)
        }
        assertEquals(FieldError.Server(), runCatching { limited.photoImage(photo) }.exceptionOrNull())
    }

    @Test fun mediaTimeoutAlsoCoversTheBody() = runBlocking {
        val photo = PhotoAttachment(1, "Foto 1", "/media/photo-1.png")
        fake.image = {
            MockResponse().setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(FakeNetBox45.PNG)).setBodyDelay(4, TimeUnit.SECONDS)
        }
        assertEquals(FieldError.Offline, runCatching { repo.photoImage(photo) }.exceptionOrNull())
    }

    private companion object {
        const val PATH = "/api/extras/image-attachments/"
        const val TOKEN = "fake-token"
    }
}
