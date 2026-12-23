# On-device AI model

ScamGuard's **Try a sample** checker uses GLiClass-Edge v3.0 through LiteRT. The model and tokenizer are packaged in the APK; on first use they are copied to the app's private storage and verified against SHA-256 digests. It runs with LiteRT's CPU backend. The entered sample stays on the phone and is not stored or sent to a service.

The classifier compares a message with five candidate labels: scam pressure, secrecy pressure, requests for personal photos, pressure to move to a private chat or meet, and everyday conversation. The UI reports the closest label and its relative softmax score. This is not a calibrated probability and is not evidence that a message is safe or unsafe. The result does not trigger the screen-monitoring alert list or any device action.

## Scope and limits

- GLiClass-Edge is an English zero-shot classifier with 32.7 million parameters. It was trained on general logical/classification data, not grooming or child-safety data.
- Its model card reports an F1 of 0.5623 on a generic spam benchmark and an average of 0.4900 across the listed generic benchmarks. These are not child-safety measurements.
- The LiteRT conversion's Android sample was checked on a Galaxy S26. Other Android devices and sustained use were not measured.
- This APK includes only the 128-token, float16-weight graph to reduce download size. The upstream conversion reports two near-tie label changes on 2 of 552 generic parity examples for this graph format.
- Longer inputs are rejected instead of silently truncated. The model is advisory and is not used by the live screen-check service.

## Provenance and license

- LiteRT model and Android host sample: [litert-community/GLiClass-Edge-v3.0-LiteRT](https://huggingface.co/litert-community/GLiClass-Edge-v3.0-LiteRT), revision `14dcd2d1dac1913d3d2427c78ff22f92e8fd617c`.
- Source checkpoint: [knowledgator/gliclass-edge-v3.0](https://huggingface.co/knowledgator/gliclass-edge-v3.0), revision `df03993a2ed98e5e4a0d2dd7efbbd105abe874cf`.
- Model and adapted host sources are Apache-2.0. The encoder's MIT license and other retained upstream notices are included under `third_party/gliclass/licenses/` and in the APK assets.
- The adapted Kotlin host files are in `app/src/main/java/org/scamguard/kids/ai/`.
