# HybridMusic 0.5 — BitChord-inspired phone UI

This update starts from the supplied HybridMusic 0.4 source. The original playback engine, quality controls, EQ, seek bar, background service, and dedicated 10-second controls stay in place.

- **Explore:** a new bottom tab with the catalog’s mood and genre tiles in a responsive grid. Each tile opens its real category. The tab includes Search, New releases, Discover mixes, and refresh/error states. Home's individual song recommendations are untouched.
- **Library:** direct links to Liked Songs, Downloads and device music when present; an artwork shelf of pinned/recent playlists and a New playlist tile; the existing searchable library, playlist actions, and sorting remain.
- **Now Playing:** Hybrid is a new selectable transport design. It uses a prominent round play/pause button and distinct previous/next and ±10-second controls. Existing saved style selections are respected. Up Next opens the original live queue.
- **Best Part:** uses a repeated two-line refrain in timed lyrics belonging to the current track. It applies the user's lyrics offset. When that evidence is unavailable, **Skip intro** offers a labeled time estimate for eligible tracks. It doesn't claim to be YouTube’s Most Replayed data or add a metadata/audio request. Controls ignore a stale tap after a track transition.

BitChord reference: https://github.com/kushagrasinghx/BitChord/releases. See `third_party/HYBRID-SOURCES.md` for source provenance. The v0.5 UI/heuristic has been implemented in LastWave’s existing components and data paths rather than bundling a second playback stack.

## Build and verification

Install the Android SDK platform 37, Build Tools 36, NDK 28.2.13676358, and CMake 3.22.1. For an ARM64 test build that doesn't replace the earlier test APK:

```sh
./gradlew :app:assembleDebug -PtargetAbis=arm64-v8a -PhybridSideBySide=true
```

With that option the test build uses `com.aniket.melodify.app.hybridpreview` and starts with a separate library. Normal builds preserve the existing application ID. Hybrid delivery version is 0.5; Android version name/code are 5.4.1/42.

The verification notes distinguish source/standalone checks, APK build status, and device playback. Catalog availability and streaming permissions remain provider-dependent.
