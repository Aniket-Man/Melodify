# Melodify 0.7 private Android preview

Same Android 10+ ARM64 preview application ID and debug signer as 0.6, with version code 44. It can update the previous Melodify/HybridMusic preview; a public release was not published.

## Changes since 0.6
- Lyric timing corrections in the player stay with their recording. Older global offsets remain the fallback. Existing word timings and line fallback are unchanged; they still depend on the lyrics provider. Each recording key is hashed and up to 200 corrections are retained on-device.
- Long-press a song in Quick Picks, Fresh Finds, or the related-listening shelf to see which recommendation shelf it came from. Infinite Radio seeds from liked songs before falling back to existing Quick Picks and Fresh Finds, respecting song exclusions and avoiding the currently playing song when alternatives exist. LastWave still runs the actual radio.
- Storage can clear cached artwork and temporary streamed audio separately, without removing downloads.
- The Appearance page offers a lightweight visual preset that turns off glass, menu blur and animated artwork without changing audio settings. It uses existing settings; each effect can still be enabled separately.
- Retained: the BitChord-inspired player, Explore, Library, one-tap Best Part or labeled intro estimate, in-player online quality options, queue-to-playlist and CSV import/export.

## Verification
The ten recording-offset checks cover identity separation, bounded persistence, the global fallback, zero reset, range limits and malformed records. Phone playback, storage UI, lyrics alignment and Jam on two Android devices require native device testing. No exact BitChord timing parity, full mainstream catalog or server-independent Jam is claimed.
