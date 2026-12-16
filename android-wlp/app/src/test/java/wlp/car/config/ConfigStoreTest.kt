package wlp.car.config

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import wlp.car.hub.HubClient

class ConfigStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun hubWinsOverCacheAndBundle() = runBlocking {
        val hub = FakeHub(
            mapOf(
                "https://ruserverhub.ru/network/clients/admin-car.conf" to "CONF_HUB",
                "https://ruserverhub.ru/network/clients/proxy-routes.txt" to "ROUTES_HUB",
            )
        )
        val cache = tmp.newFolder("cache")
        File(cache, "client.conf").writeText("CONF_CACHE")
        File(cache, "proxy-routes.txt").writeText("ROUTES_CACHE")
        val store = ConfigStore(hub, cache, FakeAssets("CONF_BUNDLE", "ROUTES_BUNDLE"), "admin-car")
        val r = store.resolve()
        assertEquals("CONF_HUB", r.clientConf)
        assertEquals("ROUTES_HUB", r.proxyRoutes)
        assertEquals(ConfigSource.HUB, r.source)
        assertEquals("CONF_HUB", File(cache, "client.conf").readText())
    }

    @Test
    fun cacheWhenHubFails() = runBlocking {
        val cache = tmp.newFolder("cache2")
        File(cache, "client.conf").writeText("CONF_CACHE")
        File(cache, "proxy-routes.txt").writeText("ROUTES_CACHE")
        val store = ConfigStore(FakeHub(emptyMap()), cache, FakeAssets("CONF_BUNDLE", "ROUTES_BUNDLE"), "admin-car")
        val r = store.resolve()
        assertEquals("CONF_CACHE", r.clientConf)
        assertEquals(ConfigSource.CACHE, r.source)
    }

    @Test
    fun preferLocalSkipsHubSoTunnelCanStartOnWhitelist() = runBlocking {
        val hub = CountingHub()
        val store = ConfigStore(
            hub,
            tmp.newFolder("cache-local"),
            FakeAssets("CONF_BUNDLE", "ROUTES_BUNDLE"),
            "admin-car",
        )
        val r = store.resolve(preferLocal = true)
        assertEquals(ConfigSource.BUNDLE, r.source)
        assertEquals("CONF_BUNDLE", r.clientConf)
        assertEquals(0, hub.calls)
    }

    @Test
    fun bundleWhenNoHubNoCache() = runBlocking {
        val store = ConfigStore(
            FakeHub(emptyMap()),
            tmp.newFolder("cache3"),
            FakeAssets("CONF_BUNDLE", "ROUTES_BUNDLE"),
            "admin-car",
        )
        val r = store.resolve()
        assertEquals("CONF_BUNDLE", r.clientConf)
        assertEquals("ROUTES_BUNDLE", r.proxyRoutes)
        assertEquals(ConfigSource.BUNDLE, r.source)
    }
}

private class FakeHub(private val map: Map<String, String>) : HubClient {
    override fun fetchText(url: String): String? = map[url]
}

private class CountingHub : HubClient {
    var calls = 0
    override fun fetchText(url: String): String? {
        calls += 1
        return null
    }
}

private class FakeAssets(
    private val conf: String,
    private val routes: String,
) : AssetReader {
    override fun read(name: String): String? = when (name) {
        "bundled/client.conf" -> conf
        "bundled/proxy-routes.txt" -> routes
        else -> null
    }
}
