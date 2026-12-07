# Marker

Marker is a small markdown viewer for macOS, written in Kotlin Multiplatform with Compose Multiplatform
(JVM desktop target) and packaged as a regular `.app` / `.dmg`.

## Features

- Open files with **File > Open...** (Cmd+O), by dropping a file on the window, as a command-line argument,
  or from Finder (the app registers for `.md` / `.markdown`, so "Open With" and double-click work).
- GitHub-flavoured markdown: headings, paragraphs, emphasis, strong, strikethrough, inline code, fenced and
  indented code blocks (monospace, horizontally scrollable), block quotes, nested ordered/unordered lists,
  task lists, tables (with column alignment), horizontal rules, links, autolinks, images, hard line breaks,
  footnote references (shown as superscript text), `#anchor` links to headings (GitHub-style slugs, scrolls to the
  heading). HTML comments are dropped.
- Selectable text. Hovering a link shows its real target in a status line at the bottom of the window.
- Live reload: the file is watched and re-rendered when it changes on disk (after a short, 150 ms settling
  delay; a newer change cancels a reload that is still running). The scroll position is kept across
  reloads (and restored when you come back with Back); a file that briefly disappears while an editor saves it
  atomically is retried once before an error is shown. Local images are refreshed when they change on disk too.
- Relative links to other `.md` files open in the viewer (File > Back, Cmd+[, returns); `other.md#heading` also
  scrolls to that heading once the file has loaded.
- Several files opened at once from Finder or on the command line each get their own window (cascaded); opening
  a file that is already open brings its window to the front instead of opening a duplicate. Closing the last
  window quits the app.
- Light/dark theme and title bar follow the system (Material 3).
- Zoom text: Cmd+= (also Cmd+Shift+=, i.e. Cmd+Plus) / Cmd+- / Cmd+0.
- Documents are parsed off the UI thread with a loading indicator; parsing can be cancelled (switching files or
  closing stops it) and is abandoned with an error after 10 s plus 2 s per MB of text (at most 60 s).
- Friendly empty state and error messages (snackbar when a link cannot be opened); files over 10 MB are refused.

## Build and run

Requires JDK 21 (Gradle toolchains are used for the JVM target; the Gradle wrapper is included).

```sh
./gradlew run                 # run the app (open a file at startup: ./gradlew run --args="$PWD/docs/sample.md")
./gradlew check               # compile and run all tests
./gradlew createDistributable # self-contained app image for the current OS
./gradlew packageDmg          # macOS only: builds the .dmg
```

The DMG is written to `composeApp/build/compose/binaries/main/dmg/Marker-1.0.0.dmg`; the unpackaged `.app`
from `createDistributable` is under `composeApp/build/compose/binaries/main/app/`. `packageDmg` only works
on macOS (it needs `jpackage` with the macOS tooling). The app is not code-signed or notarized; to
distribute it, configure signing under `compose.desktop.application.nativeDistributions.macOS`.

The DMG contains a runtime for the architecture it was built on: the CI build runs on a `macos-15` runner
(Apple Silicon), so the CI artifact (`Marker-dmg-arm64`) is **arm64 only** and needs macOS 12 or later; build on an
Intel Mac to get an x86_64 DMG. Markdown files are associated with the app through the Compose
`fileAssociation` DSL (`md`, `markdown`), which makes jpackage write the `CFBundleDocumentTypes` entry.

`docs/sample.md` exercises every supported feature.

## Layout

```
composeApp/src/commonMain   markdown -> document model (MarkdownParser, Model, LinkResolver) and the Compose renderer
composeApp/src/desktopMain  entry point, window and menus, file loading/watching, drag and drop, opening links
composeApp/src/commonTest   parser/model tests (platform-agnostic)
composeApp/src/desktopTest  file loading and file watching tests
scripts/                    OSV dependency scanner and its tests, smoke test of the packaged app
```

Markdown is parsed with [`org.jetbrains:markdown`](https://github.com/JetBrains/markdown) (GFM flavour) into
its AST, which is then mapped to Marker's own sealed `Block` / `Inline` model. The UI only ever sees that model.

## Security posture

Marker treats documents as untrusted input.

- **Links**: only `http`, `https` and `mailto` links are handed to the system. Every other scheme
  (`file:`, `javascript:`, `data:`, custom schemes, protocol-relative `//host`) is rendered as plain text and
  is not clickable. Relative links are followed only when they point to a `.md`/`.markdown` file, which opens
  inside Marker. The scheme check is made again right before opening a URL. `attach` / `attachment` parameters
  are removed from `mailto:` links (some mail clients turn them into file attachments). Link destinations that
  contain control characters after percent-decoding (e.g. `%00`) are not followed, and a failure to open a link
  shows a message instead of crashing. The real target of a link is shown on hover.
- **Paths are not confined.** Relative paths (links and images), including `..` segments, are resolved against
  the directory of the document, and symbolic links are followed. This is deliberate for a local viewer: a
  document can make Marker display a `.png` or open a `.md` file anywhere the user can read, but nothing else
  (no other file types, no absolute paths, no `file:` URLs, no remote content).
- **Images**: remote images are never fetched; the alt text is shown in a placeholder with the reason. Relative
  local images (png, jpg, gif, bmp, webp) are limited to 20 MB of file size and, checked from the file header
  before anything is decoded, to 16384 px per side and about 40 megapixels (so a tiny "decompression bomb" PNG
  is refused). Images are decoded completely inside the decode step (not lazily when first drawn). Decoded bitmaps
  are cached (256 entries / about 256 MB of pixels, keyed by path, modification time and size; only successful
  decodes and "too large" refusals are cached, so a half-written file is retried) and at most two images are
  decoded at a time. Visible images are checked every 1.5 s with a single stat call (modification time and size)
  and are only reloaded when that changed. SVG is not supported.
- **Raw HTML** (blocks and inline tags) is never rendered or executed; it is shown as literal text
  (`<br>` is treated as a line break).
- Files larger than 10 MB are not opened.
- **Pathological documents**: lines that nest more than 100 levels of block quotes / list markers /
  indentation (counted from the start of every line, CR/LF/CRLF alike, fenced code included) are refused with an
  error before parsing, parsing runs on its own thread with a large stack that polls for cancellation while
  building the syntax tree and while converting it, and everything that still goes wrong (stack overflow, out
  of memory, the time limit) ends in an error page rather than a crash. Block quotes and lists nested deeper
  than 32 levels, and emphasis / strong / strikethrough / links nested deeper than 32 levels, are rendered
  flattened (their text is kept).

## Known limitations

- Multi-line setext headings (a heading whose text spans several lines) and `\(` inside link destinations are
  limitations of the underlying `org.jetbrains:markdown` parser and are not handled.
- Footnote definitions (`[^1]: ...`) are shown as ordinary paragraphs; references are not linked to them.
- Unknown `#anchor` links (in the current or another document) do nothing. Heading slugs follow GitHub's
  rules (inline HTML tags are ignored, letters of any script are kept).
- A fenced code block that has more than 100 block-quote / list markers at the start of a line is refused
  like any other too deeply nested document.
- A very large single paragraph (hundreds of KB) can take several seconds to lay out; documents are limited to
  10 MB and parsing to 10 s plus 2 s per MB.
- Raw HTML is never rendered (shown as text, except comments which are dropped and `<br>`).
- No SVG, no remote images, no syntax highlighting.
- The app is not signed or notarized, and the DMG is arm64 only when built by CI (see above).

## Dependency vulnerability scan

`scripts/osv_scan.py` (Python 3, standard library only) resolves the full Gradle dependency graph (every
resolvable configuration of `composeApp`, including compiler plugin classpaths, plus the plugin/buildscript
classpath from `buildEnvironment`) and checks each `group:artifact:version` against the
[OSV](https://osv.dev) Maven advisory database, using explicit version lists and ECOSYSTEM ranges with
Maven version ordering. Withdrawn advisories are ignored. It prints the number of coordinates scanned and
exits non-zero if any are vulnerable.

```sh
python3 scripts/osv_scan.py                       # downloads the Maven OSV database, then scans
python3 scripts/osv_scan.py /path/to/osv/db       # use an already unzipped database (one JSON per advisory)
python3 scripts/osv_scan.py --coordinates deps.txt  # scan a file of group:artifact:version lines
python3 scripts/test_osv_scan.py                  # unit tests for the scanner
scripts/smoke_test.sh                             # start the packaged app under xvfb with some pathological documents
```

Exit status: `0` clean, `1` vulnerable dependencies found, `2` the scan could not be performed (missing
database, download failure, bad coordinates file, Gradle failure, or an unexpected error, which prints a
traceback). `limit` events (the lowest one applies) and explicit `versions` lists are honoured, with Maven version ordering (checked against Maven's `ComparableVersion`, including the 3.9
behaviour for trailing qualifiers such as `1.0` < `1.0-ga.1`).

The same scan runs in CI (`.github/workflows/build.yml`) on every push to `main`, on pull requests, on demand and
weekly (so new advisories are noticed). CI runs three jobs: the scanner tests plus the scan and a headless smoke
test of the packaged app on Ubuntu, and tests plus the DMG on `macos-15`, which only starts once the scan and the
smoke test have passed. The smoke test starts the app with `-Dmarker.smoke=true`, which makes it print
`Marker: loaded <name> (<n> blocks)` to stderr, and requires that line for the documents that must display. Note that the scan covers the libraries
Gradle resolves, not the JDK, Gradle itself, or the operating system.
