# JDM - Java Download Manager (simple edition)

A terminal download manager written in plain Java: queue HTTP/HTTPS downloads,
run a few at once, pause and resume them, cancel or remove them, and keep the
queue after a restart.

This branch is the **small, explainable** version of the project. It keeps the
features you actually use and removes the rest, so one person can read the whole
source and explain every class. The full version is on the `master` branch.

No external libraries. No Maven. No Gradle. Just the JDK.

---

## Requirements

| Requirement | Notes |
|---|---|
| JDK 21 or newer | `java -version` |
| A terminal | Single-key input; piped input falls back to line commands |

---

## Run

From this folder:

```bash
java Main.java
```

Optional JAR build: `bash scripts/build.sh` (creates `out/jdm.jar`).

### Options

| Option | Meaning |
|---|---|
| `--home=DIR` | State directory (default `~/.local/share/jdm`) |
| `--download-dir=DIR` | Where finished files are written |
| `--config=FILE` | Settings file (default `<home>/config.properties`) |
| `--script=FILE` | Run commands from a file |
| `--delay=MS` | Pause between scripted commands |
| `--help`, `--version` | Info |

---

## Keys

| Key | Action |
|---|---|
| `a` | Add a link (type the URL, press Enter, Esc cancels) |
| `j` / `k` or `↓` / `↑` | Move the selection |
| `Enter` | Start or resume the selected download |
| `p` | Pause |
| `x` | Cancel (keeps the partial file) |
| `d` | Remove the entry |
| `q` | Quit |

The screen is a plain list with one selected row (`>`), a one-line message and
a key legend. It refreshes every 250 ms while something is downloading.

If input is piped instead of coming from a terminal, JDM reads one command per
line instead.

---

## Commands

| Command | Description |
|---|---|
| `add <url> [--name FILE]` | Queue a download |
| `list` | Show all downloads |
| `start <id\|all>` / `resume <id\|all>` | Start or resume |
| `pause <id\|all>` | Pause |
| `cancel <id\|all> [--delete]` | Cancel; `--delete` also removes the `.part` |
| `remove <id>` | Remove an entry |
| `status <id>` | Details for one download |
| `help` / `clear` / `quit` | Help, clear screen, exit |

Blank lines and lines starting with `#` are ignored. Quoted names keep their
spaces: `add http://x/my file.bin --name "my file.bin"`.

---

## Settings

`~/.local/share/jdm/config.properties` (created with the defaults on first run):

| Key | Default | Meaning |
|---|---|---|
| `download-dir` | `~/Downloads/jdm` | Finished-file destination |
| `max-concurrent` | `2` | Simultaneous transfers (1-8) |
| `max-retries` | `2` | Retries for transient failures |
| `timeout-seconds` | `30` | Per-request timeout |

---

## How it works

```text
                 Command
                   ▲
Main ── TerminalUI ─┴─ CommandParser
  │          │
  │          ▼
  │     DownloadManager ──────► HttpDownloadClient ──► HTTP / HTTPS
  │          │
  │          ├──────────────► FileStore ──► name.part / name.meta / name
  │          └──────────────► DownloadTask + DownloadState
  │
  └──► Config ──► config.properties
```

The UI never opens a socket or a file. The manager never prints. The HTTP
client knows nothing about the queue. That separation is what makes each class
testable on its own.

### The life of one download

1. **add**: probe the URL for name and size, reserve a filename, create a
   `DownloadTask`, write its `.meta` sidecar, put it in the queue.
2. **start**: submit the task to a fixed thread pool of `max-concurrent` workers.
3. **run**: probe again, decide the resume offset, open the response (with
   `Range` + `If-Range` when resuming), stream bytes into `.part`, save progress
   to `.meta` about once a second.
4. **finish**: check the size, atomically move `.part` to the final name, delete
   `.meta`.
5. **pause / cancel**: set a flag and close the stream - the blocked `read()`
   wakes up, the worker unwinds cleanly and keeps the partial file.
6. **retry**: a retryable error moves the task to RETRYING, waits, and tries
   again (up to `max-retries`).
7. **shutdown / restart**: active tasks are paused and their sidecars saved.
   On the next start, `restore()` rebuilds the queue from the `.meta` files.

### Why `.part` + `.meta` + final name?

The final name is a promise: if it exists, the bytes are complete. Writing
straight to the final name would break that promise the first time a download
was interrupted.

The `.meta` sidecar stores the URL, byte offset, ETag / Last-Modified, expected
size and state. A resume is only allowed when the server still reports the same
resource; otherwise JDM starts over instead of silently merging two versions
of a file.

---

## Files

| File | Responsibility |
|---|---|
| `Main.java` | Options, config bootstrapping, wiring, shutdown hook |
| `TerminalUI.java` | Keyboard UI, drawing, command dispatch, line-mode fallback |
| `Command.java` / `CommandParser.java` | Parsed command + quote-aware tokenizer |
| `DownloadManager.java` | Queue, worker pool, resume decisions, retries, restore |
| `DownloadTask.java` / `DownloadState.java` | One download's state, counters and flags |
| `HttpDownloadClient.java` | The only HTTP code: probe, GET, Range, 206 checks |
| `FileStore.java` | `.part` / `.meta` / final file, transfer loop, resume record |
| `Config.java` | Settings and their properties file |
| `Util.java` | Byte formatting, URL validation, safe filenames |
| `DownloadException.java` | One domain exception with a retryable flag |
| `DemoServer.java` | Local HTTP server for the demo and tests |
| `TestRunner.java` | Offline checks (no JUnit needed) |
| `demo.sh`, `scripts/` | Scripted demo, optional JAR build, launcher |

---

## Tests and demo

```bash
java TestRunner.java    # 10 checks: units, HTTP, resume, manager, restart
bash demo.sh            # offline, scripted, no internet needed
bash scripts/build.sh   # optional: out/jdm.jar
```

The tests use the JDK's own `HttpServer` through `DemoServer`, so they need no
internet and no test framework.

---

## Course topics in this project

| Topic | Where it appears |
|---|---|
| Collections | `ConcurrentHashMap` of tasks, `List` snapshots, `Set` of reserved names |
| Exception handling | `DownloadException`, checked `IOException`, try/catch/finally, retryable errors |
| File I/O | `Path`/`Files`, `SeekableByteChannel`, atomic move, `Properties` sidecars |
| Multithreading | Fixed thread pool, worker threads, `volatile`, `AtomicLong`, blocking on the stream |
| String handling | Tokenizer, regex validation/sanitizing, `String.format` tables |
| Packages | Deliberately the default package so `java Main.java` runs with no build tool |

---

## What is different from the full version

Removed to keep this version small (all still available on `master`):

- bandwidth limiting (`RateLimiter`)
- persistent history (`HistoryRepository`)
- SHA-256 checksum verification
- runtime `config` command and theme
- virtual threads plus a `Semaphore` (replaced by a fixed thread pool)
- sealed command types and pattern matching (replaced by an enum + record)
- separate `DownloadClient`, `DownloadQueue`, `TaskView`, `SpeedTracker`,
  `RetryPolicy` classes and the exception subclasses
- the full test suite and documentation set

What remains is the complete user-facing tool: add, queue, concurrent downloads,
pause, resume, cancel, remove, status, resume across restarts, keyboard UI,
script mode, a demo server and offline tests.

---

## Limitations

- One connection per download (no segmented downloads).
- No authentication or proxy support.
- No BitTorrent, FTP or browser integration.
- `max-concurrent` takes effect at startup.
- Single-key input uses `stty`, so it is Unix-oriented; other terminals fall
  back to line mode.
