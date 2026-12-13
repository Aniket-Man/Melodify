# HybridMusic 0.4

This source snapshot continues the LastWave-based HybridMusic 0.3 project. The upstream application ID and Android version identifiers are inherited from LastWave. The 0.4 number identifies this source snapshot.

## Home and library

- Quick Picks, Fresh Finds, and artist-based recommendations show four playable songs per shelf on Home. Each longer shelf opens a scrollable list of the available songs. Both views use the recordings’ supplied artwork and the existing track and queue actions.
- The default Home order puts these recommendations above Quick Access and Infinite Radio. Quick Access keeps its saved pins and visibility. Fresh Finds excludes song IDs already present in Quick Picks, including songs from the native Quick Picks shelf.
- Home links directly to search for songs, artists, albums, and playlists. The song tab can append another page when YouTube Music returns a continuation token. Pagination preserves the current results on a fetch failure, deduplicates by video ID, and resets when the query or tab changes. The standard YouTube fallback supplies a single page.
- Generated mixes have new artwork-led cover cards using their seed track images. Catalog playlists continue to show their supplied covers. Open Library for your saved playlists and local music.
- Home recommendations and song search no longer warm stream URLs or download opening audio before a song tap.

## Player

The full player shows previous track, rewind 10 seconds, play/pause, forward 10 seconds, and next track together when space permits. In narrow layouts, the two seek buttons move below the transport row. The seek bar and artwork theming are retained.

## Carried forward from 0.3

- Cubic Music’s adaptive recommendation sizing targets 30–50 Quick Picks and 24–40 Fresh Finds when enough candidates are available.
- BitChord’s track matching validates optional cross-catalog Spotify recommendations. See [source attribution](third_party/HYBRID-SOURCES.md).
- The default total media cache is 300 MB, with 200 MB for streamed audio and up to 100 MB for artwork. Stream audio uses LRU eviction with an age cleanup at cache initialization. The two budgets share a single setting, and periodic expiry remains pending.

## Verification and build

This snapshot removes the upstream Sentry destination and build uploads. The phone can still export local diagnostics from Settings.

See [verification results](hybrid-verification/results.txt). The Android source keeps the existing Gradle 9.3.1 wrapper, Android SDK 37, CMake 3.22.1, and Java toolchain configuration. This project inherits LastWave’s build scripts and provider dependencies. A debug APK can be built with `./gradlew :app:assembleDebug` in a configured Android development environment.

The provider determines what appears and plays in the account-free catalog. The GPL source license and the rights to individual recordings and artwork are separate.
