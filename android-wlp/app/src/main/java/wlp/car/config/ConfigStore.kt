package wlp.car.config

import java.io.File
import wlp.car.hub.HubClient

enum class ConfigSource {
    HUB,
    CACHE,
    BUNDLE,
}

data class ResolvedConfig(
    val clientConf: String,
    val proxyRoutes: String,
    val source: ConfigSource,
)

fun interface AssetReader {
    fun read(name: String): String?
}

class ConfigStore(
    private val hub: HubClient,
    private val cacheDir: File,
    private val assets: AssetReader,
    private val slug: String,
    private val baseUrl: String = "https://ruserverhub.ru",
) {
    private val confUrl get() = "$baseUrl/network/clients/$slug.conf"
    private val routesUrl get() = "$baseUrl/network/clients/proxy-routes.txt"
    private val cacheConf get() = File(cacheDir, "client.conf")
    private val cacheRoutes get() = File(cacheDir, "proxy-routes.txt")

    fun local(): ResolvedConfig? {
        val cachedConf = cacheConf.takeIf { it.isFile }?.readText()
        val cachedRoutes = cacheRoutes.takeIf { it.isFile }?.readText()
        if (!cachedConf.isNullOrBlank() && !cachedRoutes.isNullOrBlank()) {
            return ResolvedConfig(cachedConf, cachedRoutes, ConfigSource.CACHE)
        }
        val bundledConf = assets.read("bundled/client.conf")
        val bundledRoutes = assets.read("bundled/proxy-routes.txt")
        if (!bundledConf.isNullOrBlank() && !bundledRoutes.isNullOrBlank()) {
            return ResolvedConfig(bundledConf, bundledRoutes, ConfigSource.BUNDLE)
        }
        return null
    }

    suspend fun resolve(preferLocal: Boolean = false): ResolvedConfig {
        if (preferLocal) {
            local()?.let { return it }
        }
        val hubConf = hub.fetchText(confUrl)
        val hubRoutes = hub.fetchText(routesUrl)
        if (!hubConf.isNullOrBlank() && !hubRoutes.isNullOrBlank()) {
            cacheDir.mkdirs()
            cacheConf.writeText(hubConf)
            cacheRoutes.writeText(hubRoutes)
            return ResolvedConfig(hubConf, hubRoutes, ConfigSource.HUB)
        }
        return local() ?: throw IllegalStateException("no config")
    }
}
