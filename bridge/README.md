# ChibiExtensionRuntimeBridge (vendored client)

Source of `bridge-models`, `bridge-api`, `runtime-loader` and `bridge-sdk`, copied verbatim from
[saizenasato/ChibiExtensionRuntimeBridge](https://github.com/saizenasato/ChibiExtensionRuntimeBridge)
(GPL-3.0, see `LICENSE` and `NOTICE`).

Only the modules the client needs are vendored. The runtime host APK itself
(`io.chibi.runtimehost`), the extension backends and the JavaScript/runtime-host modules are *not*
part of this app: they are installed on the device as a separate APK
(<https://github.com/saizenasato/ChibiExtensionRuntimeBridge/releases/latest>) and extension code
runs only inside that process.

Changes from upstream:

* `*.gradle.kts` build files are replaced with Groovy build files matching Kiroku's plugin style
  (`compileSdk 36`, `minSdk 26`, JVM 17), and `bridge-models` is an Android library instead of a
  JVM module;
* versions are aligned with the ones Kiroku already resolves (`kotlinx-serialization-json` 1.11.0,
  `kotlinx-coroutines` 1.10.2, `androidx.core:core-ktx` 1.13.1);
* sources (`src/`) are untouched.
