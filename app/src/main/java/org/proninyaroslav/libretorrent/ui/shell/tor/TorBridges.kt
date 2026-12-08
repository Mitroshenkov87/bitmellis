/*
 * This file is part of BitMellis, a fork of LibreTorrent.
 *
 * BitMellis is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.proninyaroslav.libretorrent.ui.shell.tor

/** Bridge choice for the site browser's Tor (Settings > Site browser > Bridges). */
enum class BridgeMode(val id: String) {
    NONE("none"),
    OBFS4("obfs4"),
    SNOWFLAKE("snowflake"),
    CUSTOM("custom");

    companion object {
        fun fromId(id: String?): BridgeMode = entries.firstOrNull { it.id == id } ?: NONE
    }
}

/**
 * Built-in bridge lines. Source: Tor Project's Moat "builtin" list
 * (POST https://bridges.torproject.org/moat/circumvention/builtin), which is
 * what tor-browser-build's moat-settings project packs as builtin.json and
 * make_pt_config.py writes into pt_config.json "bridges". Fetched 2026-12-08.
 */
object TorBridges {
    val OBFS4 = listOf(
        "obfs4 212.83.43.74:443 39562501228A4D5E27FCA4C0C81A01EE23AE3EE4 cert=PBwr+S8JTVZo6MPdHnkTwXJPILWADLqfMGoVvhZClMq/Urndyd42BwX9YFJHZnBB3H0XCw iat-mode=1",
        "obfs4 212.83.43.95:443 BFE712113A72899AD685764B211FACD30FF52C31 cert=ayq0XzCwhpdysn5o0EyDUbmSOx3X/oTEbzDMvczHOdBJKlvIdHHLJGkZARtT4dcBFArPPg iat-mode=1",
        "obfs4 37.218.245.14:38224 D9A82D2F9C2F65A18407B1D2B764F130847F8B5D cert=bjRaMrr1BRiAW8IE9U5z27fQaYgOhX1UCmOpg2pFpoMvo6ZgQMzLsaTzzQNTlm7hNcb+Sg iat-mode=0",
        "obfs4 51.222.13.177:80 5EDAC3B810E12B01F6FD8050D2FD3E277B289A08 cert=2uplIpLQ0q9+0qMFrK5pkaYRDOe460LL9WHBvatgkuRr/SL31wBOEupaMMJ6koRE6Ld0ew iat-mode=0",
        "obfs4 45.145.95.6:27015 C5B7CD6946FF10C5B3E89691A7D3F2C122D2117C cert=TD7PbUO0/0k6xYHMPW3vJxICfkMZNdkRrb63Zhl5j9dW3iRGiCx0A7mPhe5T2EDzQ35+Zw iat-mode=0",
        "obfs4 209.148.46.65:443 74FAD13168806246602538555B5521A0383A1875 cert=ssH+9rP8dG2NLDN2XuFw63hIO/9MNNinLmxQDpVa+7kTOa9/m+tGWT1SmSYpQ9uTBGa6Hw iat-mode=0",
        "obfs4 146.57.248.225:22 10A6CD36A537FCE513A322361547444B393989F0 cert=K1gDtDAIcUfeLqbstggjIw2rtgIKqdIhUlHp82XRqNSq/mtAjp1BIC9vHKJ2FAEpGssTPw iat-mode=0",
    )

    const val SNOWFLAKE_BROKER = "https://1098762253.rsc.cdn77.org/"
    const val SNOWFLAKE_FRONTS = "app.datapacket.com,www.datapacket.com"
    const val SNOWFLAKE_ICE = "stun:stun.epygi.com:3478,stun:stun.uls.co.za:3478," +
            "stun:stun.voipgate.com:3478,stun:stun.mixvoip.com:3478,stun:stun.telnyx.com:3478," +
            "stun:stun.hot-chilli.net:3478,stun:stun.fitauto.ru:3478,stun:stun.m-online.net:3478"

    val SNOWFLAKE = listOf(
        "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 " +
                "fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 url=$SNOWFLAKE_BROKER " +
                "fronts=$SNOWFLAKE_FRONTS ice=$SNOWFLAKE_ICE utls-imitate=hellorandomizedalpn",
        "snowflake 192.0.2.4:80 8838024498816A039FCBBAB14E6F40A0843051FA " +
                "fingerprint=8838024498816A039FCBBAB14E6F40A0843051FA url=$SNOWFLAKE_BROKER " +
                "fronts=$SNOWFLAKE_FRONTS ice=$SNOWFLAKE_ICE utls-imitate=hellorandomizedalpn",
    )

    /** Pluggable transports IPtProxy can run (lyrebird: obfs4/meek_lite/webtunnel; snowflake). */
    val SUPPORTED_TRANSPORTS = setOf("obfs4", "meek_lite", "webtunnel", "snowflake")

    /**
     * Parses the custom bridges text: one bridge per line, an optional leading
     * "Bridge " is stripped, blank lines and # comments are skipped. Returns
     * null if any line is invalid (unknown transport or no host:port).
     */
    fun parseCustom(text: String): List<String>? {
        val lines = text.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { if (it.startsWith("Bridge ", ignoreCase = true)) it.substring(7).trim() else it }
        if (lines.isEmpty()) return null
        for (line in lines) {
            val first = line.substringBefore(' ')
            val isAddress = ADDRESS.matches(first)
            if (!isAddress) {
                if (first !in SUPPORTED_TRANSPORTS) return null
                val second = line.substringAfter(' ', "").substringBefore(' ')
                if (!ADDRESS.matches(second)) return null
            }
        }
        return lines
    }

    /** Transport of a bridge line ("vanilla" for plain relay addresses). */
    fun transportOf(line: String): String {
        val first = line.substringBefore(' ')
        return if (ADDRESS.matches(first)) "vanilla" else first
    }

    private val ADDRESS = Regex("""^(\[[0-9a-fA-F:]+]|[0-9a-zA-Z.\-]+):\d{1,5}$""")
}
