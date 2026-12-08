# 1. Introduction

This project proposes a **terminal-based download manager written in Java**. The application will run entirely in a terminal and will let a user queue, start, pause, resume, cancel, and monitor HTTP/HTTPS downloads from a single command-line interface. It is intended to demonstrate practical use of core Java: networking, file I/O, concurrency, exception handling, collections, streams, and a clean command-driven architecture.

The project is deliberately terminal-first. There is no GUI, no browser extension, and no dependency on an external download engine. The download logic will be implemented with the Java standard library so that the project remains portable and easy to run on any machine with a JDK.

# 2. Problem Statement

Browser download managers are convenient for a single file, but they are weak for managing many downloads. They often lack a persistent queue, resumable transfers, checksum verification, bandwidth control, meaningful failure recovery, and scriptable commands. Command-line tools such as `wget` and `curl` are powerful, but they are not interactive download managers: they do not provide a queue view, per-task pause/resume controls, or a unified progress dashboard.

The proposed application fills that gap with a small, focused terminal download manager that is easy to understand, extend, and test.

# 3. Objectives

- Build a working terminal application that downloads files over HTTP and HTTPS.
- Support a persistent download queue with start, pause, resume, cancel, and remove operations.
- Resume interrupted downloads using HTTP range requests whenever the server supports them.
- Download multiple files concurrently without creating an unbounded number of threads.
- Show live progress, speed, ETA, and status for every active download.
- Handle network, filesystem, and user errors with clear messages instead of crashes.
- Verify downloaded files with SHA-256 checksums.
- Persist download history and resume metadata between application runs.
- Demonstrate professional use of core Java APIs and clean object-oriented design.

# 4. Scope

## 4.1 In Scope

- HTTP and HTTPS downloads.
- Single-file downloads with optional resume.
- Multiple concurrent downloads with a configurable limit.
- Download queue and task state management.
- Pause, resume, cancel, retry, and remove operations.
- Progress bar with percentage, transferred bytes, total size, speed, and ETA.
- Server metadata handling: `Content-Length`, `Content-Type`, `Content-Disposition`, `Accept-Ranges`, `ETag`, and `Last-Modified`.
- Filename detection and sanitization.
- Checksum verification.
- Persistent history and resume state.
- Configurable download directory, concurrency, retry count, timeouts, and speed limit.
- Graceful shutdown and cleanup of partial files.
- Unit and integration tests.

## 4.2 Out of Scope

- GUI or web interface.
- BitTorrent, FTP, SFTP, or peer-to-peer protocols.
- Browser integration or extension support.
- DRM-protected content.
- Login-protected sites that require complex browser flows. Basic authentication and custom headers may be supported as an optional extension.
- Video/audio streaming or media playback.
- Automatic installation of external tools.

# 5. Proposed Features

## 5.1 Core Features

- `add <url>` adds a download to the queue.
- `list` shows all downloads with id, filename, size, progress, and state.
- `start <id|all>` starts a queued or paused download.
- `pause <id|all>` pauses an active download.
- `resume <id|all>` resumes a paused or interrupted download.
- `cancel <id|all>` cancels a download and optionally removes its partial file.
- `remove <id>` removes a completed or cancelled entry from the list.
- `status <id>` shows detailed information for one download.
- `history` shows completed and failed downloads.
- `config` shows or updates settings.
- `quit` shuts down the application cleanly.

## 5.2 Advanced Features

- Concurrent downloads with a configurable worker limit.
- Resume through HTTP `Range` requests.
- Retry with exponential backoff for transient failures.
- Checksum verification using SHA-256.
- Speed limiting with a token-bucket or semaphore-based limiter.
- Filename collision handling: `file.zip`, `file-1.zip`, `file-2.zip`.
- Atomic finalization: write to `.part`, then move to the final name.
- Resume metadata stored beside the partial file.
- Redirect handling and HTTP status classification.
- Disk-space check before starting a large download.
- Structured logs and a `--verbose` mode.
- Plain-text progress mode for terminals that do not support ANSI escape codes.

# 6. System Architecture

The application will follow a layered architecture:

```text
+--------------------------------------------------+
| Terminal UI / Command Parser                     |
+--------------------------------------------------+
| Download Manager / Queue / Scheduler             |
+--------------------------------------------------+
| Download Task / State Machine / Progress         |
+--------------------------------------------------+
| HTTP Client / Metadata / Range Support           |
+--------------------------------------------------+
| File Storage / Resume State / History            |
+--------------------------------------------------+
| Utilities / Checksum / Formatting / Validation   |
+--------------------------------------------------+
```

The terminal layer only parses commands and renders state. It does not perform network or file operations directly. The download manager owns the queue and workers. Each download task owns its own state and communicates progress through thread-safe counters and status objects.

# 7. Java Core Functionality

This section lists the Java APIs and language features the project should use, the features that are optional, and the approaches that should be avoided.

## 7.1 Core Java APIs to Use

| Area | Java API / Feature | How It Will Be Used |
|---|---|---|
| HTTP networking | `java.net.http.HttpClient`, `HttpRequest`, `HttpResponse` | Send GET requests, follow redirects, set timeouts, read status codes and headers. |
| Streaming response | `HttpResponse.BodyHandlers.ofInputStream()` | Read the response body in chunks instead of loading the whole file into memory. |
| URI handling | `java.net.URI`, `URLEncoder` | Validate and normalize user-supplied URLs. |
| File I/O | `java.nio.file.Path`, `Files`, `StandardOpenOption` | Create directories, open files, write bytes, move files atomically, delete partial files. |
| Random access | `java.nio.channels.FileChannel`, `RandomAccessFile` | Seek to the correct offset when resuming a partial download. |
| Buffered I/O | `BufferedInputStream`, `BufferedOutputStream` | Reduce the number of system calls during transfers. |
| Concurrency | `ExecutorService`, `Executors`, `Future`, `CompletableFuture` | Run downloads concurrently and manage their lifecycles. |
| Virtual threads | `Executors.newVirtualThreadPerTaskExecutor()` | Use lightweight threads for blocking network and file operations on modern JDKs. |
| Thread-safe state | `ConcurrentHashMap`, `AtomicLong`, `AtomicReference`, `volatile` | Track task state, byte counters, and progress without race conditions. |
| Queues and coordination | `BlockingQueue`, `Semaphore`, `CountDownLatch`, `ScheduledExecutorService` | Build the queue, limit concurrency, coordinate shutdown, and schedule retries. |
| Collections | `List`, `Map`, `Set`, `Deque`, `Optional` | Store tasks, history, configuration, and lookup results. |
| Streams | `java.util.stream` | Summarize history and produce reports. |
| Time | `java.time.Duration`, `Instant`, `LocalDateTime` | Measure elapsed time, speed, ETA, and timestamps. |
| Text formatting | `String.format`, `StringBuilder`, `java.text` | Render progress bars, byte sizes, speeds, and aligned tables. |
| Regular expressions | `java.util.regex.Pattern` | Validate URLs and sanitize filenames. |
| Hashing | `java.security.MessageDigest` | Compute SHA-256 checksums. |
| Compression | `java.util.zip.GZIPInputStream` | Optionally decode compressed responses. |
| Logging | `java.util.logging` | Record errors, retries, and lifecycle events without external dependencies. |
| Configuration | `java.util.Properties` or a small JSON reader | Store user settings in a simple, portable format. |
| Terminal input | `System.console()`, `Scanner`, `BufferedReader` | Read commands and arguments. |
| Terminal output | ANSI escape sequences, `System.out` | Draw progress bars, colors, and status lines. |
| Process control | `Runtime`, `ProcessHandle` | Optional: open the download folder or report JVM information. |
| Testing | JUnit 5 and `com.sun.net.httpserver.HttpServer` | Unit-test the download engine against a local test server. |

## 7.2 Java Language Features to Demonstrate

- **Interfaces and abstraction:** define a `DownloadClient` interface and a JDK-based implementation.
- **Enums:** model download states with an enum such as `QUEUED`, `CONNECTING`, `DOWNLOADING`, `PAUSED`, `COMPLETED`, `FAILED`, `CANCELLED`.
- **Records:** use records for immutable value objects such as `DownloadMetadata`, `DownloadProgress`, and `ChecksumResult`.
- **Sealed interfaces:** optionally model command results or task events with a sealed hierarchy.
- **Generics:** use typed collections and a generic result wrapper where appropriate.
- **Try-with-resources:** close streams, channels, scanners, and executors safely.
- **Custom exceptions:** represent domain failures such as invalid URLs, checksum mismatch, and unsupported resume.
- **Lambda expressions and method references:** use them with executors, listeners, and stream pipelines.
- **Optional:** avoid returning `null` for values that may be absent.
- **Pattern matching:** use modern `switch` and `instanceof` patterns where they improve clarity.
- **Modules:** optionally package the application as a JPMS module for a clean dependency boundary.

## 7.3 Optional Libraries

The core downloader should not depend on an external HTTP library, but the following libraries may be used for non-core concerns if allowed:

- **JUnit 5** for automated tests.
- **Maven** or **Gradle** for build and dependency management.
- **JLine 3** for advanced terminal input, history, and line editing.
- **Jackson** or **Gson** for JSON configuration and history.
- **SLF4J + Logback** for production-style logging.
- **Picocli** for a polished command-line parser.

If the project must remain dependency-free, the same features can be implemented with `Scanner`, `Properties`, `java.util.logging`, and a hand-written command parser.

## 7.4 What Not to Use

- **No GUI frameworks:** do not use Swing, JavaFX, or AWT. The application is terminal-based.
- **No external download engine:** do not shell out to `wget`, `curl`, `aria2`, or `yt-dlp` for the core download logic.
- **No browser automation:** do not use Selenium or Playwright.
- **No loading whole files into memory:** avoid `BodyHandlers.ofByteArray()` for large downloads; stream to disk.
- **No unbounded thread creation:** do not create one new thread per download without a limit.
- **No `Thread.stop()`:** use interruption, cancellation flags, and cooperative shutdown instead.
- **No busy-wait loops:** use blocking queues, locks, futures, or semaphores.
- **No legacy `java.io.File` for new code:** prefer `java.nio.file.Path` and `Files`.
- **No swallowed exceptions:** log or propagate every failure with context.
- **No hardcoded paths:** use configurable directories and `Path` operations.
- **No unsafe filenames:** never trust `Content-Disposition`; sanitize path separators and reserved characters.
- **No plain-text passwords:** if authentication is added, store secrets in environment variables or a protected store.
- **No assumption that `Content-Length` exists:** handle chunked responses and unknown sizes.
- **No blind resume:** check `Accept-Ranges` and validate the server's `206 Partial Content` response.
- **No `System.exit()` inside library code:** let `main` decide when to terminate.
- **No platform-specific shell commands** in the download path; keep the engine portable.

# 8. Module and Class Design

A suggested package structure:

```text
com.example.dlm
├── Main.java
├── cli
│   ├── CommandParser.java
│   ├── Command.java
│   ├── TerminalUI.java
│   └── ProgressRenderer.java
├── core
│   ├── DownloadManager.java
│   ├── DownloadTask.java
│   ├── DownloadQueue.java
│   ├── DownloadState.java
│   └── RetryPolicy.java
├── http
│   ├── DownloadClient.java
│   ├── JdkDownloadClient.java
│   ├── DownloadMetadata.java
│   └── RangeSupport.java
├── storage
│   ├── FileStore.java
│   ├── ResumeState.java
│   └── ChecksumVerifier.java
├── persistence
│   ├── ConfigRepository.java
│   └── HistoryRepository.java
├── util
│   ├── ByteFormatter.java
│   ├── FilenameSanitizer.java
│   └── UrlValidator.java
└── exception
    ├── DownloadException.java
    ├── InvalidUrlException.java
    ├── NetworkException.java
    ├── InsufficientSpaceException.java
    ├── ChecksumMismatchException.java
    └── ResumeNotSupportedException.java
```

Key classes:

- `DownloadManager`: owns the queue, worker pool, and lifecycle.
- `DownloadTask`: one download, including URL, target path, state, progress, and retry count.
- `DownloadQueue`: thread-safe queue of pending tasks.
- `DownloadClient`: abstraction over HTTP metadata and body streaming.
- `FileStore`: creates `.part` files, appends bytes, finalizes files, and manages resume metadata.
- `ProgressRenderer`: formats progress bars and status tables.
- `CommandParser`: converts terminal input into command objects.
- `ConfigRepository`: loads and saves user settings.
- `HistoryRepository`: records completed and failed downloads.

# 9. Concurrency and Download State Model

Each download moves through a small state machine:

```text
QUEUED -> CONNECTING -> DOWNLOADING -> COMPLETED
                    \-> PAUSED -> DOWNLOADING
                    \-> FAILED -> QUEUED (retry)
                    \-> CANCELLED
```

Design rules:

- A fixed-size worker pool or virtual-thread executor runs downloads.
- A `Semaphore` enforces the maximum number of active downloads.
- Each task has an atomic state and an atomic byte counter.
- Pause sets a cooperative flag and closes the response stream so the worker can stop promptly.
- Resume opens the existing `.part` file, reads the resume offset, and sends a `Range: bytes=<offset>-` request.
- Cancellation removes the task from the queue, interrupts its worker, and optionally deletes the partial file.
- Shutdown stops accepting new tasks, interrupts workers, waits for cleanup, and saves history.

# 10. Exception Handling and Reliability

Custom exceptions should carry context: URL, file path, HTTP status, and retry count.

Recommended handling:

- **Invalid URL:** reject before creating a task.
- **DNS/connect failure:** retry with exponential backoff.
- **HTTP 404/403:** fail permanently with a clear message.
- **HTTP 429/5xx:** retry after a delay, respecting `Retry-After` when present.
- **Disk full or permission denied:** fail immediately and keep the partial file for inspection.
- **Checksum mismatch:** mark the download as failed and optionally delete the corrupt file.
- **Resume not supported:** restart from zero after warning the user.
- **User cancellation:** transition to `CANCELLED`, not `FAILED`.
- **Unexpected runtime exception:** log the stack trace, mark the task failed, and keep the application alive.

Reliability rules:

- Always close streams and channels with try-with-resources.
- Write to `.part` and move to the final path only after a successful transfer and checksum.
- Flush and close the file before moving it.
- Validate the final file size when `Content-Length` is known.
- Keep resume metadata in a small sidecar file or a local database.
- Use timeouts for connect, request, and read operations.
- Never leave the terminal in a broken state after an error.

# 11. Terminal User Interface

The interface will be a command prompt with a live status area. Example session:

```text
dlm> add https://example.com/archive.zip
Added download #1: archive.zip (24.8 MB)

dlm> add https://example.com/video.mp4
Added download #2: video.mp4 (unknown size)

dlm> list
ID  FILE          SIZE      PROGRESS       SPEED      STATE
1   archive.zip   24.8 MB   [#####-----]  2.1 MB/s   DOWNLOADING
2   video.mp4     --        [##--------]  800 KB/s   DOWNLOADING

dlm> pause 1
Paused download #1

dlm> resume 1
Resumed download #1 from 12.4 MB

dlm> status 1
File:       archive.zip
URL:        https://example.com/archive.zip
State:      DOWNLOADING
Progress:   12.4 MB / 24.8 MB (50%)
Speed:      2.1 MB/s
ETA:        00:00:06
Target:     /home/user/Downloads/archive.zip
```

The renderer should support:

- ANSI colors and a plain-text mode.
- A fixed-width progress bar.
- Human-readable byte and speed formatting.
- A compact list view and a detailed status view.
- Non-blocking rendering so downloads continue while the user types.

# 12. Data Storage and Resume Format

Suggested layout:

```text
~/.local/share/jdm/
├── config.properties
├── history.tsv
└── downloads/
    ├── archive.zip.part
    ├── archive.zip.meta
    └── video.mp4.part
```

Resume metadata should include:

- Original URL.
- Final target path.
- Partial file path.
- Bytes already written.
- ETag or Last-Modified value.
- Expected total size, if known.
- Creation and update timestamps.

The application should validate that the server still represents the same resource before resuming. If the ETag or Last-Modified value has changed, the safe choice is to restart the download.

# 13. Testing Plan

- **Unit tests:** URL validation, filename sanitization, byte formatting, checksum calculation, retry policy, and state transitions.
- **Integration tests:** use the JDK's `com.sun.net.httpserver.HttpServer` to serve files, range requests, redirects, slow responses, and error status codes.
- **Resume tests:** interrupt a download, restart it, and verify the final bytes and checksum.
- **Concurrency tests:** start many downloads with a small worker limit and verify that the limit is respected.
- **Failure tests:** simulate timeouts, 404, 500, 429, disk errors, and checksum mismatches.
- **CLI tests:** feed command scripts into the parser and assert the resulting task state.
- **Manual tests:** run against real public files of different sizes and servers with and without range support.

# 14. Build, Tools, and Environment

- **Language:** Java 21 or newer. Java 27 is available in the current environment.
- **Build:** Maven or Gradle. A plain `javac` build is acceptable for a minimal version.
- **Testing:** JUnit 5.
- **Version control:** Git.
- **IDE/editor:** any Java-capable editor; the project itself is terminal-based.
- **Runtime:** Linux, macOS, or Windows with a JDK installed.
- **Distribution:** runnable JAR with a `Main-Class` manifest, or a native launcher script.

Suggested commands:

```bash
mvn clean package
java -jar target/terminal-download-manager.jar
```

# 15. Timeline

| Week | Work |
|---|---|
| 1 | Project setup, command parser, terminal loop, configuration model. |
| 2 | HTTP client, metadata extraction, streaming to `.part` files. |
| 3 | Queue, worker pool, concurrency limit, task state machine. |
| 4 | Pause/resume, range requests, retry policy, cancellation. |
| 5 | Progress rendering, history, checksum, filename handling. |
| 6 | Testing, error-case hardening, documentation, demo, final report. |

# 16. Deliverables

- Complete Java source code.
- Maven or Gradle build file.
- README with build, run, and usage instructions.
- Sample configuration file.
- Unit and integration tests.
- Demo script showing add, list, pause, resume, cancel, and completion.
- Final project report with architecture, screenshots, and test results.

# 17. Risks and Mitigation

| Risk | Mitigation |
|---|---|
| Servers that do not support range requests | Detect `Accept-Ranges`; restart from zero with a warning. |
| Unknown content length | Show an indeterminate progress bar and count transferred bytes. |
| Slow or unstable networks | Use timeouts, retries, and exponential backoff. |
| Disk full during download | Check free space before starting; fail cleanly and keep the partial file. |
| Too many concurrent downloads | Enforce a configurable worker limit with a semaphore. |
| Filename collisions | Generate unique names and never overwrite silently. |
| Corrupt downloads | Verify SHA-256 when a checksum is provided. |
| Terminal compatibility | Provide a plain-text mode without ANSI escape codes. |
| Scope creep | Keep the first version focused on HTTP/HTTPS and a small command set. |

# 18. Expected Outcome

The finished application will be a small but complete terminal download manager that demonstrates:

- Practical HTTP client usage with the Java standard library.
- Safe streaming and file handling with `java.nio.file`.
- Correct concurrent programming with executors, atomics, and queues.
- Robust exception handling and user-friendly error messages.
- A clean, testable architecture that can be extended with new protocols or a GUI later.

The project will be considered successful when a user can add multiple URLs, watch their progress, pause and resume them, recover from an interrupted transfer, verify the downloaded file, and shut down the application without losing state.

# 19. References

- Java SE API documentation: `java.net.http`, `java.nio.file`, `java.util.concurrent`, `java.security`.
- RFC 9110: HTTP Semantics.
- RFC 9111: HTTP Caching.
- RFC 7233: HTTP Range Requests.
- Java tutorial: Concurrency, File I/O, and Networking.
