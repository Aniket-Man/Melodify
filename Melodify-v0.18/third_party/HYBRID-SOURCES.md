# Hybrid source attribution

Base: LastWave Native (https://github.com/Clash-Projects/LastWave-Native).

Cubic Music (https://github.com/cybruGhost/Cubic-Music): `composeApp/src/androidMain/kotlin/app/it/fast4x/rimusic/enums/RecommendationsNumber.kt` adaptive sizing algorithm adapted into `RecommendationSizing.kt`. The catalog continuation handling also used `extensions/innertube/src/main/kotlin/it/fast4x/innertube/requests/SearchPage.kt` as a reference for the provider’s song-page response format.

BitChord (https://github.com/kushagrasinghx/BitChord): `shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/sources/TrackMatcher.kt` copied with package and metadata adapter changes. Original code and licenses retained.

The following are the SHA-256 fingerprints of the user-provided source snapshots; the ZIPs contain no Git metadata, so a full commit identity is not assumed.

- `LastWave-Native-main.zip`: `4d4dee3fbf4e79b58dd4a09b0abe78473d504c0849ddb473579d506ed982a7bc`
- `Cubic-Music-main.zip`: `f730e8112933588da5ffff2eae1d21a618a0ced3b8e2117d7a78c0e4860d5dc7`
- `BitChord-main.zip`: `0f7723ad1cd6b69495f96ab0e212e503aa31234a8d42d42dc0b5eca0bc987149`

All sources are subject to their original GPL terms. Provider content rights are independent.

HybridMusic 0.5 uses BitChord's Explore grid, library category links, transport hierarchy, and Best Part behavior as references. The new implementation reuses HybridMusic's existing catalog and playback engine; the refrain detector is original and uses only locally available timed lyrics (no BitChord or YouTube heatmap API code was imported).

Melodify’s updated Explore sleeves and Home poster use geometry checked against the user-supplied BitChord source snapshot (ExploreScreen.kt and TopPicksShelf.kt). The Compose layouts are adapted to the existing player, catalog and session state.

Melodify v0.9 directly adapts selected Compose design bodies from the user-supplied BitChord ZIP: `screens/ExploreScreen.kt` (mood sleeves and category grid), `screens/LibraryScreen.kt` and listening credit card (library links, shelves, square creation/import tiles), `screens/TopPicksShelf.kt` (photo release art and card caption), `player/NowPlayingScreen.kt`, `player/PlayerControls.kt`, and `player/ThinSlider.kt` (portrait transport/utility layout and sliders). The Spotify import tile uses the BitChord source asset `spotify_logo.webp` as provider identification; all trademarks remain with their owners. Layout bodies are connected to existing Melodify catalog, artwork, playback and playlist state. None of BitChord's service account or tracking code was added.

Melodify v0.10 restores the pre-v0.9 LastWave-based player components (checked against the supplied LastWave-Native ZIP, retaining Melodify controls). The direct BitChord Home, Explore, and Library ports are unchanged. The launcher artwork is from the owner's supplied Melodify PNG; adaptive launcher and splash variants use the same three-arc mark.

Melodify v0.11 uses the owner's supplied SVG as the source for the phone launcher, splash image and in-app marks. Its SVG contains embedded raster layers, so runtime assets are resized PNGs and the flat glyph is traced for Android's monochrome and adaptive surfaces. The Home poster retains the BitChord geometry; the current user's feed determines its order and contents.

Melodify v0.12 continues the direct BitChord Explore port (single flow of thumbnail-tinted category cards and category-shelf reuse) and restores the ZIP-derived portrait footer (NowPlayingScreen.kt, PlayerControls.kt and ThinSlider.kt) as an opt-in Player design called BitChord. LastWave-derived playback, existing queue/lyrics/audio settings and Hybrid default are unchanged. Best Part, splash and lossless work are deferred.

Melodify v0.13 ports BitChord's BestPart.kt scorer and the BestParts.kt replay resolver structure from BitChord-main.zip (GPL-3.0). The app uses the supplied source's replay heatmap and chorus ranking, confidence thresholds and lyric timing. Melodify's adapter supplies the confirmed playback recording, locally available timed lyrics and its existing seek. BitChord's story-only fixed-time fallback is never exposed in the player; there is no Skip Intro action. The player uses the donor's ahead/heard logic with a flat pill and retains the queue control.

Melodify v0.14 uses the user's SVG-derived transparent mark in the Home header. The normal default-icon cold launch releases Android's splash and draws a 500 ms noninteractive overlay into the measured header; missing or off-screen anchors, alternate launcher icons, restored navigation and reduced motion use the static path.

Melodify v0.15 exposes the existing LastWave Prefer Lossless setting, retains the user's network quality caps and no-provider fallback, and requires duration agreement for a preferred stereo lossless recording in addition to the existing title/artist/version match. Both layouts use actual Media3 decoder input for Now Playing audio labels; a provider's requested tier alone is never evidence of lossless.

Melodify v0.16 applies BitChord's frame-state and overlay-blur patterns from PlayerControls.kt, NowPlayingScreen.kt and ThinSlider.kt. High-frequency progress/height redraw just the bar, the static artwork fade is cached, and live control blur is suppressed behind modals. Existing player geometry, accessibility seek and playback engine are unchanged.

Melodify v0.17 follows the user's supplied BitChord player recording more closely in portrait: edge-to-edge hero artwork, compact track header on Lyrics/Queue, current lyric near the common scrubber, total duration, and a compact Best Part pill that can return after a rewind. Melodify's separate Hybrid layout and playback engine stay in place.

Melodify v0.18 keeps BitChord selected as the default player and ports its compact animated Best Part pill. Replay heatmaps are prefetched as soon as a song is selected, not when the player opens or the pill is tapped; concurrent callers share the same in-flight request. The lookup uses the track's video ID without waiting for stream confirmation, uses the curve duration while player duration is unavailable, accepts valid curves when stream duration differs, and rechecks track identity before seeking. Fallback-only starts remain hidden; the lyric chorus path still works when no usable heatmap exists.

The supplied `LastWave-logo.svg` is a separate four-bar circular lockup. The user selected the three-curve mark for Home, so the default splash reuses the complete rounded launcher artwork with a transparent inset. Its tile gets a short bloom using the Flow lyrics blur and easing, then the three curves glide into the Home header.

The BitChord player’s anchored glass menu adapts the panel geometry and motion from BitChord’s `IosMenu.kt` and the action groups from `SongActionsMenu.kt`. It uses Melodify’s existing artwork backdrop and track actions.

BitChord mode also adapts its two-way music video option and the card/fullscreen layouts from `MusicVideoLayout.kt` and `NowPlayingScreen.kt`. Video surfaces, synchronization, quality selection, the audio signal path and cache actions run on Melodify’s existing playback engine.
