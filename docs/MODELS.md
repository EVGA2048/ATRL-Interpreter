# Model and runtime manifest

sherpa-onnx v2.0.3 / Whisper Base INT8 / SenseVoice INT8 / T-one CTC / Silero VAD.

Run `scripts/fetch-models.sh` to download and verify the artifacts.

| File | SHA-256 |
|:--|:--|
| `sherpa-onnx-2.0.3.aar` | `4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50` |
| `base-decoder.int8.onnx` | `9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d` |
| `base-encoder.int8.onnx` | `0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11` |
| `base-tokens.txt` | `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126` |
| `sensevoice-tokens.txt` | `f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc` |
| `sensevoice.int8.onnx` | `12ca1a2ae7ecf3e0019ef2822307ee0b5cadc9196569e379b4c4026f8205276d` |
| `silero_vad.onnx` | `9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6` |
| `tone-ru.onnx` | `5ded080e2a6c86ecc11bcb0902d77524eb3e8b0844cb0c0754347f5aafb4dabc` |
| `tone-ru-tokens.txt` | `27f7b3ba2096c572375fba1a6b29af1f80d86e08a329940612908112695f97e0` |
| `ced-tiny.int8.onnx` | `73aa22e783115f6a4ae169b36089907e07d0fd44795595eddea9c1bfc74cc945` |
| `ced-labels.csv` | `cdd1049833c4b86127c2773ac0d14a2754b6a6d0d1798002ed5c66e699708429` |

CED Tiny INT8: experimental audio tagging, exported by sherpa-onnx from [CED](https://github.com/RicherMans/CED). The upstream CED-Tiny model card lists Apache-2.0 for the weights. See [third-party notices](licenses/NOTICE.md). The bundled ONNX Runtime 1.28.2 library matches the pinned Android dependency archive; its build commit 33ca962 license and third-party notices are included in docs/licenses and APK assets.
