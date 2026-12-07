package com.webcambridge.app

object Config {
    const val SUPABASE_URL = "https://aglziwhigwzvbhtosnpo.supabase.co"
    const val SUPABASE_ANON_KEY = "sb_publishable_8DeE9BOMMJKeUb-I8KZZZQ_KmZLA84T"

    val ICE_SERVERS = listOf(
        IceServerConfig("stun:stun.relay.metered.ca:80", null, null),
        IceServerConfig("turn:global.relay.metered.ca:80", "fd97c155cc4e83f5ea16c269", "tCL8iDZAOcwUiVOr"),
        IceServerConfig("turn:global.relay.metered.ca:80?transport=tcp", "fd97c155cc4e83f5ea16c269", "tCL8iDZAOcwUiVOr"),
        IceServerConfig("turn:global.relay.metered.ca:443", "fd97c155cc4e83f5ea16c269", "tCL8iDZAOcwUiVOr"),
        IceServerConfig("turns:global.relay.metered.ca:443?transport=tcp", "fd97c155cc4e83f5ea16c269", "tCL8iDZAOcwUiVOr")
    )
}

data class IceServerConfig(val url: String, val username: String?, val credential: String?)