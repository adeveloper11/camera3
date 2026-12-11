# Third-party assets

`app/src/main/assets/selfie_segmentation.tflite` is MediaPipe's Selfie Segmentation model
(from the `mediapipe` 0.10.18 Python wheel, `mediapipe/modules/selfie_segmentation/`),
licensed under Apache 2.0. See `MEDIAPIPE_LICENSE.txt`.

It was modified with `tools/convert_selfie_model.py`: the MediaPipe-only custom op
`Convolution2DTransposeBias` was replaced by the builtin `TRANSPOSE_CONV` (stride 2, SAME, with bias)
so it runs on the stock TensorFlow Lite runtime. The converted model's output matches the original
to within 7.4e-4 on the test inputs.

Input: 1x256x256x3 float32 RGB in [0,1]. Output: 1x256x256x1 float32 person probability.
