# The SDK talks to the runtime over Binder and deserializes its payloads reflectively.
-keep class io.kiroku.runtime.bridge.** { *; }
