package com.v2ray.ang.amelia

import com.google.gson.JsonParser
import com.v2ray.ang.fmt.CustomFmt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class LegacyOutboundTest {
    private val raw = """
        {"remarks":"Previous","inbounds":[{"protocol":"socks","settings":{"accounts":[{"user":"a","pass":"b"}]}}],
         "dns":{"servers":["localhost"]},
         "outbounds":[
          {"tag":"proxy","protocol":"vless","settings":{"vnext":[
            {"address":"a.test","port":443,"users":[{"id":"a","flow":"xtls-rprx-vision"},{"id":"b"}]},
            {"address":"b.test","port":444,"users":[{"id":"c"}]}]},
           "streamSettings":{"network":"xhttp","xhttpSettings":{"path":"/old","extra":{"xPaddingBytes":"1-2"}},
             "security":"reality","realitySettings":{"serverName":"example.test"}}},
          {"tag":"s","protocol":"socks","settings":{"servers":[
            {"address":"d.test","port":1080,"users":[{"user":"x","pass":"one"},{"user":"y","pass":"two"}]},
            {"address":"e.test","port":1081}]}},
          {"tag":"direct","protocol":"freedom"}],
         "routing":{"rules":[{"type":"field","network":"udp","outboundTag":"s"},
                             {"type":"field","ip":["127.0.0.1"],"outboundTag":"direct"}]}}
    """.trimIndent()

    @Test fun previousCustomImportAndRuntimeKeepAllEndpointsAndTransport() {
        val profile = CustomFmt.parse(raw)
        assertEquals("a.test", profile.server)
        assertEquals("443", profile.serverPort)
        val old = JsonParser.parseString(raw).asJsonObject
        val result = CustomFmt.normalizeOutbounds(old.deepCopy())
        val nodes = result.getAsJsonArray("outbounds").map { it.asJsonObject }
        assertEquals(7, nodes.map { it["tag"].asString }.distinct().size)
        val flat = nodes.take(6).map { it.getAsJsonObject("settings") }
        assertTrue(flat.none { it.has("users") || it.has("vnext") || it.has("servers") })
        assertEquals(listOf("a", "b", "c"), flat.take(3).map { it["id"].asString })
        assertEquals("xtls-rprx-vision", flat[0]["flow"].asString)
        assertEquals("b.test", flat[2]["address"].asString)
        assertEquals(listOf("one", "two"), flat.slice(3..4).map { it["pass"].asString })
        assertFalse(flat[5].has("user"))
        assertEquals(1081, flat[5]["port"].asInt)
        assertTrue(nodes.take(3).all { it["streamSettings"] == old.getAsJsonArray("outbounds")[0].asJsonObject["streamSettings"] })
        assertEquals(old["dns"], result["dns"])
        assertEquals(old["inbounds"], result["inbounds"])
        val rules = result.getAsJsonObject("routing").getAsJsonArray("rules")
        assertEquals(3, rules.size())
        assertEquals("direct", rules[1].asJsonObject["outboundTag"].asString)
        assertEquals("s-amelia-group", rules[0].asJsonObject["balancerTag"].asString)
        assertEquals("proxy-amelia-group", rules[2].asJsonObject["balancerTag"].asString)
        assertEquals(result, CustomFmt.normalizeOutbounds(result.deepCopy()))
    }

    @Test fun noSelectorCanCaptureUnrelatedTags() {
        val config = JsonParser.parseString(raw.replace("\"direct\"", "\"proxy-amelia-1\"")).asJsonObject
        val result = CustomFmt.normalizeOutbounds(config)
        val nodes = result.getAsJsonArray("outbounds")
        assertEquals(nodes.size(), nodes.map { it.asJsonObject["tag"].asString }.distinct().size)
        assertTrue(result.getAsJsonObject("routing").getAsJsonArray("balancers").none {
            it.asJsonObject.getAsJsonArray("selector")[0].asString == "proxy"
        })
    }

    @Test fun otherRemovedFormatsAndUntouchedProtocols() {
        for (protocol in listOf("vmess", "http", "trojan", "shadowsocks")) {
            val key = if (protocol == "vmess") "vnext" else "servers"
            val config = JsonParser.parseString("""
                {"outbounds":[{"protocol":"$protocol","settings":{"$key":[{"address":"localhost",
                  "port":443,"password":"test","users":[{"id":"one","level":4}]}]}},
                  {"protocol":"custom","settings":{"servers":[1,2]}}]}
            """).asJsonObject
            val out = CustomFmt.normalizeOutbounds(config).getAsJsonArray("outbounds")
            val settings = out[0].asJsonObject.getAsJsonObject("settings")
            assertEquals("test", settings["password"].asString)
            assertEquals(4, settings["level"].asInt)
            assertFalse(settings.has(key))
            assertTrue(out[1].asJsonObject.getAsJsonObject("settings").has("servers"))
        }
    }

    @Test
    fun invalidEmptyGroupCannotSilentlyRemoveAnOutbound() {
        assertThrows(IllegalArgumentException::class.java) {
            CustomFmt.normalizeOutbounds(JsonParser.parseString(
                """{"outbounds":[{"protocol":"socks","settings":{"servers":[]}}]}"""
            ).asJsonObject)
        }
    }
}
