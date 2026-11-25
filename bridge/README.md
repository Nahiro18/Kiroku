# KirokuExtensionRuntimeBridge (vendored SDK)

These two modules are a copy of the client half of
[rho0908A/KirokuExtensionRuntimeBridge](https://github.com/rho0908A/KirokuExtensionRuntimeBridge):

| Module | Contents |
| --- | --- |
| `bridge-ipc` | AIDL contract, protocol constants and the unified extension models |
| `bridge-sdk` | `KirokuRuntimeBridge`: connect, list/install extensions, search, details, episodes, streams, events |

They are vendored instead of pulled in as a composite build so the app builds with its own
Android Gradle Plugin and Kotlin versions, and so CI needs no extra checkout or AAR artifacts.

Only the build files differ from upstream: they use Kiroku's plugin declaration style, compile
against `compileSdk 36`, drop the publishing configuration, and replace the placeholder
`consumer-rules.pro` files with real keep rules. `src/` is unchanged and can be refreshed with:

```bash
git clone https://github.com/rho0908A/KirokuExtensionRuntimeBridge.git /tmp/bridge
cp -r /tmp/bridge/bridge-ipc/src bridge/bridge-ipc/
cp -r /tmp/bridge/bridge-sdk/src bridge/bridge-sdk/
```

The extension runtime itself is a separate APK (`io.kiroku.runtime.host`). Kiroku only links the
SDK; it never loads extension code in its own process.
