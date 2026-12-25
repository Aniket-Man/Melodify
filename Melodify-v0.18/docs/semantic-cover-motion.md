# Semantic cover motion 2

One decoded image is the render source, including the existing artwork's edges. No external animation is substituted. CoverDepth analyzes a 504px copy once; the SHA-256 of sampled pixels and original dimensions prevents URL-only stale hits. A bounded LRU retains eight masks; the versioned 16 MiB atomic PNG recipe cache retains masks and focus only. A missing or invalid recipe is rebuilt; failed inference leaves the existing artwork still. Background preparation reads only already cached next-track artwork and yields to loop preparation.

The pinned MediaPipe Selfie Multiclass model provides six pixel categories. The existing local person/face detector corroborates hair and garment regions. Skin, accessories, OCR text boxes, face regions, uncertain body matches and outer edges are protected. Depth and local texture guide conservative atmospheric or water-like deformation and glow; these are procedural cues, not a trained scene classifier. Latin and Devanagari OCR use bundled ML Kit. Bengali and other scripts rely on conservative region/edge protection and are not OCR verified.

The motion atlas encodes strength, family and luminance. It is sampled as raw data and feathered inward at region boundaries. The renderer uses a periodic 10-second phase with different bounded wind, cloth, ripple and atmosphere trajectories, never changes cover camera position, and rejects cross-family samples. No generated clip or per-frame inference is required; Android 13+ uses AGSL, older devices keep the original still. On-device test fixtures are synthetic and a public-domain NASA astronaut image. Real album art quality and Dimensity 7200 timings must be measured separately.

Sources:
- https://developers.google.com/edge/mediapipe/solutions/vision/image_segmenter
- https://huggingface.co/litert-community/MediaPipe-ImageSegmenter-Selfie-Multiclass
- https://developers.google.com/ml-kit/vision/text-recognition/v2/android
- https://developer.android.com/reference/android/graphics/RuntimeShader
