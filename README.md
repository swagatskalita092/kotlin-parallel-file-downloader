# kotlin-parallel-file-downloader

A Kotlin JVM library that downloads files over HTTP in parallel using range requests, with an automatic fallback to a single GET when the server does not support ranges.

---

## What it does

- **HEAD first** — Sends a `HEAD` request to check `Accept-Ranges: bytes` and `Content-Length`.
- **Parallel chunks** — If the server supports ranges, the file is split into chunks; each chunk is fetched in parallel with `Range` headers and written at the correct offset using `FileChannel` (no extra locking).
- **Fallback** — If the server does not advertise ranges or has no `Content-Length`, a single `GET` is used and the response is written to a temp file, then moved to the final path (Windows-safe via `Files.move` with `ATOMIC_MOVE` / `REPLACE_EXISTING`).
- **Retry** — Each range request is retried once on failure.

---

## Project layout

```
kotlin-parallel-file-downloader/
├── build.gradle.kts          # Gradle build: Kotlin JVM, OkHttp, JUnit 5, MockWebServer
├── settings.gradle.kts      # Project name
├── README.md                # This file
├── .gitignore               # Ignores build/, .gradle/, .idea/, out/, bin/, *.tmp, etc.
├── gradlew / gradlew.bat    # Gradle wrapper scripts
├── gradle/
│   └── wrapper/            # Wrapper JAR and properties (JDK 17)
└── src/
    ├── main/kotlin/
    │   └── ParallelFileDownloader.kt   # Main implementation (download, close, chunking, fallback)
    └── test/kotlin/
        └── ParallelFileDownloaderTest.kt   # JUnit 5 tests with MockWebServer
```

### What each file is for

| File | Purpose |
|------|--------|
| **build.gradle.kts** | Declares Kotlin JVM plugin, OkHttp and Kotlin stdlib, JUnit 5 and MockWebServer for tests, JVM 17 toolchain, and `useJUnitPlatform()`. |
| **settings.gradle.kts** | Sets the root project name to `kotlin-parallel-file-downloader`. |
| **src/main/kotlin/ParallelFileDownloader.kt** | The only production class: implements `Closeable`, runs HEAD → chunked download or single GET, uses `Files.move` for the temp file, and retries each range once. Call `download(url, destination)` then `close()` (or use `use { }`). |
| **src/test/kotlin/ParallelFileDownloaderTest.kt** | Tests chunked download, fallback when HEAD has no Accept-Ranges or no Content-Length, non-even chunk boundaries, range retry, and HEAD failure with HTTP code. Uses a fresh `MockWebServer` per test. |

---

## How to run tests

**With Docker (recommended):**

```bash
docker run --rm -v "${PWD}:/home/gradle/project" -w /home/gradle/project gradle:8.7-jdk17 gradle clean test --no-daemon
```

**With a local Gradle (JDK 17+):**

```bash
./gradlew clean test
# or: gradle clean test
```

---

## How to use

Create a downloader, call `download`, then **close it** so the thread pool is shut down. Prefer `use { }` so `close()` is always called.

```kotlin
import java.io.File

val dest = File("downloaded.bin")
ParallelFileDownloader(maxParallelChunks = 4).use { downloader ->
    downloader.download("https://example.com/large.bin", dest)
}
```

Or manually:

```kotlin
val downloader = ParallelFileDownloader(maxParallelChunks = 4)
try {
    downloader.download("https://example.com/large.bin", File("downloaded.bin"))
} finally {
    downloader.close()
}
```

---

## Requirements

- **JDK 17+**
- **Kotlin** 2.0.x, **OkHttp** 4.12, **JUnit 5** (tests)
