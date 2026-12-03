package com.universalruntime.core.error

/** Base type for every failure the SDK reports. Never wraps upstream code silently. */
sealed class RuntimeFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {

    /** The upstream artifact (bridge APK) could not be located, downloaded or verified. */
    class ArtifactUnavailable(message: String, cause: Throwable? = null) : RuntimeFailure(message, cause)

    /** The artifact exists but failed integrity verification. */
    class ArtifactVerificationFailed(message: String, cause: Throwable? = null) : RuntimeFailure(message, cause)

    /** The upstream host class could not be loaded by the DexClassLoader. */
    class HostLoadFailed(message: String, cause: Throwable? = null) : RuntimeFailure(message, cause)

    /** The loaded host is missing calls this SDK requires (incompatible upstream version). */
    class IncompatibleUpstream(
        message: String,
        val missingCalls: List<String> = emptyList(),
    ) : RuntimeFailure(message)

    /** A call that exists in the API surface is not present in the loaded runtime. */
    class UnsupportedCapability(message: String) : RuntimeFailure(message)

    /** The upstream call itself threw. [message] is the upstream message, [cause] the upstream throwable. */
    class UpstreamCallFailed(
        val method: String,
        message: String,
        cause: Throwable? = null,
    ) : RuntimeFailure("$method failed: $message", cause)

    /** The caller supplied something the runtime cannot use (e.g. an invalid extension APK). */
    class InvalidArgument(message: String) : RuntimeFailure(message)

    /** The SDK was used while not connected. */
    class NotConnected(message: String = "Runtime is not connected. Call connect() first.") : RuntimeFailure(message)

    /** The operation was cancelled. */
    class Cancelled(message: String = "Operation cancelled") : RuntimeFailure(message)
}
