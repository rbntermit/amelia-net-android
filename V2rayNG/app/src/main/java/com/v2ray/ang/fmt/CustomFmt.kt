package com.v2ray.ang.fmt

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil

object CustomFmt : FmtBase() {
    /**
     * Xray 26.12.22 removed nested outbound settings. Expand a transient JSON tree
     * only, so saved CUSTOM profiles and their unknown extension fields survive.
     */
    internal fun normalizeOutbounds(root: JsonObject): JsonObject {
        val source = root.get("outbounds")?.takeIf { it.isJsonArray }?.asJsonArray ?: return root
        val tags = source.mapNotNull { it.asJsonObject.get("tag")?.takeUnless { tag -> tag.isJsonNull }?.asString }.toMutableSet()
        val output = JsonArray()
        source.forEachIndexed { index, element ->
            val outbound = element.asJsonObject
            val key = when (outbound.get("protocol")?.asString?.lowercase()) {
                "vless", "vmess" -> "vnext"
                "socks", "http", "trojan", "shadowsocks" -> "servers"
                else -> null
            }
            val settings = outbound.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject
            if (key == null || settings == null || !settings.has(key)) {
                output.add(outbound)
                return@forEachIndexed
            }
            val defaults = settings.deepCopy()
            val servers = defaults.remove(key).asJsonArray
            require(servers.size() > 0) { "Empty outbound server list" }
            val entries = servers.flatMap { server ->
                val base = defaults.deepCopy()
                server.asJsonObject.entrySet().forEach { (name, value) -> base.add(name, value) }
                val users = base.remove("users")?.takeUnless { it.isJsonNull }?.asJsonArray
                if (users == null || users.size() == 0) {
                    listOf(base)
                } else {
                    users.map { user ->
                        base.deepCopy().apply {
                            user.asJsonObject.entrySet().forEach { (name, value) -> add(name, value) }
                        }
                    }
                }
            }
            val tag = outbound.get("tag")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
            var prefix = tag.ifEmpty { "amelia-$index" }
            if (entries.size > 1 && tag.isEmpty()) {
                while (tags.any { it.startsWith(prefix) }) prefix += "-"
            }
            // Xray selectors match by prefix. Never pull an unrelated proxy into the group.
            if (entries.size > 1 && tags.none { it != tag && it.startsWith(prefix) }) {
                balanceGroup(root, prefix, tag, index == 0)
            }
            entries.forEachIndexed { position, flat ->
                // Do not clone the full legacy user list for every endpoint.
                val node = JsonObject()
                outbound.entrySet().forEach { (name, value) ->
                    if (name != "settings") node.add(name, value)
                }
                node.add("settings", flat)
                if (position != 0 || (tag.isEmpty() && entries.size > 1)) {
                    var candidate = "$prefix-amelia-$position"
                    while (!tags.add(candidate)) candidate += "-"
                    node.addProperty("tag", candidate)
                }
                output.add(node)
            }
        }
        root.add("outbounds", output)
        return root
    }

    private fun balanceGroup(root: JsonObject, prefix: String, tag: String, defaultRoute: Boolean) {
        val routing = root.getAsJsonObject("routing") ?: JsonObject()
        if (routing.has("script")) return
        val rules = routing.getAsJsonArray("rules") ?: JsonArray()
        val targets = rules.map { it.asJsonObject }.filter {
            tag.isNotEmpty() && it.get("outboundTag")?.asString == tag
        }
        if (!defaultRoute && targets.isEmpty()) return
        val balancers = routing.getAsJsonArray("balancers") ?: JsonArray()
        var name = "$prefix-amelia-group"
        while (balancers.any { it.asJsonObject.get("tag")?.asString == name }) name += "-"
        balancers.add(JsonObject().apply {
            addProperty("tag", name)
            add("selector", JsonArray().apply { add(prefix) })
            add("strategy", JsonObject().apply { addProperty("type", "roundRobin") })
        })
        targets.forEach {
            it.remove("outboundTag")
            it.addProperty("balancerTag", name)
        }
        if (defaultRoute) rules.add(JsonObject().apply {
            addProperty("type", "field")
            addProperty("network", "tcp,udp")
            addProperty("balancerTag", name)
        })
        routing.add("rules", rules)
        routing.add("balancers", balancers)
        root.add("routing", routing)
    }

    /**
     * Parses a JSON string into a ProfileItem object.
     *
     * @param str the JSON string to parse
     * @return the parsed ProfileItem object, or null if parsing fails
     */
    fun parse(str: String): ProfileItem {
        val config = ProfileItem.create(EConfigType.CUSTOM)

        val json = requireNotNull(JsonUtil.parseString(str))
        val fullConfig = JsonUtil.fromJson(normalizeOutbounds(json).toString(), V2rayConfig::class.java)
        val outbound = fullConfig?.getProxyOutbound()

        config.remarks = fullConfig?.remarks ?: System.currentTimeMillis().toString()
        config.server = outbound?.getServerAddress()
        config.serverPort = outbound?.getServerPort()?.toString()

        return config
    }
}