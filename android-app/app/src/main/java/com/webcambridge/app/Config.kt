package com.webcambridge.app

object Config {
    // Chrome extension ke config.js jaisi hi values yahan bharein
    const val SUPABASE_URL = "https://aglziwhigwzvbhtosnpo.supabase.co"
    const val SUPABASE_ANON_KEY = "sb_publishable_8DeE9BOMMJKeUb-I8KZZZQ_KmZLA84T"

    val ICE_SERVERS = listOf(
        IceServerConfig("stun:stun.l.google.com:19302", null, null),
        IceServerConfig("turn:YOUR-TURN-HOST:80", "YOUR-TURN-USERNAME", "YOUR-TURN-PASSWORD")
    )
}

data class IceServerConfig(val url: String, val username: String?, val credential: String?)
