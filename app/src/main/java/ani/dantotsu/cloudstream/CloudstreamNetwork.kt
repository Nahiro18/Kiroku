package ani.dantotsu.cloudstream

import com.lagradost.cloudstream3.app
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.OkHttpClient
import uy.kohesive.injekt.injectLazy

/**
 * Prepares the Cloudstream networking singleton for this app.
 *
 * Cloudstream's `app` helper is created by the library, but the official app gives it its OkHttp
 * client at start-up. The plugins call `app.get(...)`, so it must share our client (cookies,
 * DNS, user agent) instead of an empty default one.
 */
object CloudstreamNetwork {

    private val networkHelper: NetworkHelper by injectLazy()

    val client: OkHttpClient get() = networkHelper.client

    @Volatile
    private var prepared = false

    fun prepare() {
        if (prepared) return
        synchronized(this) {
            if (prepared) return
            app.baseClient = client
            prepared = true
        }
    }
}
