# JDM — Java Download Manager

A **terminal download manager written in Java**, built from the project proposal in
`Project_Proposal.md`. It queues HTTP/HTTPS downloads, runs them concurrently,
supports pause/resume with HTTP Range requests, verifies SHA-256 checksums, and
keeps its state between runs. Unfinished downloads are restored to the list when
you reopen the app.

The interface is deliberately simple: a plain list of downloads, one selected row,
and a few single-key shortcuts. No spinners, no shimmer, no dashboard.

No external libraries. No Maven/Gradle. No `wget`/`curl`. Just the JDK, in one flat
folder with no packages.

---

## Requirements

| Requirement | Notes |
|---|---|
| JDK 21 or newer | Built and tested with OpenJDK 27 |
| A real terminal | Needed for single-key input; piping input falls back to line commands |

---

## Run

From this folder:

```bash
java Main.java
```

That's it — Java compiles the sources automatically. `scripts/run.sh` is just a
wrapper if you prefer it. Optional JAR build: `bash scripts/build.sh`.

### Options

| Option | Meaning |
|---|---|
| `--home=DIR` | State directory (default `~/.local/share/jdm`) |
| `--download-dir=DIR` | Where finished files are written |
| `--config=FILE` | Config file (default `<home>/config.properties`) |
| `--script=FILE` | Run commands from a file (demo / automation) |
| `--delay=MS` | Pause between scripted commands |
| `--help`, `--version` | Info |

---

## Keys

| Key | Action |
|---|---|
| `a` | Add a link — type a URL, press Enter (Esc cancels) |
| `j` / `↓` | Move selection down |
| `k` / `↑` | Move selection up |
| `g` / `G` | First / last download |
| `Enter` | Start or resume the selected download |
| `p` | Pause the selected download |
| `x` | Cancel the selected download (keeps the `.part` file) |
| `d` | Remove the selected entry |
| `?` | Show the key list again |
| `q` | Quit cleanly |

The screen looks like this:

```text
JDM - Java Download Manager

    ID  FILE                 SIZE      PROGRESS       SPEED      STATE
  > 1  archive.zip           24.8 MB   [#####---] 50% 2.1 MB/s   DOWNLOADING
    2  video.mp4             --        [--------]  0% 0 B/s      QUEUED

  Added #2: video.mp4 (unknown size)

  a add   enter start/resume   p pause   x cancel   d remove   j/k or up/down move   q quit
```

`>` marks the selected row. The last action or error is shown as a one-line message.
The list is refreshed automatically while downloads run.

If input is piped instead of coming from a terminal, the program falls back to a
simple line-based command prompt.

---

## Script commands

These are the same operations, available to scripts (and to the demo):

| Command | Description |
|---|---|
| `add <url> [--name FILE] [--checksum SHA256]` | Queue a download. |
| `list` | Show all downloads. |
| `start <id\|all>` / `resume <id\|all>` | Start or resume. |
| `pause <id\|all>` | Pause. |
| `cancel <id\|all> [--delete]` | Cancel; `--delete` also removes the partial file. |
| `remove <id>` | Remove an entry. |
| `status <id>` / `history [N]` | Details / recent events. |
| `config [key] [value]` | Show or change settings. |
| `help` / `clear` / `quit` | Help, clear, exit. |

Blank lines and `#` comments are ignored. Flags also accept `-n`, `-c`, `-d`.

---

## Configuration

Settings live at `~/.local/share/jdm/config.properties` (see
`config.properties.example`). Change them at runtime with `config <key> <value>`:

| Key | Default | Meaning |
|---|---|---|
| `download-dir` | `~/Downloads/jdm` | Finished-file destination |
| `max-concurrent` | `3` | Simultaneous transfers (1–32) |
| `max-retries` | `3` | Retries for transient failures |
| `timeout-seconds` | `30` | Per-request timeout |
| `speed-limit-kbps` | `0` | Global bandwidth cap; `0` = unlimited |
| `theme` | `aurora` | Reserved for future palettes |

`max-concurrent` is applied when the manager starts; other values take effect
immediately.

---

## Resume and integrity

* On startup, JDM scans the `.meta` sidecars and restores every unfinished download
  with its original id, state and byte offset — quitting does not lose your queue.
* Bytes are streamed into `file.bin.part` in 64 KB chunks — large files never enter memory.
* A `file.bin.meta` sidecar stores the URL, byte offset, ETag/Last-Modified,
  expected size, timestamps and optional checksum.
* Resume sends `Range: bytes=N-` plus `If-Range` with the saved validator. If the
  resource changed, or the server ignores the range, the download restarts from zero.
* For `206 Partial Content` the **Content-Range total** is authoritative.
* Only after a clean transfer (and optional SHA-256 check) is the `.part` atomically
  renamed to its final name. Filename collisions become `file-1.ext`, `file-2.ext`, ….

---

## Demo (works offline)

```bash
bash demo.sh
```

It starts a local HTTP server (slow endpoint, range support, redirect, 404, 500),
feeds real script commands into JDM, waits for the downloads to finish and shuts
down. No internet connection required; everything goes into a temporary folder.

---

## Tests

```bash
java TestRunner.java
```

22 checks pass: formatting, sanitisation, URL validation, range parsing, retry
backoff, SHA-256, command parsing, config/resume persistence, HTTP probing, full
download, range download, status classification, `.part` resume + checksum, full
manager lifecycle, restore-after-restart, resume after an offset mismatch,
remove-not-resurrected, unique name reservation, no-overwrite finalisation,
locale independence, and the concurrency limit. Integration tests use the JDK's
`HttpServer`, so they are offline and dependency-free.

---

## Project layout (flat, no packages)

```text
Main.java                  entry point (java Main.java)
TerminalUI.java            simple keyboard UI
Command.java / CommandParser.java
DownloadManager.java / DownloadTask.java / DownloadQueue.java
DownloadState.java / RetryPolicy.java / SpeedTracker.java / TaskView.java
DownloadClient.java / JdkDownloadClient.java / DownloadMetadata.java
DownloadRequest.java / DownloadResponse.java / RangeSupport.java
FileStore.java / ResumeState.java / ChecksumVerifier.java
TransferAbortedException.java
Config.java / ConfigRepository.java / HistoryEntry.java / HistoryRepository.java
ByteFormatter.java / FilenameSanitizer.java / UrlValidator.java / RateLimiter.java
DownloadException.java and the other domain exceptions
DemoServer.java / ExpectedChecksum.java / TestRunner.java
demo.sh                    offline scripted demo
scripts/build.sh           optional JAR build
scripts/run.sh             wrapper for java Main.java
config.properties.example
README.md / DOCUMENTATION.md / Project_Proposal.md
```

---

## Troubleshooting

| Symptom | Fix |
|---|---|
| Arrow keys print `^[[A` instead of moving | You are not in a real terminal; use a normal terminal emulator |
| Input is echoed twice | Restart the program; raw mode is restored on exit |
| Downloads land in `~/Downloads/jdm` | Set `config download-dir <path>` or `--download-dir=` |
| A server refuses resume | Expected: JDM restarts from zero |
| Unknown size shows `--` | The server omitted `Content-Length` (chunked transfer) |

---

## Limitations

Out of scope by design: GUI, BitTorrent/FTP/SFTP, browser integration, complex
login flows, media streaming, and external download engines. Basic authentication
and custom headers are left as future extensions.
