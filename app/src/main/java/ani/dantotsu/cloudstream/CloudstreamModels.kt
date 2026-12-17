package ani.dantotsu.cloudstream

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The repository manifest of the Cloudstream ecosystem (repo.json).
 *
 * This is the same shape the official app reads, so existing repositories work unchanged.
 */
@Serializable
data class CloudstreamRepository(
    @SerialName("iconUrl") val iconUrl: String? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("description") val description: String? = null,
    @SerialName("manifestVersion") val manifestVersion: Int = 1,
    @SerialName("pluginLists") val pluginLists: List<String> = emptyList(),
)

/** One entry of a plugins.json list, i.e. one installable .cs3 plugin. */
@Serializable
data class CloudstreamPlugin(
    @SerialName("url") val url: String,
    @SerialName("name") val name: String,
    @SerialName("internalName") val internalName: String,
    @SerialName("version") val version: Int = 0,
    @SerialName("apiVersion") val apiVersion: Int = 1,
    @SerialName("status") val status: Int = 1,
    @SerialName("authors") val authors: List<String> = emptyList(),
    @SerialName("description") val description: String? = null,
    @SerialName("language") val language: String? = null,
    @SerialName("iconUrl") val iconUrl: String? = null,
    @SerialName("repositoryUrl") val repositoryUrl: String? = null,
    @SerialName("tvTypes") val tvTypes: List<String> = emptyList(),
    @SerialName("fileHash") val fileHash: String? = null,
    @SerialName("fileSize") val fileSize: Long? = null,
)

/** A plugin that is downloaded and loaded from this device. */
@Serializable
data class CloudstreamInstalledPlugin(
    val internalName: String,
    val name: String,
    val version: Int,
    val repositoryUrl: String,
    val pluginUrl: String? = null,
    val iconUrl: String? = null,
    val language: String? = null,
    val description: String? = null,
    val filePath: String,
    val fileHash: String? = null,
)

/** A plugin of a repository, together with the repository that offers it. */
data class CloudstreamPluginEntry(
    val plugin: CloudstreamPlugin,
    val repositoryUrl: String,
    val repositoryName: String,
) {
    val key: String get() = "$repositoryUrl|${plugin.internalName}"
}

/** The two extension ecosystems the Extensions screen can show. */
enum class ExtensionPlatform(val id: String) {
    ANIYOMI("aniyomi"),
    CLOUDSTREAM("cloudstream");

    companion object {
        fun fromId(id: String?): ExtensionPlatform =
            entries.firstOrNull { it.id == id } ?: ANIYOMI
    }
}
