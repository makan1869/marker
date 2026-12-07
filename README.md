# Marker

Marker is a small markdown viewer for macOS, written in Kotlin Multiplatform with Compose Multiplatform
(JVM desktop target) and packaged as a regular `.app` / `.dmg`.

## Features

- Open files with **File > Open...** (Cmd+O), by dropping a file on the window, as a command-line argument,
  or from Finder (the app registers for `.md` / `.markdown`, so "Open With" and double-click work).
- GitHub-flavoured markdown: headings, paragraphs, emphasis, strong, strikethrough, inline code, fenced and
  indented code blocks (monospace, horizontally scrollable), block quotes, nested ordered/unordered lists,
  task lists, tables (with column alignment), horizontal rules, links, autolinks, images, hard line breaks.
- Selectable text.
- Live reload: the file is watched and re-rendered when it changes on disk (scroll position is kept).
- Relative links to other `.md` files open in the viewer (File > Back, Cmd+[, returns).
- Light/dark theme follows the system (Material 3).
- Zoom text: Cmd+= / Cmd+- / Cmd+0.
- Friendly empty state and error messages; files over 10 MB are refused.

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

`docs/sample.md` exercises every supported feature.

## Layout

```
composeApp/src/commonMain   markdown -> document model (MarkdownParser, Model, LinkResolver) and the Compose renderer
composeApp/src/desktopMain  entry point, window and menus, file loading/watching, drag and drop, opening links
composeApp/src/commonTest   parser/model tests (platform-agnostic)
composeApp/src/desktopTest  file loading and file watching tests
scripts/                    OSV dependency scanner and its tests
```

Markdown is parsed with [`org.jetbrains:markdown`](https://github.com/JetBrains/markdown) (GFM flavour) into
its AST, which is then mapped to Marker's own sealed `Block` / `Inline` model. The UI only ever sees that model.

## Security posture

Marker treats documents as untrusted input.

- **Links**: only `http`, `https` and `mailto` links are handed to the system. Every other scheme
  (`file:`, `javascript:`, `data:`, custom schemes, protocol-relative `//host`) is rendered as plain text and
  is not clickable. Relative links are followed only when they point to a `.md`/`.markdown` file, which opens
  inside Marker. The scheme check is made again right before opening a URL.
- **Images**: remote images are never fetched; the alt text is shown in a placeholder. Relative local images
  (png, jpg, gif, bmp, webp) are loaded from disk next to the document, limited to 20 MB; anything else shows
  its alt text. SVG is not supported.
- **Raw HTML** (blocks and inline tags) is never rendered or executed; it is shown as literal text
  (`<br>` is treated as a line break).
- Files larger than 10 MB are not opened.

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
```

The same scan runs in CI (`.github/workflows/build.yml`). Note that it covers the libraries Gradle resolves,
not the JDK, Gradle itself, or the operating system.
