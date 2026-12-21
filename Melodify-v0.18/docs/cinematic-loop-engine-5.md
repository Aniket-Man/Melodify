# Cinematic loop engine 5.0

## Integration contract

- Decode reduced-size analysis frames; original source resolution remains independent of inference resolution. Default 720p. Native 4K is optional and limited to compatible sources and devices. Source Quality Boost is opt-in; it can use additional data and cache space.
- Classic, Hybrid (default), Advanced modes. Hybrid uses a person detector and face detector; Advanced may invoke a pose model for ambiguous compositions. Local runtime failures fall back to the classical analyzer. Do not persist named identity or face embeddings. Keep analysis version/mode separate from already downloaded video bytes.
- A lead is a visual prominence estimate, not proof of the artist's identity. Track anonymous regions within shots, hold through brief occlusion, and change the camera only where evidence warrants it. A wide group must never force original-fit in Smart Fit. Preserve the primary face when the group cannot fit.
- First display current artwork, then a validated video. Upcoming queue order takes precedence over the recommendation feed. One bounded preparation worker shares the current-song resolver and cancels obsolete work. Metered prefetch is opt-in and battery, memory, thermal and playback buffering checks stop speculative jobs. No new recommendation fetch solely for preparation. Cache files and versioned framing metadata can be reused.
- Signed release must include the three checksum-pinned model assets, pass targeted Android regression and actual model-inference tests, use the existing signing certificate and verify SHA-256 hashes before publication.

## Reference source audit and implementation scope

The repository is GPL-3.0. This implementation uses original Kotlin algorithms informed by the source-level references below, not a bundle of Python projects or neural models with unverified redistribution terms. Model and runtime provenance are separately documented in app assets `loop-models/NOTICE.txt`.

| Source | Audited revision/file | Applied concept |
|---|---|---|
| [ByteTrack](https://github.com/FoundationVision/ByteTrack) MIT | `yolox/tracker/byte_tracker.py` blob `2d004599bba96ff4ba5fc1e9ad943e64361067e3` | Confidence-tiered association, recovery of weak observations during tracking; independent Kotlin prediction/hysteresis, not the upstream full tracker. |
| [Google AutoFlip](https://github.com/google-ai-edge/mediapipe) Apache-2.0 | `mediapipe/examples/desktop/autoflip/quality/scene_camera_motion_analyzer.cc` blob `2e891a0dc0e9b78f6a4c327ebc98666b88586b81` | Shot-wide hold/track decisions, preserve important regions while solving for a smooth crop. |
| [Smart Video Reframing](https://github.com/idopinto/ai-video-reframing) MIT | `smartcrop/plan.py` blob `ac5583f` (prefix) | Follow one subject, hold on small deviations, avoid empty midpoint and use scene-local smoothing. |
| [Wide2Short](https://github.com/CunFeng-Walton/wide2short) MIT | `reframe/subjects.py` blob `649c8dfa8782c6f1d74951c7d2062b6bbd10f822`; `reframe/camera.py` blob `c5ec518f3d0c58659b98067eadcdfdda5aaebe5a` | Confidence/size/face evidence, lead locking, co-lead fit and soft face breathing margin. |
| [L1 Optimal Paths](https://github.com/ishank-juneja/L1-optimal-paths-Stabilization) MIT | `L1optimal_lpp.py` blob `fc54dc` (prefix) | Bounded path acceleration; lightweight approximation, not a full affine L1 linear program. |
| [PySceneDetect](https://github.com/Breakthrough/PySceneDetect) BSD-3-Clause | `scenedetect/detectors/adaptive_detector.py` blob `655cdf5118465731756d2cac3be4d991df4fc844` | Causal rolling ratio vs minimum content change for tracker resets, plus symmetric shot-count scoring. |
| [FFmpeg](https://github.com/FFmpeg/FFmpeg) `vf_cropdetect.c` GPL-2.0-or-later | `libavfilter/vf_cropdetect.c` blob `f85a7690fde43bf78f31ae4000e99ea6f8ac8738` | Black threshold with edge persistence; original Kotlin row/column analysis rather than FFmpeg filter code. |
| [OpenCV](https://github.com/opencv/opencv) | `modules/video/src/lkpyramid.cpp` blob `b9f3cf6815fe776ffb0f43320844642d2c8d1530` | Sparse motion estimation reference. Existing original bounded block matching and track-center prediction retained; no full OpenCV runtime or Lucas–Kanade port. |

## Acceptance and measurement

- Check steady face tracking, co-leads, dancers, fast cuts, occlusion, near-black letterbox and original-aspect behavior; test actual TextureView coverage at portrait dimensions.
- Compare lead retention, half-face clipping, mistaken switches, temporal jerk, effective retained source pixels and seam quality against 4.0. Run device tests on actual music videos chosen by the owner (e.g. Sirra, Aeroplane), plus controlled licensed test footage.
- Benchmark on a physical Dimensity 7200 / 8 GB RAM phone: cold/warm local clip analysis time, PSS, dropped audio/video frames, thermal status, actual decoder codec and sustained background preparation. The 5–10s analysis and <325MB incremental RAM budgets are goals, not verified results.
- Fullscreen landscape-to-portrait necessarily discards pixels. Source Boost can improve effective crop resolution but cannot invent detail. Advanced pose is not person re-identification across cuts. UI composition is estimated, not artistic identity recognition. Predictive work is best effort; network/provider availability and cancellation are expected.

## AI-assisted segment selection

After classical musical and visual screening, compare up to two low-resolution finalists (three in Cinematic mode) using fresh AI lead observations. Score lead persistence, face visibility, confidence, prominence, portrait crop feasibility, within-shot switch stability and optional pose evidence. No-person scenes remain neutral; a failed inference or incomplete shortlist retains the classical winner, and its clip uses the older cache key rather than being mislabeled as AI-ranked. Fast, Balanced and Cinematic modes use at most 10, 14 and 18 analysis samples per finalist, within a shared 24-second refinement budget; the winning clip still receives full framing analysis at its source resolution. AI-selected video cache keys are versioned by engine mode. The ranker preserves musical relevance, seam, clarity, visible-frame and cut penalties. This does not recognize artist identity or measure semantic aesthetics.
