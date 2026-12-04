# face_embedder.tflite — provenance notice

**Model**: MobileFaceNet (modified MobileNetV2, depthwise separable convolutions).
Input `[1, 112, 112, 3]` float32, output `[1, 192]` float32 named `embeddings`. No TFLite Model
Metadata is embedded, so it's loaded with a raw `org.tensorflow.lite.Interpreter`
(`FaceEmbeddingEngine`), not MediaPipe's `ImageEmbedder` task.

**Source**: fetched from
https://github.com/MCarlomagno/FaceRecognitionAuth/blob/master/assets/mobilefacenet.tflite
(repo code: BSD-3-Clause). That repo attaches no license/attribution to the model file itself, and
traces to the wider lineage of https://github.com/sirius-ai/MobileFaceNet_TF (Apache-2.0 training
*code*), which recommends training on **MS1M-refine-v2** — a refined cut of **MS-Celeb-1M**, the
Microsoft face dataset Microsoft quietly took down in 2019 after reporting found it scraped faces
without consent. The Apache-2.0 license covers the training code, not the training data's
provenance.

**Status: known compliance gap, not resolved.** This was flagged to the product owner before
bundling: there is no small, freely-redistributable, on-device face-embedding model in general
circulation today with clean consent provenance — MS-Celeb-1M, VGGFace2, and CASIA-WebFace all
share this problem, and VGGFace2 is additionally non-commercial-only by its own terms. The decision
was to ship this model now to get the feature working end-to-end, and revisit before the app is
distributed to any user beyond this development install. **Do not remove this notice or treat this
model as cleared for release without redoing this check.**
