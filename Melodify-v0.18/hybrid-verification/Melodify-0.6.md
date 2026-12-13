# Melodify private Android preview

Based on HybridMusic v0.5. This uses the same preview application ID and debug signer with an increased version code, so it is intended to update the v0.5 ARM64 preview in place. It is not a public release or a release-signed APK.

## This pass
- The display name is Melodify; existing icon and playback providers are unchanged.
- From the Now Playing stream badge, supported online tracks can request Standard YouTube or Data Saver for the current song. The diagnostic report still describes the actual stream. Alternate stream resolution or safe switching can fail and keep the original stream.
- Up Next can save a queue snapshot as a local playlist. Library imports CSV from the Android document picker, using Track/Artist (including Exportify headers). Existing playlist export remains available.
- Home track menus expose the existing local recommendation exclusion mechanism. Search still shows matching history when the live suggestion service supplies no suggestions.
- Existing player, Explore, Library, and Best Part logic from v0.5 remain. Best Part uses the current track's repeated synced lines or a labeled intro estimate, not a replay heatmap.
- LastWave still decides recommendations; the app keeps its existing Cubic-inspired recommendation shelf sizes.

## Validation / gaps
Run PlaylistCsvSmoke.kt on the JVM alongside PlaylistCsv.kt. The nine cases cover the app's CSV dialect, quoted commas and newline, CRLF/BOM, Exportify columns, and malformed or oversized input. A build and package verification are separate steps. Phone playback, alternate stream resolution, Android document picker, offline replay, and two-device Jam synchronization are not verified by a Kotlin or APK check. There is no guarantee of mainstream catalog coverage. No claim of new lyrics timing, server-independent Jam, or a new low-power preset is made for this pass.
