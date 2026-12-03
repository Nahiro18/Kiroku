dependencyResolutionManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        maven("https://jitpack.io")
    }
}
rootProject.name = "Dantotsu"
include(":app")

// Kotlin SDK for the AnymeX extension runtime (generated from
// https://github.com/saizenasato/universal-anymex-kotlin by tools/sync_kiroku.py, see
// runtime/README.generated.md). Extension code runs inside the unmodified upstream runtime that
// this module loads in-process; there is no second runtime and no separate runtime APK.
include(":runtime-sdk")
project(":runtime-sdk").projectDir = file("runtime")
