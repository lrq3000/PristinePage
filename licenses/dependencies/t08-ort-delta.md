# ONNX Runtime Android 1.32.0 — standard-runtime notice delta

This file supplements, and does not rewrite, the historical dependency inventory in `inventory.json`, `snapshot.json` and `notices/`. It records the approved T-08 runtime moving from the debug configuration into the standard `image-android` dependency graph for the 8 December 2026 standard-neural-UI exposure.

## Exact component

- Coordinate `com.microsoft.onnxruntime:onnxruntime-android:1.32.0`, acquired under [T-08](../../docs/specs/OPERATIONAL_PLAN.md#t-08-model-runtime-qualification).
- AAR 59,335,382 bytes, SHA-256 `8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628`; POM SHA-256 `929d24f6eb184096113b34dfcc81944492aba3ed4f49df689e49bf22e56bce37`.
- The POM declares MIT. The AAR itself carries no complete license or native notice inventory; its `META-INF` contains only Android AAR metadata. The exact upstream tagged source and notice URLs did not resolve during qualification.
- The AAR declares `INTERNET`, `ACCESS_NETWORK_STATE` and `ai.onnxruntime.TelemetryInitializer`. `image-android/src/main/AndroidManifest.xml` removes both permissions and the startup provider in every variant, and the runtime calls `setTelemetry(false)` before creating a session.

## Notice state

The native legal-notice correspondence remains **unresolved** and is preserved as recorded in [the runtime qualification](../../validation/providers/ort-docquad-qualification.md). This delta does not substitute a nearby version's notices, does not claim the native binary's complete notice set, and is not distribution clearance. A local standard/release APK may be built and tested under the current implementation authority; public redistribution, store upload or release-quality claims remain separately gated.

The dependency inventory is a historical snapshot whose counts and hashes must not be rewritten to appear as though this delta was part of the original acquisition. Final APK-specific notice and redistribution review remains open.
