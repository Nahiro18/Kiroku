package io.chibi.bridge.loader

import androidx.core.content.FileProvider

/**
 * FileProvider subclass used to hand a downloaded runtime host APK to the package installer.
 *
 * The bridge SDK manifest registers this class instead of `androidx.core.content.FileProvider`
 * directly, so a host app that already declares the stock provider under a different authority
 * does not collide with it during manifest merging. `FileProvider.getUriForFile` works unchanged
 * because it looks the authority up on the registered provider.
 */
class ChibiHostFileProvider : FileProvider()
