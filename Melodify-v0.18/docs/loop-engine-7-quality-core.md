# Engine 7 local quality core (staged)

Build on PR #8 cache and session improvements. Preserve Engine 6 search limits,
AI weights, models, final source quality, settings, and release/signature gates.

* Fix missing seam neighbors: fixed boundaries are measured with inward 100 ms
  probes; missing motion earns zero, and seamless final validation requires both
  source and canonical portrait evidence. Normalize derivatives to probe
  intervals. MediaMetadataRetriever returns nearest frames to requested times,
  not exact decoded PTS; a PTS-aware sequential hardware decoder remains a
  benchmark-gated follow-on.
* Schedule analysis and boundary probes once in chronological order. Deduplicate
  timestamps; extra seam probes never invoke AI. Record stage elapsed time and
  counts. Preserve all candidate coverage and existing model samples.
* Separate last observation vs prediction time; expire unseen tracks by elapsed
  time; require both challenger observations and 500ms dwell. Use observed
  displacement for velocity. Shot cuts reset tracking. Bump framing schema.
* Validate actual staged export duration, resolution, decodability and seam
  without reopening AI; only then rename it into cache and publish framing
  under the store lock. Runner-up fallback remains. Previously cached loops
  remain readable; v8 framing is computed when needed.
* Add regressions for missing/reversed seam motion, unequal sample cadence,
  fixed boundary neighbor selection and time-based subject retention/switch.

Not implemented or claimed: measured Dimensity speed/accuracy, exact PTS
hardware decoder, adaptive inference default/shadow comparison, alternate
models, or physical-device music-video quality. Keep existing Hybrid default.
