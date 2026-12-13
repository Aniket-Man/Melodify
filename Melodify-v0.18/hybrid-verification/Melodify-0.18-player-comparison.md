# Melodify v0.18 BitChord player pass

Compared the original BitChord reference clip with the 26-second recording
of Melodify v0.17. The songs differ, so compare the layout and interaction,
not album colors, lyric timing between apps, or the absolute highlight timestamp.

| Recording evidence | Change |
| --- | --- |
| Around 0:13–0:18, Lyrics renders Melodify's three-button transport and wavy seek bar directly above the shared BitChord transport and scrubber. | One shared deck in normal Lyrics; retain Lyrics options, font size, translation, lyrics offset and fullscreen actions. Immersive Lyrics has no transport. Exit returns to the Lyrics pane. |
| The space above the progress bar is blank in Now Playing and Queue, even though the song's lyrics load in the dedicated pane. | Move a one-line tappable lyric strip into the shared deck in both panes; it follows the active song and lyric offset, and does not depend on Hybrid's Mini Lyrics preference. Loading, instrumental and no-synced-lyric states keep the slot stable. |
| Melodify repeats a track menu in the header area and puts a Like and inline lyric-mode switch beside the title. | The BitChord layout uses one track overflow beside the main title and its dedicated lyrics shortcut. Like remains in the menu and through the existing artwork gesture. The compact panes keep their header actions. |
| Melodify's controls fade into near black while BitChord carries artwork color throughout. | Keep a song-tinted, preblurred low-resolution image behind the static artwork player and reduce the hero's black scrim; no new live full-window blur. Real video/Canvas sources retain their existing behavior. |
| Best Part in v0.17 successfully jumped forward in the Melodify recording. | Preserve the existing resolver, action and rewind rearm. |

References in the supplied BitChord ZIP: `NowPlayingScreen.kt` (the shared
deck and lyric slot), `PlayerLyrics.kt` (single-line preview and cue changes),
and `ArtworkMeshBackdrop.kt` (tiny pre-softened backdrop in the draw path).
Melodify retains its engine, queue actions, quality evidence, EQ, and
±10-second skips. The footer still differs by design, for example the
additional seek buttons and truthful source/codec labels.

## On-device verification checklist
1. Enable BitChord design. Play a track with synced lyrics. Compare Now Playing
   and Queue: one line above the scrubber, no layout jump when opening the queue.
2. Tap the strip from either pane. Check there is one seek bar and one transport.
   Open fullscreen, confirm no transport, then exit and confirm Lyrics returns.
3. Seek through an intro, an active line, and an instrumental gap. Toggle a
   lyrics offset and skip tracks; confirm the strip switches promptly.
4. Open the title menu and toggle Like. Confirm Best Part still seeks without
   forcing playback and can reappear after rewinding before the highlight.
5. Switch to Hybrid and confirm the original title actions and Lyrics transport
   are still there. The BitChord-only changes should not appear there.
