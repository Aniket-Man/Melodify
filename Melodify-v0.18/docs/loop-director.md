# Loop Director 9 — Android release 6.0.0

## Ownership and recovery

The player owns cancellation and cache publication. Current-song requests bypass the preparation queue on cache hits. Changing songs cancels stale work through the existing player collectors. Playback starts independently. Automatic official-video edits run in Hybrid and Advanced. Classic, manually selected video, saved-only mode, provider ordering and artwork retain their original behavior.

OfficialMvLoopFetcher verifies the source, reads indexed fragments and overlaps downloading the next preview with analysis of the current one. A rendezvous channel bounds the pending work. Byte-range reuse stays within a single rendition. Only comparable deep finalists enter the montage pass. Save the edit list and continuous candidate before expensive HD work. Reuse both for a subsequent render at another resolution. A killed process can require preview acquisition again if a timeline has not been committed. WorkManager does not guarantee immediate execution and force-stop prevents new work.

## Model and export path

The non-exported :loop_editor worker receives only private file references and bounded numeric data. It shares 100 chronological thumbnails per finalist between TransNetV2 and a 48-step pose sequence. Face and heavy pose landmarks run on subsets of those frames. The RTMPose crop follows the existing lead tracker. Kinetics-400 dance-class probabilities provide a weak action prior. They do not establish identity or choreography quality. Temporal sampling can miss very brief changes. K400 uses one temporal view per window. Detection of the main performer and musical alignment are estimates.

The director searches two to four non-overlapping intervals and penalizes awkward joins, including the last-to-first transition. Beat spacing is used only when the existing local beat hint applies. This produces silent loops independent of playback position. The editor downloads the selected HD fragments in byte order, restores timeline order and requests one Media3 composition export. The source aspect is retained. The playback framing sidecar restarts tracking at known edit boundaries, preserving manual and original-aspect modes without burning in a portrait crop.

Only completed exports that pass the resolution, decoding, visibility, audio, duration and applicable seam checks are atomically published. Native inference and montage export are serialized in the worker. Pre-existing preview screening and final framing checks still run in the app process. No live music is required by the automated tests.

## Model reproducibility

Builds verify all assets by SHA-256. For the SlowOnly K400 keypoint checkpoint from MMAction2, the graph contains ONNX structure and references to tensor entries in the pinned zip. Gradle does not deserialize Python objects or execute checkpoint code. To regenerate metadata with Python and onnx 1.18.0, use
`python tools/export_posec3d.py checkpoint.pth /tmp/posec3d.onnx tools/posec3d.graph`.
The verified ONNX digest must match the Gradle pin and signing workflow.

## Verification

LoopPreparationTest covers budgeted timelines, dark intervals and invalid selections. LoopVisionDeviceTest runs remote inference and verifies the render order with color markers, silence, dimensions and duration. Compare LoopDirector log entries on a physical device for fresh jobs, a resolution change and subsequent cache hits. Report device, source, network, elapsed time and thermal status separately. No fixed time-to-loop is guaranteed.
