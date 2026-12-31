package com.v2ray.ang.amelia

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonParser
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.core.CoreOutboundBuilder
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.SocksFmt
import com.v2ray.ang.fmt.VlessFmt
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.JsonUtil
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import libv2ray.CoreCallbackHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class XrayOutboundDeviceTest {
    @Test fun previousBase64ProfileSurvivesImportStartupAndDelayCheck() {
        val raw = """{"inbounds":[],"outbounds":[{"protocol":"socks","tag":"old","settings":{
            "servers":[{"address":"127.0.0.1","port":1080,"users":[{"user":"a","pass":"p"},{"user":"b","pass":"q"}]},
                       {"address":"127.0.0.1","port":1081}]}}],"routing":{"rules":[]},"dns":{"servers":["localhost"]}}"""
        val group = java.util.UUID.randomUUID().toString()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        try {
            val encoded = Base64.encodeToString(raw.toByteArray(), Base64.NO_WRAP)
            assertEquals(1, AngConfigManager.importBatchConfig(encoded, group, true).first)
            val guid = MmkvManager.decodeServerList(group).single()
            assertEquals("127.0.0.1", MmkvManager.decodeServerConfig(guid)?.server)
            val normal = CoreConfigManager.getV2rayConfig(context, guid)
            val delay = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
            for (config in listOf(normal, delay)) {
                assertTrue(config.errorMessage, config.status)
                val root = JsonParser.parseString(config.content).asJsonObject
                val outbounds = root.getAsJsonArray("outbounds")
                assertEquals(3, outbounds.size())
                assertEquals("b", outbounds[1].asJsonObject.getAsJsonObject("settings")["user"].asString)
                assertEquals("localhost", root.getAsJsonObject("dns").getAsJsonArray("servers")[0].asString)
            }
            assertEquals(raw, MmkvManager.decodeServerRaw(guid))
        } finally {
            MmkvManager.removeServers(MmkvManager.decodeServerList(group).toList(), group)
        }
    }

    @Test fun generatorsAndRealCoreLoopback() {
        CoreNativeManager.initCoreEnv(InstrumentationRegistry.getInstrumentation().targetContext)
        val version = CoreNativeManager.getLibVersion()
        assertTrue(version, version.contains("Xray-core v"))
        // A library-only release can have a different tag from its bundled Xray.
        if (BuildConfig.XRAY_TAG in setOf("v26.12.22", "v26.12.31")) {
            assertEquals(version, BuildConfig.XRAY_TAG.removePrefix("v"), AmeliaVersions.parseXray(version))
        }
        val id = "3931fbf9-da57-428e-aff4-86a73c683a63"
        val profiles = listOf(
            requireNotNull(VlessFmt.parse("vless://$id@127.0.0.1:443?type=xhttp&path=%2Fold&mode=auto&encryption=none")),
            requireNotNull(SocksFmt.parse("socks://name:pass@127.0.0.1:1080")),
            ProfileItem(configType = EConfigType.VMESS, password = id, method = "auto"),
            ProfileItem(configType = EConfigType.HTTP, username = "name", password = "pass"),
            ProfileItem(configType = EConfigType.TROJAN, password = "pass"),
            ProfileItem(configType = EConfigType.SHADOWSOCKS, password = "pass", method = "aes-128-gcm"),
            ProfileItem(configType = EConfigType.HYSTERIA2, password = "pass", security = "tls", sni = "example.test"),
            ProfileItem(configType = EConfigType.WIREGUARD, secretKey = "sample", publicKey = "sample")
        )
        val nodes = profiles.mapIndexed { index, profile ->
            profile.server = "127.0.0.1"
            profile.serverPort = profile.serverPort ?: "443"
            val node = requireNotNull(CoreOutboundBuilder.convert(profile))
            node.tag = "test-$index"
            val settings = JsonParser.parseString(JsonUtil.toJson(node)).asJsonObject.getAsJsonObject("settings")
            assertTrue(node.protocol, listOf("servers", "vnext", "users").none { settings.has(it) })
            if (profile.configType != EConfigType.WIREGUARD) assertEquals("127.0.0.1", settings["address"].asString)
            node
        }
        assertEquals(id, nodes[0].settings?.id)
        assertEquals("/old", nodes[0].streamSettings?.xhttpSettings?.path)
        assertEquals("name", nodes[1].settings?.user)
        assertEquals("pass", nodes[1].settings?.pass)
        assertEquals(1, nodes.last().settings?.peers?.size)

        // Terminate SOCKS and HTTP on the same local socket. Nothing leaves the emulator.
        val count = AtomicInteger()
        val executor = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { listener ->
                val responder = executor.submit {
                    while (!listener.isClosed) {
                        val peer = try { listener.accept() } catch (e: java.net.SocketException) {
                            if (listener.isClosed) break else throw e
                        }
                        peer.use {
                            it.soTimeout = 5000
                            val input = DataInputStream(it.getInputStream())
                            val output = it.getOutputStream()
                            check(input.readUnsignedByte() == 5)
                            input.readFully(ByteArray(input.readUnsignedByte()))
                            output.write(byteArrayOf(5, 0))
                            val header = ByteArray(4)
                            input.readFully(header)
                            check(header[1].toInt() == 1)
                            val size = when (header[3].toInt()) {
                                1 -> 4
                                3 -> input.readUnsignedByte()
                                4 -> 16
                                else -> error("Invalid address type")
                            }
                            input.readFully(ByteArray(size + 2))
                            output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 80))
                            val request = input.bufferedReader()
                            check(request.readLine().startsWith("GET /probe "))
                            while (!request.readLine().isNullOrEmpty()) { }
                            count.incrementAndGet()
                            output.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                    }
                }
                val socks = requireNotNull(SocksFmt.parse("socks://127.0.0.1:${listener.localPort}"))
                val first = requireNotNull(CoreOutboundBuilder.convert(socks))
                val config = JsonUtil.toJson(mapOf("outbounds" to listOf(first) + nodes.dropLast(1)))
                val url = "http://127.0.0.1:80/probe"
                val (delay, error) = CoreNativeManager.measureOutboundDelayDetailed(config, url)
                assertTrue(error, delay >= 0 && count.get() > 0)
                val before = count.get()
                val controller = CoreNativeManager.newCoreController(object : CoreCallbackHandler {
                    override fun startup() = 0L
                    override fun shutdown() = 0L
                    override fun onEmitStatus(l: Long, s: String?) = 0L
                })
                try {
                    controller.startLoop(JsonUtil.toJson(mapOf("outbounds" to listOf(first))), 0)
                    assertTrue(controller.measureDelay(url, CoreNativeManager.DELAY_TIMEOUT_SECONDS) >= 0)
                    assertTrue(count.get() > before)
                } finally {
                    controller.stopLoop()
                }
                listener.close()
                responder.get(5, TimeUnit.SECONDS)
            }
        } finally {
            executor.shutdownNow()
        }
    }
}
