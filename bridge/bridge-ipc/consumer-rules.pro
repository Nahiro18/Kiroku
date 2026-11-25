# Protocol models are decoded by field name (kotlinx.serialization) and the AIDL stubs are
# looked up reflectively by Binder, so release builds must not rename or strip them.
-keep class io.kiroku.runtime.ipc.** { *; }
