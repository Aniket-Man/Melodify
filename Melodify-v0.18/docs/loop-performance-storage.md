# Local loop performance and disk use

This change retains the Engine 6 classical, hybrid and advanced modes, model assets,
ranking stages, frame sampling, final validation, and selected resolution. No cloud
service or additional model is introduced.

* Keep clip content modification time stable on cache hits: LRU access markers are
  separate from the framing sidecar's content identity. Eviction removes both.
* Media3 DefaultDataSource dispatches local files directly; only the HTTP upstream
  is wrapped in CanvasCache. Existing cached network spans use normal eviction.
* New default generated-clip budget is 512 MiB; 256 MiB is selectable. Existing
  explicitly persisted limits are preserved. This is distinct from the streaming
  canvas cache (150 MiB); active files and in-flight exports can temporarily exceed
  the configured budget. Existing cache clips are not re-encoded.
* Optional removable app-specific cache storage for future generated official-video
  loops, only on a mounted removable volume. No automatic migration; all mounted
  eligible locations share a budget. Internal fallback when no writable removable
  cache folder exists. Ordinary emulated external storage is not additional disk.
* Reuse one model set per serialized generation, not one per preview. Mode changes
  release the previous set; failed inference falls back via the existing gate.
  This follows the long-lived IMAGE task lifecycle of MediaPipe
  (https://github.com/google/mediapipe) rather than porting a new model.
* Reuse successfully parsed stream indexes during generation, with expiration checks.
* Deduplicate same-key generated clips only after a new candidate passes final
  resolution validation; preserve the active clip and manually selected sources.

QA: existing full suite plus LRU timestamp and shared-budget regression tests,
and preference persistence. Real phone speed and removable-volume behavior need
physical testing. A classical-first confidence gate and comparative evaluation
against both AI modes remain separate work; there is no claim of equivalent output
quality or hardware-specific speedup.
