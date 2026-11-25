dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
rootProject.name = "Dantotsu"
include(":app")

// KirokuExtensionRuntimeBridge SDK and IPC contract (vendored, see bridge/README.md).
include(":bridge-ipc")
include(":bridge-sdk")
project(":bridge-ipc").projectDir = file("bridge/bridge-ipc")
project(":bridge-sdk").projectDir = file("bridge/bridge-sdk")
