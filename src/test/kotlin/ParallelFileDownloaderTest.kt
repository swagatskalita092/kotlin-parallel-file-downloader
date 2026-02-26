import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ParallelFileDownloaderTest {

    private lateinit var server: MockWebServer
    private lateinit var downloader: ParallelFileDownloader

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        downloader = ParallelFileDownloader(maxParallelChunks = 2)
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
        downloader.shutdown()
    }

    @Test
    fun `chunked download writes correct content`(@TempDir dir: File) {
        val body = "0123456789"
        val singleChunkDownloader = ParallelFileDownloader(maxParallelChunks = 1)
        server.enqueue(MockResponse().setBody("").setResponseCode(200).addHeader("Accept-Ranges", "bytes").addHeader("Content-Length", "10"))
        server.enqueue(MockResponse().setBody(body).setResponseCode(206).addHeader("Content-Range", "bytes 0-9/10"))
        val dest = File(dir, "out.bin")
        singleChunkDownloader.download(server.url("/file").toString(), dest)
        assertEquals(body, dest.readText())
        singleChunkDownloader.shutdown()
    }

    @Test
    fun `HEAD missing Accept-Ranges falls back to single GET`(@TempDir dir: File) {
        val body = "full-body"
        server.enqueue(MockResponse().setBody("").setResponseCode(200).addHeader("Content-Length", "9"))
        server.enqueue(MockResponse().setBody(body).setResponseCode(200))

        val dest = File(dir, "out.bin")
        downloader.download(server.url("/file").toString(), dest)

        assertEquals(body, dest.readText())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `HEAD missing Content-Length falls back to single GET`(@TempDir dir: File) {
        val body = "no-content-length"
        server.enqueue(MockResponse().setBody("").setResponseCode(200).addHeader("Accept-Ranges", "bytes"))
        server.enqueue(MockResponse().setBody(body).setResponseCode(200))

        val dest = File(dir, "out.bin")
        downloader.download(server.url("/file").toString(), dest)

        assertEquals(body, dest.readText())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `non-even chunk boundaries last chunk smaller`(@TempDir dir: File) {
        val body = "abcdefghij"
        val twoChunkDownloader = ParallelFileDownloader(maxParallelChunks = 2)
        server.enqueue(MockResponse().setBody("").setResponseCode(200).addHeader("Accept-Ranges", "bytes").addHeader("Content-Length", "10"))
        server.enqueue(MockResponse().setBody("abcde").setResponseCode(206).addHeader("Content-Range", "bytes 0-4/10"))
        server.enqueue(MockResponse().setBody("fghij").setResponseCode(206).addHeader("Content-Range", "bytes 5-9/10"))
        val dest = File(dir, "out.bin")
        twoChunkDownloader.download(server.url("/file").toString(), dest)
        assertEquals(body, dest.readText())
        assertEquals(10, dest.length())
        twoChunkDownloader.shutdown()
    }

    @Test
    fun `range chunk retry succeeds on second attempt`(@TempDir dir: File) {
        val body = "abcd"
        val singleChunkDownloader = ParallelFileDownloader(maxParallelChunks = 1)
        server.enqueue(MockResponse().setBody("").setResponseCode(200).addHeader("Accept-Ranges", "bytes").addHeader("Content-Length", "4"))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody(body).setResponseCode(206).addHeader("Content-Range", "bytes 0-3/4"))
        val dest = File(dir, "out.bin")
        singleChunkDownloader.download(server.url("/file").toString(), dest)
        assertEquals(body, dest.readText())
        singleChunkDownloader.shutdown()
    }

    @Test
    fun `HEAD failure throws with HTTP code`(@TempDir dir: File) {
        server.enqueue(MockResponse().setResponseCode(404))

        val dest = File(dir, "out.bin")
        val e = assertThrows(IllegalStateException::class.java) {
            downloader.download(server.url("/file").toString(), dest)
        }
        assertTrue(e.message!!.contains("404"))
    }
}
