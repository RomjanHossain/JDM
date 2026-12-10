# JDM — Development Documentation

**What was built, and why.** Companion to `README.md` (usage) and
`Project_Proposal.md` (the original specification).

---

## 1. Goal

Turn the proposal into a working, testable terminal download manager. The first
iteration had a busy animated dashboard; that was **replaced with a deliberately
plain keyboard UI** after feedback. The engine underneath did not change: HTTP,
resume, concurrency, checksums and persistence are all still there.

Constraints from the proposal that shaped the work: no GUI, no external download
engine, no unbounded threads, stream to disk, safe filenames, resumable transfers,
layered architecture — and no Maven/Gradle on this machine (JDK 27 only), so a
plain `javac --release 21` build plus the `java Main.java` source launcher is used.

---

## 2. Proposal → implementation map

| Proposal section | What was implemented | Why |
|---|---|---|
| §5 Core features | `add`, `list`, `start`, `pause`, `resume`, `cancel`, `remove`, `status`, `history`, `config`, `quit` | Full command set; all also reachable from the keyboard UI |
| §5.2 Concurrency | Virtual-thread executor + `Semaphore(maxConcurrent)` | Cheap blocked threads with a hard cap |
| §5.2 Range resume | `Range` + `If-Range`, `Accept-Ranges` check, `206` validation, `.part` + `.meta` | Safe resume that cannot merge a changed resource |
| §5.2 Retry | `RetryPolicy` record: exponential backoff, jitter, cap | Transient failures recover without hammering the server |
| §5.2 Checksum | `ChecksumVerifier` with SHA-256 | Integrity check before the final rename |
| §5.2 Speed limit | Shared token-bucket `RateLimiter` | Global cap across workers |
| §5.2 Collision handling | `file.zip → file-1.zip → file-2.zip` | Never overwrite a user's file |
| §6 Layered architecture | UI → engine → HTTP/storage → config/history, all in one flat folder | UI performs no network or file I/O; engine is testable |
| §7 Java APIs | `HttpClient`, `BodyHandlers.ofInputStream()`, `Files`, buffered streams, `ExecutorService`, `Semaphore`, `ScheduledExecutorService`, `BlockingQueue`, atomics, `Properties`, `MessageDigest`, regex, `java.util.logging` | Matches the proposal's API checklist |
| §7.2 Language features | Sealed `Command`, records, enums, `Optional`, pattern-matching `switch`, lambdas, try-with-resources, custom exceptions | Demonstrates modern Java |
| §8 Class design | Class names from the proposal, flat default package | Simpler: `java Main.java` just works |
| §9 State machine | `QUEUED → CONNECTING → DOWNLOADING → COMPLETED` with `PAUSED`, `RETRYING`, `FAILED`, `CANCELLED` | Explicit lifecycle |
| §10 Reliability | Status classification, disk-space check, atomic move, timeouts, no swallowed exceptions | Predictable failure behaviour |
| §11 Terminal UI | Simple list UI: `a`/arrows/`j k`/Enter/`p`/`x`/`d`/`q`, one-line messages, automatic refresh, line-mode fallback | User asked for a simple UI, no "loading" animation |
| §12 Storage | `~/.local/share/jdm/{config.properties,history.tsv}` plus `.part`/`.meta` beside downloads | Portable, inspectable state |
| §13 Testing | `TestRunner`: unit + `HttpServer` integration + manager lifecycle + concurrency | 22/22 passing, offline |
| §14 Build | `javac --release 21` via `scripts/build.sh`; primary entry `java Main.java` | Maven unavailable; proposal allows plain `javac` |
| §16 Deliverables | Sources, scripts, JAR option, README, this report, sample config, tests, demo | All delivered |

Optional libraries (JLine, Jackson, Picocli, SLF4J, JUnit) were deliberately not
used: no dependency resolution is available here, and the proposal permits an
all-JDK implementation. Verification uses a small assertion runner instead of JUnit.

---

## 3. Architecture

```text
  keys / script commands                  TaskView snapshots
  ┌────────────────────────┐              ┌────────────────────┐
  │ TerminalUI             │─────────────▶│ list + one message │
  │ Command / CommandParser│              │ (clear + redraw)   │
  └───────────┬────────────┘              └────────────────────┘
              │
              ▼
  ┌───────────────────────────────────────────────────┐
  │ DownloadManager: queue, virtual-thread workers,   │
  │ Semaphore, retry scheduler                        │
  └──────┬───────────────────┬──────────────┬─────────┘
         ▼                   ▼              ▼
  ┌─────────────┐   ┌────────────────┐  ┌─────────────────┐
  │ JdkDownload │   │ FileStore      │  │ Config/History  │
  │ Client+Range│   │ .part/.meta    │  │ Properties/TSV  │
  └─────────────┘   └────────────────┘  └─────────────────┘
```

The UI never opens a socket, the HTTP client knows nothing about the UI, and the
file store knows nothing about threads. That is why the engine can be tested
directly without running the interface.

---

## 4. Key decisions (decision → reason → trade-off)

### 4.1 `java Main.java` as the primary entry
**Decision:** all classes live in the default package in one flat folder; the user
runs `java Main.java`. `scripts/build.sh` is optional.
**Why:** the request was for the project name to be simply **JDM** and to start with
that one command. Java's source launcher compiles sibling `.java` files from the
current directory, so no build step is needed.
**Trade-off:** one folder with ~35 files instead of a package tree; acceptable for
a small coursework project.

### 4.2 Simple keyboard UI instead of an animated dashboard
**Decision:** `TerminalUI` draws a plain list with a `>` marker, one message line
and a key legend. No spinner, shimmer, colour states or 7-row repaint region.
**Why:** the animated dashboard was noisy and looked broken in non-terminal
contexts. The user asked for `a` to add and `j/k`/arrows to traverse the list.
**Trade-off:** less visual flair; much clearer and predictable.

### 4.3 Single-key input
**Decision:** on a real terminal, `stty -echo -icanon min 1 time 0` (captured and
restored with `stty -g`) lets Java read one byte at a time. `ESC [ A/B` is parsed
as an arrow key. If raw mode is unavailable (piped input), fall back to reading
whole lines and running the same commands.
**Why:** the JDK has no public raw-terminal API; `stty` is the smallest portable
solution on this Linux environment, with no external Java library.
**Trade-off:** raw setup is Unix-specific; line mode keeps the program usable on
anything else. `Ctrl-C` still works because ISIG is left enabled.

### 4.4 Redraw on demand
**Decision:** `System.out.print("\033[H\033[2J")` clears and homes the cursor;
the whole screen is rewritten after each key and every 250 ms while downloads run.
**Why:** with no partially typed prompt to protect, a full redraw is simpler and
cannot drift out of sync with the screen.
**Trade-off:** a stream of screen clears in captured logs; irrelevant for a human
in a terminal.

### 4.5 Virtual threads + a semaphore
**Decision:** virtual-thread executor with a `Semaphore` acquired inside each worker.
**Why:** downloads spend most time blocked in socket/file reads; virtual threads
make that cheap, and the semaphore enforces `maxConcurrent` even for a huge queue.
**Trade-off:** the concurrency limit is fixed at manager construction.

### 4.6 Cooperative pause/cancel, never `Thread.stop()`
**Decision:** volatile pause/cancel/shutdown flags checked in the byte pump; the
active `InputStream` is closed to unblock `read()`. A checked
`TransferAbortedException(PAUSE|CANCEL|SHUTDOWN)` unwinds cleanly.
**Why:** killing a thread mid-write could corrupt the `.part` file.
**Trade-off:** cancellation latency is one read/flush cycle (stream close makes it
effectively immediate).

### 4.7 `.part` + sidecar `.meta` + atomic move
**Decision:** stream to `name.part`, save `name.meta` about once per second, and
only `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)` after success and checksum.
**Why:** a crash never leaves a half-written file with a final name; the sidecar
has enough context to decide whether a resume is safe. On startup
`restoreUnfinished()` reads those sidecars back into the queue — the first
version only wrote them, so quitting made every queued download disappear. The
sidecar now also stores the original id and state, so a restart keeps the same
numbers and shows paused downloads as paused.

### 4.8 Validate before resuming
**Decision:** require `Accept-Ranges: bytes`, compare validators via `If-Range` and
`RangeSupport.sameResource()`, require `206`, and verify the `Content-Range` start.
**Why:** merging bytes from two versions of a resource creates a corrupt file.
**Trade-off:** no validators ⇒ restart from zero rather than risk corruption.

### 4.9 Content-Range is authoritative for 206
**Decision:** for `206`, the total comes from `Content-Range`, not from
`offset + Content-Length`.
**Why:** during a resume, `Content-Length` is only the length of the remaining
slice. This was a **real bug found by running the demo** (see §8).

### 4.10 Retry and rate limiting
**Decision:** 408/425/429/5xx retryable, other 4xx permanent; backoff
`min(base × multiplier^(attempt-1), max)` with ±20 % jitter. One shared token
bucket enforces the global KB/s cap and sleeps outside its monitor.
**Why:** retrying 404 is pointless; a shared bucket prevents multiplying the
bandwidth by the number of workers.
**Trade-off:** `Retry-After` is not parsed yet; chunk granularity is 64 KB.

### 4.11 Sealed commands and pattern matching
**Decision:** `Command` is a sealed interface of nested records; the UI applies a
command with an exhaustive pattern-matching `switch`. The parser is a small
quote-aware tokenizer.
**Why:** compiler-checked handling of every command, no CLI library.
**Trade-off:** no bundled short options.

### 4.12 Safe filenames and persistence
**Decision:** strip directories and reserved characters, decode `filename*`,
cap length, add `-1`/`-2` on collisions. `Properties` for config/meta, TSV for
history.
**Why:** `Content-Disposition` is untrusted; simple formats need no dependency.

### 4.13 Local test server
**Decision:** `DemoServer.java` uses `com.sun.net.httpserver.HttpServer` to serve
deterministic bytes with HEAD, Range, redirect, 404, 500 and a throttled endpoint.
**Why:** HTTP behaviour, including byte-exact resume, is testable offline.

---

## 5. State machine

```text
 QUEUED ──start──▶ CONNECTING ──▶ DOWNLOADING ──▶ COMPLETED
                        │              │
                        │              ├─pause──▶ PAUSED ──resume──▶ (Range)
                        │              ├─cancel─▶ CANCELLED
                        │              └─shutdown▶ QUEUED
                        ▼
                      FAILED ──retries spent──▶ (start/retry)
 RETRYING: scheduler re-submits after backoff
```

---

## 6. Data written

| Path | Content |
|---|---|
| `~/.local/share/jdm/config.properties` | Settings (see `config.properties.example`) |
| `~/.local/share/jdm/history.tsv` | `id, url, file, state, bytes, total, time, detail` |
| `<download-dir>/name.part` | Bytes written so far |
| `<download-dir>/name.meta` | URL, offset, validators, size, checksum, timestamps |

All paths come from `Path.resolve()` and configurable directories.

---

## 7. Java feature checklist

| Feature | Where |
|---|---|
| `HttpClient`, `HttpRequest`, `BodyHandlers.ofInputStream()` | `JdkDownloadClient.java` |
| `URI`, URL validation | `UrlValidator.java` |
| `Path`, `Files`, `StandardOpenOption`, `ATOMIC_MOVE` | `FileStore.java` |
| Buffered streams, 64 KB chunks | `FileStore.java` |
| Executors, virtual threads, `Future`, `Semaphore`, scheduler, `BlockingQueue` | `DownloadManager.java`, `DownloadQueue.java` |
| `ConcurrentHashMap`, `Atomic*`, `volatile` | task/queue/manager |
| Lists, maps, `Optional`, streams | throughout |
| `Duration`, `Instant` | ETA, history, metadata |
| `String.format`, `StringBuilder`, regex | formatter, sanitizer, range parser |
| `MessageDigest`, `DigestInputStream` | `ChecksumVerifier.java` |
| `Properties`, `java.util.logging` | config, resume state, logs |
| Enums, records, sealed interfaces, pattern matching, try-with-resources, custom exceptions | throughout |

---

## 8. Verification and bugs found

```text
PASS  ByteFormatter, FilenameSanitizer, UrlValidator, RangeSupport,
      RetryPolicy, ChecksumVerifier, CommandParser, Locale independence,
      Config persistence, ResumeState round-trip, HTTP probe, HTTP full download,
      HTTP range download, HTTP error classification,
      FileStore resume + checksum, Manager end-to-end, Restart persistence,
      Resume offset mismatch, Remove persists, Name reservation,
      Finalize no overwrite, Concurrency limit

22 passed, 0 failed
```

The demo added three files from the local server, paused #1 at 70 %, resumed it,
and watched it continue to 100 %; all three finalised. After the UI rewrite the
keyboard path was exercised through a pseudo-terminal (`a` → URL → Enter adds a
row with `>` selected), and `java TestRunner.java` passed 22/22 including a
restart-persistence test.

| Symptom | Root cause | Fix |
|---|---|---|
| After resume: `Size mismatch: expected 892928, got 524288`, then a retry | `206 Content-Length` is the remaining slice; code used `offset + Content-Length` | Use `Content-Range` total (§4.9) |
| "content length for a HEAD request" warning | Demo server passed a length to `sendResponseHeaders` on HEAD | Set header manually, send `-1` for HEAD |
| Config test failed though both values printed `512000` | `Integer` vs `Long` in the assertion | Use `500L * 1024` |
| Animated UI looked broken / showed escape codes in pipes | Cursor-region repaint assumed a real terminal | Replaced with the simple clear-and-redraw keyboard UI plus line-mode fallback |
| Package tree and mandatory build step were unwanted | Over-engineered layout | Flattened to default package; `java Main.java` |
| Added downloads vanished after quitting and reopening | Queue existed only in memory; `.meta` files were written but never read | `restoreUnfinished()` rebuilds the queue from sidecars, preserving id, state and byte offset |

---

## 9. Risks and mitigations

| Risk | Mitigation |
|---|---|
| No range support | `Accept-Ranges` check; restart from zero |
| Unknown length | `-1` sentinel, `--` in the table |
| Slow/unstable network | Timeouts, classified retries, backoff with jitter |
| Disk full | Space check before transfer; partial kept |
| Too many workers | `Semaphore(maxConcurrent)` |
| Filename collisions | `uniqueName()` checks final, partial and meta paths |
| Corrupt downloads | SHA-256 before atomic finalisation |
| Terminal compatibility | Simple redraw; line-mode fallback when raw input is unavailable |
| Scope creep | HTTP/HTTPS only |

---

## 10. Limitations / future work

* `Retry-After` headers are not honoured.
* One stream per task (no multi-connection segmentation).
* Basic auth/custom headers are an extension point in `DownloadRequest`.
* Raw-key input uses `stty`, so single-key shortcuts are Unix-oriented; piped
  input still works through line commands.
* `max-concurrent` needs a restart to change.
* No JPMS module (optional in the proposal).

---

## 11. Demonstration

```bash
java TestRunner.java      # 22 checks
bash demo.sh              # offline, scripted, no internet
java Main.java            # interactive keyboard UI
```

In the UI: press `a`, paste a URL, Enter; press Enter again on the selected row
to start; `p` pauses, `j/k` or arrows move, `x` cancels, `d` removes, `q` quits.
Show `history.tsv` and a `.meta` file to demonstrate persistence.

---

## 12. File-by-file summary

| File | Responsibility |
|---|---|
| `Main.java` | Arguments, config bootstrap, manager/UI wiring, shutdown hook |
| `TerminalUI.java` | Keyboard UI, clear-and-redraw display, command dispatch, line-mode fallback |
| `Command.java` | Sealed command types and `id|all` targets |
| `CommandParser.java` | Quote-aware tokenizer and flags |
| `DownloadManager.java` | Scheduling, workers, retries, resume decisions, history |
| `DownloadTask.java` | Identity, atomic counters, cooperative flags |
| `DownloadQueue.java` | Ordered queue + id lookup |
| `DownloadState.java`, `RetryPolicy.java`, `SpeedTracker.java`, `TaskView.java` | State, backoff, speed, immutable snapshot |
| `DownloadClient.java`, `JdkDownloadClient.java` | HTTP abstraction + JDK implementation |
| `DownloadMetadata.java`, `DownloadRequest.java`, `DownloadResponse.java` | Value records |
| `RangeSupport.java` | Content-Range parsing, validator comparison |
| `FileStore.java` | `.part` writing, space checks, atomic finalisation, unique names |
| `ResumeState.java`, `ChecksumVerifier.java`, `TransferAbortedException.java` | Metadata, SHA-256, stop signal |
| `Config.java`, `ConfigRepository.java`, `HistoryEntry.java`, `HistoryRepository.java` | Settings and TSV history |
| `ByteFormatter.java`, `FilenameSanitizer.java`, `UrlValidator.java`, `RateLimiter.java` | Helpers |
| `DownloadException.java` + subclasses | Domain errors with URL/status context |
| `DemoServer.java`, `ExpectedChecksum.java`, `TestRunner.java`, `demo.sh` | Offline server, checksum helper, tests, scripted demo |
| `scripts/build.sh`, `scripts/run.sh` | Optional JAR build and launcher |
