import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ParallelFileDownloader(
    private val maxParallelChunks: Int = 4,
    connectTimeoutSeconds: Long = 15,
    readTimeoutSeconds: Long = 30,
    writeTimeoutSeconds: Long = 30,
) : Closeable {

    private val client = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
        .build()

    private val executor = Executors.newFixedThreadPool(maxParallelChunks)

    fun download(url: String, destination: File) {
        destination.parentFile?.mkdirs()
            ?: throw IllegalArgumentException(
                "Invalid destination path: ${destination.absolutePath}"
            )

        val headRequest = Request.Builder()
            .url(url)
            .head()
            .build()
        client.newCall(headRequest).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "HEAD failed: HTTP ${response.code} ${response.message} for $url"
                )
            }
            val acceptRanges = response.header("Accept-Ranges")
                ?.contains("bytes", ignoreCase = true) == true
            val contentLength = response.header("Content-Length")?.toLongOrNull()

            when {
                !acceptRanges || contentLength == null || contentLength <= 0 ->
                    downloadSingleGet(url, destination)
                else ->
                    downloadChunked(url, destination, contentLength)
            }
        }
    }

    private fun downloadSingleGet(url: String, destination: File) {
        val request = Request.Builder()
            .url(url)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "GET failed: HTTP ${response.code} ${response.message} for $url"
                )
            }
            val body = response.body
                ?: throw IllegalStateException("GET returned empty body for $url")
            val temp = File(destination.absolutePath + ".tmp")
            try {
                body.byteStream().use { input ->
                    temp.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                try {
                    Files.move(
                        temp.toPath(),
                        destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: Exception) {
                    Files.move(
                        temp.toPath(),
                        destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
            } finally {
                if (temp.exists()) temp.delete()
            }
        }
    }

    private fun downloadChunked(
        url: String,
        destination: File,
        contentLength: Long
    ) {
        val chunkSize = (contentLength + maxParallelChunks - 1) / maxParallelChunks
        val ranges = mutableListOf<LongRange>()
        var start = 0L
        while (start < contentLength) {
            val end = (start + chunkSize - 1).coerceAtMost(contentLength - 1)
            ranges.add(start..end)
            start = end + 1
        }

        RandomAccessFile(destination, "rw").use { raf ->
            raf.setLength(contentLength)
            val channel = raf.channel
            val futures = ranges.map { range ->
                executor.submit {
                    downloadRange(url, range, channel)
                }
            }
            futures.forEach { it.get() }
        }
    }

    private fun downloadRange(
        url: String,
        range: LongRange,
        channel: FileChannel
    ) {
        val rangeHeader = "bytes=${range.first}-${range.last}"
        val request = Request.Builder()
            .url(url)
            .addHeader("Range", rangeHeader)
            .build()

        var lastException: Exception? = null
        for (attempt in 0..1) {
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful && response.code != 206) {
                        throw IllegalStateException(
                            "Range request failed: HTTP ${response.code} " +
                                "${response.message} for $url ($rangeHeader)"
                        )
                    }
                    val body = response.body
                        ?: throw IllegalStateException(
                            "Range response empty body for $url"
                        )
                    val bytes = body.bytes()
                    val expected = range.last - range.first + 1
                    if (bytes.size.toLong() != expected) {
                        throw IllegalStateException(
                            "Range size mismatch: expected $expected bytes, " +
                                "got ${bytes.size} for $rangeHeader"
                        )
                    }
                    channel.write(
                        java.nio.ByteBuffer.wrap(bytes),
                        range.first
                    )
                }
                return
            } catch (e: Exception) {
                lastException = e
            }
        }
        throw lastException
            ?: IllegalStateException("Range request failed for $rangeHeader")
    }

    override fun close() {
        executor.shutdown()
        executor.awaitTermination(30, TimeUnit.SECONDS)
    }

    fun shutdown() = close()
}
