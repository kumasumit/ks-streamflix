---
type: Plan
title: KS HomeHub - the new name, a Documents library and protected offline downloads
description: "After StreamFlix 1.8.0: rename the app to KS HomeHub (display name only), add a Documents library that every client can list, read and download, and let the phone, Mac and Windows clients keep up to 5 encrypted offline downloads per category."
tags: [plan, homehub, streamflix, documents, downloads, offline, security, rename]
---

# KS HomeHub: the new name, Documents, and offline downloads

**Status:** approved by the owner, 2026-12-06 ("Approve"; gate 1). Owner's request 2026-12-06; choices so far: the name "KS HomeHub"; the release after 1.8.0; the limit message without "free"; no downloads on Google TV (defaults the owner accepted with "Yes, draft the spec"). Made by Claude Opus 5.5 · medium, 2026-12-06, in the KS-Suite orchestrator session. It lives in ks-streamflix `specs/plan-homehub.md` and is built by the StreamFlix session.

## Starts when

StreamFlix 1.8.0 (trains A and B) is released with KS JaiPlayer and KS Download Manager. This is the next MINOR release, 1.9.0, built behind a new build flag `H` and tested on the same 2-server × 4-client matrix.

## 1. The new name: KS HomeHub

| | Today | After |
|---|---|---|
| Client app (phone, Google TV, Mac, Windows) | KS StreamFlix | **KS HomeHub** |
| Server app (Mac, Windows) | KS StreamFlix Server | **KS HomeHub Server** |
| Hindi | — | केएस होमहब, केएस होमहब सर्वर (checked against the Hindi style guide) |

- **Only the visible name changes:** window and menu titles, launcher and TV labels, installers, Start menu, Dock, release file names and landing page. The new icons say HomeHub.
- **Never changes** (suite rule: production identities never change): Android application IDs, macOS bundle IDs, Windows UpgradeCodes, package `com.ks.streamflix`, data folders, settings keys, the server ID and pairing. An existing install updates in place and keeps everything.
- **Release files** change to `ks-homehub-…`. The updater must keep finding updates from releases named `ks-streamflix-…`, with a test like DM's "-beta" one.
- **The repository** stays `ks-streamflix` for now (GitHub redirects if renamed later); the issue prefix stays `SF`.
- **One-time notice** after the update: "KS StreamFlix is now KS HomeHub. Everything you had is still here."

## 2. The Documents library

### The six libraries (owner decisions, 2026-12-06; Music Videos and library names 2026-12-14)

- A server has **only six libraries**: **Movies, Series, Songs, Music Videos, Photos, Documents** (owner, 2026-12-14: Music Videos stays a kind of its own). **Songs** holds audio and lyric videos, played as music (queue, shuffle, background); **Music Videos** holds full music videos, played like films. The folder decides which library a file is in. No other library kind can be created on the Mac or Windows server: not in the dashboard, not through the API (it refuses an unknown kind), not in the seed. Folders are what vary per library: each holds one or more folders, or none.
- "Series" is the default display name of the `shows` kind (Hindi सीरीज़). Each library's name can be changed on the server dashboard, so an owner can call it "TV Shows" (owner, 2026-12-14); every client shows that name. The kind ID never changes, so data and pairing are unchanged.
- The server dashboard always shows all six, each with **Add folder**. A library is emptied by removing its folders; the library itself is never removed (today's "Remove" removes a folder). A library with no folder says "Not used on this server. Add a folder to use it." (English and Hindi).
- **Clients show a library only when it has at least one file to show on the current server** (approved): a library with no folder, or only empty folders, is hidden in the client and appears after its first scanned file.
- **One "has files" rule everywhere** (owner, 2026-12-14 17:55: "if a kind is not added with files, it should not show"): a kind with no files is hidden in every place that lists libraries (My Media tiles, the library shelves on Home, library lists, the browser pages), and a kind with files shows in all of them. The apps draw the tiles and the shelves from one list, so they cannot disagree (`LibraryNamesFlowTest`, SF-091). Every list of libraries comes from the server in one fixed order: Movies, Series, Songs, Music Videos, Photos, Documents (SF-090). The server's folder paths are the owner's information: the library routes send no paths to anyone but the owner (SF-088).
- Existing servers migrate their current libraries into the matching kind, with nothing lost.
- Built in 1.9.0 (flag H), with Documents. Not in 1.8.0: renaming the kinds and fixing the dashboard layout touches the server's data model and every client's home, which the 1.8.0 test round has not covered; the display name "Series" alone could ship earlier but would split the wording between the two releases.
- **Status, 2026-12-14 (Claude, SF-078):** built on `dev`, not released. *Kinds:* the six `LibraryKind`s only (`Api.kt`; the API answers 400 to any other, the seed and the dashboard form refuse it); `LibraryKind.defaultName` ("Series" for `shows`) and `isPlainName` (the old names "TV Shows", "Shows", "Music", "Files", "Documents & Files" count as no name of the owner's own). *Names:* `Library.displayName` (null: the default in the viewer's language), `PUT /api/v1/libraries/{id}/name` (owner; `LibraryName`; null resets; trimmed, 1 to 40 characters, no control characters, else `library.error.displayName`), column `library.display_name` with migration `2.sqm` (database version 3; a name an older server had that is not a plain kind name becomes the display name, plain ones become null; no library is lost; `3.db` kept), `LibraryService.renameLibrary`, `addFolder(kind, folder)` (into the kind's library, made when there is none) and `removeFolder`. *Dashboard (browser admin pages):* six sections in one order, each with its name, count, folders (Remove asks first), a rename form (empty: the default), Scan, Add folder with Browse; "Not used on this server. Add a folder to use it."; no library removal (the old `POST /libraries` and `/remove` routes stay for the API's sake). *Everywhere else:* the apps (`libraryTitle`: displayName, else the kind's language name), the library and locate pages, and the remote browser pages show the name; apps and browser pages show a library only when it has a file. *Tests:* `LibraryNamesTest` (kinds, unknown kind refused, rename round trip, validation, migration of a version-1 database), `LibraryNamesWebTest`, `WebPluginTest`, `LibraryNamesFlowTest`, `LibraryTitleTest`.
- **Not done (next):** the desktop server window itself does not list libraries (only the browser pages do), so there is no rename in it; the dashboard's rename and Add folder were not tried by hand on a Mac or Windows server or in a browser at phone width; the TV and phone clients were not looked at with a long custom name (40 characters ellipsize on the My Media card); the older-server case (a new app with a server before this change shows the default names only, since `displayName` is missing); "Documents & Files" is still the Documents default name in the apps and pages (the plan's short "Documents" is the internal name), awaiting the owner; `playback-marks` and `network-admin` admin pages show the stored name.

The server indexes a **Documents** folder chosen on the server computer, like the other libraries.

| Format | On every client (phone, TV, Mac, Windows) |
|---|---|
| PDF | the OS's own renderer: Android `PdfRenderer`, macOS PDFKit, Windows `Windows.Data.Pdf`; zoom, page jump, search where the OS offers it |
| TXT, MD | text; Markdown formatted (headings, lists, tables, links shown but not followed to the internet without a tap) |
| CSV, XLSX | a table with headers, scrolling, sheet tabs for XLSX; read-only |
| DOCX | formatted text (headings, lists, tables, images) |
| DOC, XLS (old binary Office) | listed, with "This format can't be previewed. Save it as .docx or .xlsx on the server computer." Download still allowed (protected, below) |

- **Server:** indexes name, size, type, modified date and a first-page or text thumbnail. It never changes the folder's files (read-only, as for Media). Search by name and, for TXT, MD, CSV and DOCX, by content. Size limit for preview: 200 MB per document.
- **Stable, fast and pleasant (owner, 2026-12-14):** opening documents never slows the app's start (readers and renderers start only when a document is opened); the first page or text shows at once, with later pages rendered as they come into view and kept in a small cache; a broken or hostile file shows a friendly message, never a crash or a frozen screen; the viewer is simple to use with touch, mouse, keyboard and the TV remote (clear page jump, zoom, back returns to the same place in the list), readable in Light and Dark and in English and Hindi. On Windows one renderer process serves one open PDF (not one per page).
- **PDF in the clients, status (2026-12-14, Claude):** built on dev for phone, Google TV and the Mac and Windows apps (the server window and the desktop client), on ks-utility `5a20b88` (`PdfRenderer`: `AndroidPdfRenderer` from `com.ks:file-engine-android`; `PdfEngine.desktop()`). The renderer is made only when a PDF is opened (`PlatformHost.pdf`, `EnginePdfOpener`) and closed as soon as its screen is not the one shown, and with the view model (`AppViewModel.closePdfUnlessShown`, `onCleared`); a page asked for after that opens it again. Pages render only when they come into view (`LazyColumn` + `PdfSession.page`), one at a time, at the shown width rounded to 64 px (TV at most 2048 px, others 4096), in a cache of 32 MB on a TV and 64 MB elsewhere. "Page 3 of 12", Previous / Next page, Go to page, zoom 100–400 % (buttons, pinch, Ctrl/⌘ with + − 0 or the wheel), Up/Down and Page Up/Down step a page (the TV remote), Left/Right pan when zoomed; pages are white in Dark. Password, too large, broken, renderer unavailable and timeout each have their own words (English and Hindi), with "Open in another app"; a page that fails says so alone. Android APKs leave out `natives/macos-arm64/**` and the Windows script (`verifyNoDesktopNatives*` reads every assembled APK). Tests: `PdfViewerTest` (lazy pages, cache bound, close and reopen, failure words, zoom and widths, the viewer UI, the real macOS renderer), `DocumentsBackTest` (open, Back closes the renderer and returns to the list, password). **Not yet:** tried on the Pixel, the TV and the Windows laptop (next DEV build's device checks); text search; a thumbnail-first placeholder.
- **Server side, built (2026-12-14, plugin `documents`, SF-076, SF-077):**
  - **Reading:** after every scan (and at start) the plugin reads the text of TXT, MD, CSV, DOCX and XLSX with ks-utility's `FileEngine.extractSearchableText`: only new and changed files (size, time, extraction version), files up to 32 MiB (larger ones are listed and found by name), at most 20 s each (a read that takes longer is given up), at most 1,000,000 characters kept per document, and zip, row and entity limits of the engine. A file that cannot be read (broken, hostile, password-protected, too large) stays listed and found by name; it never stops the scan or breaks the server. DOC and XLS (old binary Office) and PDF have no text index. PDF text search waits for the OS renderers' text search (file-engine spec, "Text search").
  - **Index:** the plugin's own `documents.db` (`<data>/plugins/documents`): SQLDelight table `document` (schema version 1; every later change gets a migration) and an SQLite FTS5 table (`unicode61`, accents folded, Hindi words kept whole; names weigh ten times the text). Everything in it is derived from the files, so a backup leaves it out, a newer extraction version only re-reads the files, and a database that cannot be opened is replaced by an empty one and filled by the next scan: libraries, items and watch history are in the core's database and are never touched. Without FTS5 in the SQLite build (not the case with the bundled driver) the scan still works and only names are searched (`contentSearch: false` in the answer).
  - **Search:** `GET /api/v1/plugins/documents/search?q=&library=&limit=` (any signed-in or paired device; also on the remote listener): the words of `q` (letters, marks, digits only: no search syntax gets through) must all be in the name or the text, the last word may be unfinished, and a name that holds the words inside longer ones also matches. Each hit is the item, `matchedName`, `matchedContent`, and for a content match a `snippet` of about 14 words around it with `highlights` (character ranges). A library the user may not see answers "not found" (as for any hidden library), a document the access rules hide is never a hit, and a blank query finds nothing.
  - **Thumbnails:** one JPEG per document, 320 px wide, made after the text pass in the background (or when first asked, if the cache lost it) and kept in `<data>/plugins/documents/thumbnails` under a 256 MiB cap (least recently used go first; a changed file gets a new one). A PDF's is its first page from the server computer's own renderer (ks-utility `PdfEngine`: macOS CoreGraphics helper; Windows PowerShell process that lives only while the page is drawn), opened and closed at once, with a 20 s limit; the others' is the document's first lines of text drawn on a white page (the leanest choice: the server draws it once, every client, the browser pages included, only shows a picture, and no client needs a text-drawing path). Files without one (old DOC and XLS, unreadable, password-protected or empty files) answer "not found" and the client shows its type icon. It is served by the core's own `GET /api/v1/items/{id}/image/poster?width=` (the plugin is the poster provider for documents), so it is by item id and under the access rules, never a path. A failure is remembered, so a hostile file is not tried again until it changes.
  - **Not yet:** the clients show these (the dashboard, phone, TV and desktop screens are other sessions' work); PDF text search; searching inside old DOC and XLS; a thumbnail is not re-made when only the thumbnail drawing changes unless `Thumbnails.VERSION` is raised.
- **Parsing safety:** documents are untrusted input. Parsers run with size and time limits, XLSX and DOCX zip-bomb limits, no macros, no external links or embedded objects followed. Malformed files show "Can't open this document" and never crash the app (tests with broken and hostile files).
- **Profiles and permissions:** Documents follows train 2B's per-profile library access. A profile not allowed the library doesn't see it.
- **Adding files:** by putting them in the server's Documents folder. Uploading from clients needs write access to the server and is left for later.
- **Dependencies:** PDF uses OS renderers (no PDF library). XLSX, DOCX and Markdown use one small reader each, checked under the suite's dependency rule (`specs/dependencies.md`), or a small own parser where enough. No LibreOffice, Office or browser engine.

## 3. Protected offline downloads

**Where:** the phone, Mac and Windows clients. Not on Google TV.

**The limit:**
- **At most 5 downloads per category,** per profile, per device: Movies, Series (one episode counts as one), Songs, Music Videos, Photos (one photo counts as one), Documents.
- The app checks free space first; it never fills the device (keeps at least 1 GB or 10% free, whichever is smaller).
- **A 6th download is refused** with a red banner that stays until dismissed: **"You've reached the limit of 5 downloads in Movies. Delete a download to save a new one."** (Hindi from the catalogue.) Its button opens that category's downloads.
- A **Downloads** screen lists all downloads by category, with size, the server they came from, and Delete.

**Protection (only the HomeHub client can use them):**
- **Encryption:**
  - Each file is encrypted with AES-256-GCM in chunks, so seeking works.
  - It uses a per-download key, wrapped by a device key in the OS's secure store: Android Keystore, macOS Keychain, Windows DPAPI.
  - Files sit in the app's private folder under neutral names.
- **Decryption:** only inside the client, while playing or viewing. Nothing decrypted is written to disk. Thumbnails of downloads are encrypted too.
- **Check with the server:**
  - Each download records the server and device it came from.
  - The client re-checks with that server at least every **30 days**. Unreachable for longer, the downloads lock with "Connect to <server> to keep using your downloads."
  - A device unpaired on the server loses its downloads at the next check.
  - Removing the app, or a profile, deletes its downloads and keys.
- **Honest limit:** this stops copying files out of the app. It can't stop screen recording or a rooted, jailbroken device. That's the right level for a home server; the release notes say so plainly.

**Offline:**
- With no network, the Downloads screen and the five per category work fully: play with seek and resume, view photos, read documents.
- Watch progress syncs to the server next time it's reachable.

**Download quality (videos):** choose Original or a smaller copy the server makes (the existing transcode, for example 720p), with the size shown before saving.

## 4. Shared code (ks-utility)

- **The playback engine** (`kotlin/playback-engine`) needs an encrypted data source:
  - ExoPlayer/Media3 on Android and Google TV
  - libVLC on desktop, a custom input that decrypts chunks
- **Generic helpers:** chunked AES-GCM file encryption with the key in the OS secure store, and the Markdown, CSV and XLSX readers if they are generic.
- These go to ks-utility first, by tag, as the suite rule says. HomeHub uses them.

## 5. Tests and acceptance

- Library layout: both servers list exactly the six kinds; a library renamed on the dashboard shows the new name in every client, and its kind is unchanged; the API refuses any other kind (also in the seed); adding and removing folders per kind leaves the library; an unused library says "Not used on this server" in English and Hindi; clients hide a library with no files and show it after its first scanned file; the migration from 1.8.0 keeps every library and its watch history.

**Accepted when:**
- All six categories download on the phone, Mac and Windows clients from both servers. Each plays or opens with no network.
- The 6th download in each category shows the red message. Deleting one allows a new one.
- A downloaded file copied out of the app folder can't be played or opened anywhere else (test: copy and try with VLC, a PDF reader, an image viewer).
- Unpairing the device on the server locks its downloads at the next check. The 30-day lock works (clock moved in a test).
- All document formats in the table open correctly, and broken or hostile files fail safely.
- Profiles without Documents access don't see it.
- The rename shows everywhere. An existing 1.8.0 install updates to 1.9.0 in place with all data and pairings kept, on every platform.
- The English and Hindi user guides (`specs/user-docs.md`) cover Documents, downloads and the new name.

**Test files:**
- They go in `aiDevTest` folders: sample PDFs, DOCX, XLSX, CSV, MD, TXT, an old DOC and XLS, a broken PDF, and a zip bomb.
- They're added to both seeded DEV servers' Documents libraries.

## 6. Not in this plan

Uploading from clients; editing documents; sharing downloads between devices; downloads on Google TV; more than 5 per category; any cloud or relay.

## For the owner to approve

The name and what changes with it; the Documents formats and how each is shown; the limit of 5 per category with the red message; the protection design and its honest limit; the 30-day check; no TV downloads; the ks-utility parts; the release after 1.8.0 behind flag H.
