package com.universalruntime.sdk

import com.universalruntime.core.error.RuntimeFailure
import com.universalruntime.core.model.RuntimeInfo

/** Observable lifecycle of a [UniversalExtensionRuntime]. */
sealed interface RuntimeState {

    /** No runtime loaded. */
    data object Disconnected : RuntimeState

    /** Resolving, downloading or verifying the upstream artifact. */
    data class Preparing(
        val stage: String,
        /** 0..1 when the download reports a content length, otherwise `null`. */
        val progress: Float? = null,
    ) : RuntimeState

    /** DexClassLoader is loading the upstream host and running its `initialize`. */
    data object LoadingHost : RuntimeState

    /** Upstream runtime is loaded and ready to execute extensions. */
    data class Ready(val info: RuntimeInfo) : RuntimeState

    /** Connection failed. The failure is also returned/thrown from `connect()`. */
    data class Failed(val failure: RuntimeFailure) : RuntimeState

    val isReady: Boolean get() = this is Ready
}
