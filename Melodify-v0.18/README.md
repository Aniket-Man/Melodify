# Melodify

A private Android music player with music recommendations, artwork-led Explore and Library, and an album-art player with lyrics and queue views. Compatible preview builds retain the existing `com.aniket.melodify.app` package, signing identity, and some internal LastWave identifiers so they can be installed over earlier previews without losing data.

- **Home:** a single recommendation poster above the existing song feed.
- **Explore:** artwork-backed mood and genre tiles.
- **Library:** local listening stats, downloads, on-device music, playlists, CSV import/export and Spotify link import.
- **Player:** transport and volume, quality details, queue, lyrics, Best Part, and the Jam interface. Available streams and word timing depend on providers. Jam is currently UI-only; this build makes no Jam backend or WebSocket connection.

## Build

Use the project's Gradle wrapper with its configured Android SDK and NDK. For the ARM64 preview:

```sh
./gradlew -PtargetAbis=arm64-v8a -PhybridSideBySide=true :app:assembleDebug
```

No signing material or credentials are included. This is source for private testing, not a published release.

## License and attribution

See [LICENSE](LICENSE) and [source attribution](third_party/HYBRID-SOURCES.md). Upstream open-source notices remain intact.

## Audiobooks

Open **Audiobooks** from the Home header. Choose a LibriVox recording or use
**Add PDF** to import a PDF (up to 32 MiB and 1,500 pages). When a page
does not have readable text, **Set up PDF scanning** installs the English,
Hindi, or Bengali Tesseract pack for the book's original language. Scanning
happens locally, one needed page at a time. Poor scans can still fail.
**Find cover online** sends only the book title and author or ISBN to
Open Library; the current cover stays until you choose a result. You can
always choose a picture yourself. Melodify prepares narration on
your device using installed Android voices. PDF translations use
[Google Translate on-device models](https://developers.google.com/ml-kit/language/translation)
after you choose a language and download any required packs. Translation is
automatic and may contain errors.

The LibriVox recordings are sourced from the official catalog. The initial
editions are [Alice's Adventures in Wonderland](https://librivox.org/200) and
[Pride and Prejudice (version 2)](https://librivox.org/254). Narrator credits
appear alongside the published sections. The PDFBox-Android license and notice
are included in `app/src/main/assets/licenses`.

### Read Along and audiobook settings

From the PDF player, open **Read Along**. **Text** follows the exact saved
narration text (where available); **Original PDF** shows the same page without
interrupting playback. Tap a highlighted or otherwise aligned paragraph to seek.
Scroll or browse pages independently, then tap **Back to audio** to follow again.
In translated text, **Show English** (or the book's original language) expands
a paragraph without affecting playback. Older audio without the recorded
translation text can still play and display original text, clearly labeled.
Highlights are paragraph-level; uncertain PDF/OCR positions show a normal page
with no guessed highlights. Halo lyrics style enables glow.

Global audiobook defaults and offline pack setup are in **Settings → Audiobooks**.
Player **Quick settings** changes speed, timer and (for PDFs) narration language,
voice and follow behavior without changing global defaults.

### Public update channel (opt-in)

A stable build can read releases from a public repository by supplying `-PmelodifyUpdateRepo=OWNER/RELEASE-REPO`
when building. Debug builds never subscribe. Don't put credentials in the app.
The channel is inactive until a repository is explicitly configured and a
compatible release is published.

Publish the signed APK, release notes, and `melodify-update.json` together
in a regular GitHub Release (not an Actions artifact, draft, or prerelease).
Run `release-tools/write-update-manifest.py` with Android SDK `aapt` and the actual
release APK to create its manifest. The same package ID and signing certificate
must be kept, and the version code must increase each time. GitHub must provide
SHA-256 digests for both assets. Open the app to check quietly, at most once
per 15 minutes, or use Settings → About → Check for updates. The automatic
check never downloads or installs anything on its own.

### Branding and upgrade compatibility

Melodify 5.4.16 introduces the Android app ID `com.aniket.melodify.player`.
It installs alongside the previous app and does not overwrite its settings or
private data. Keep the same app ID and release signing key for future in-place
updates. The Wear companion must be installed from the matching app family.
New downloads and exports go to Melodify folders; legacy public backups and
downloads remain readable when Android grants access. The registered Last.fm callback stays compatible. Both sides of the
new Wear companion use Melodify routing.
Upstream LastWave attribution and license notices are unchanged.
