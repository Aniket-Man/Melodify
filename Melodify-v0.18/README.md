# Melodify

A private Android music player with music recommendations, artwork-led Explore and Library, and an album-art player with lyrics and queue views. Compatible preview builds retain the existing `com.lastwave.app` package, signing identity, and some internal LastWave identifiers so they can be installed over earlier previews without losing data.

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

### Public update channel (opt-in)

Keep the source repository private. A stable build can read releases from a
separate public repository by supplying `-PmelodifyUpdateRepo=OWNER/RELEASE-REPO`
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
