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
