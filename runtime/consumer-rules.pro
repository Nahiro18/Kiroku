# Keep the reflection target names the adapter resolves at runtime.
-keep class com.universalruntime.adapter.UpstreamLogForwarder { *; }
-keepclassmembers class com.universalruntime.adapter.UpstreamLogForwarder {
    public void logFromHost(java.lang.String, java.lang.String, java.lang.String);
}
