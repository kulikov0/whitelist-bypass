package wlp.car.wlp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HubCallClientTest {
    @Test
    fun parsesLinkOn200() = runBlocking {
        val client =
            HubCallClient(
                subId = "admin-car",
                transport = HubCallTransport { """{"ok":true,"link":"https://vk.com/call/x"}""" toPair 200 },
                waitLimitMs = 1_000,
                pauseMs = 10,
            )
        assertEquals("https://vk.com/call/x", client.create())
    }

    @Test
    fun throwsMissingOn404() {
        val client =
            HubCallClient(
                subId = "admin-car",
                transport = HubCallTransport { "{}" toPair 404 },
            )
        try {
            client.requestOnce()
            fail("expected Missing")
        } catch (_: HubCallError.Missing) {
        }
    }

    @Test
    fun throwsSessionOn409() {
        val client =
            HubCallClient(
                subId = "admin-car",
                transport = HubCallTransport { "{}" toPair 409 },
            )
        try {
            client.requestOnce()
            fail("expected Session")
        } catch (_: HubCallError.Session) {
        }
    }

    @Test
    fun retriesUntilLink() = runBlocking {
        var n = 0
        val client =
            HubCallClient(
                subId = "admin-car",
                transport =
                    HubCallTransport {
                        n++
                        if (n < 3) {
                            """{"ok":true}""" toPair 200
                        } else {
                            """{"ok":true,"link":"https://vk.com/call/y"}""" toPair 200
                        }
                    },
                waitLimitMs = 5_000,
                pauseMs = 10,
            )
        assertEquals("https://vk.com/call/y", client.create())
        assertTrue(n >= 3)
    }

    private infix fun String.toPair(code: Int): Pair<Int, String> = code to this
}
