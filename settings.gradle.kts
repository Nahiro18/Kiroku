dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
rootProject.name = "Dantotsu"
include(":app")

// ChibiExtensionRuntimeBridge client: models, IPC contract, host loader and SDK (vendored, see
// bridge/README.md). The runtime host itself is a separate APK on the device.
include(":bridge-models")
include(":bridge-api")
include(":runtime-loader")
include(":bridge-sdk")
project(":bridge-models").projectDir = file("bridge/bridge-models")
project(":bridge-api").projectDir = file("bridge/bridge-api")
project(":runtime-loader").projectDir = file("bridge/runtime-loader")
project(":bridge-sdk").projectDir = file("bridge/bridge-sdk")
