package com.webcambridge.app

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Supabase Auth (GoTrue) aur PostgREST ko seedhe REST calls se use karta hai. */
class SupabaseApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val JSON = "application/json; charset=utf-8".toMediaType()

    var accessToken: String? = null
        private set
    var refreshToken: String? = null
        private set
    var userId: String? = null
        private set

    fun login(email: String, password: String, cb: (success: Boolean, error: String?) -> Unit) {
        val body = JSONObject().apply {
            put("email", email)
            put("password", password)
        }.toString()

        val req = Request.Builder()
            .url("${Config.SUPABASE_URL}/auth/v1/token?grant_type=password")
            .addHeader("apikey", Config.SUPABASE_ANON_KEY)
            .addHeader("Content-Type", "application/json")
            .post(body.toRequestBody(JSON))
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cb(false, e.message)
            override fun onResponse(call: Call, response: Response) {
                val text = response.body?.string() ?: ""
                val json = JSONObject(text)
                if (response.isSuccessful) {
                    accessToken = json.getString("access_token")
                    refreshToken = if (json.has("refresh_token")) json.getString("refresh_token") else null
                    userId = json.getJSONObject("user").getString("id")
                    cb(true, null)
                } else {
                    cb(false, json.optString("error_description", json.optString("msg", "Login fail")))
                }
            }
        })
    }

    /** App restart hone par saved refresh_token se ek naya access_token le aana. */
    fun restoreSession(savedRefreshToken: String, savedUserId: String, cb: (success: Boolean, error: String?) -> Unit) {
        userId = savedUserId
        val body = JSONObject().apply { put("refresh_token", savedRefreshToken) }.toString()

        val req = Request.Builder()
            .url("${Config.SUPABASE_URL}/auth/v1/token?grant_type=refresh_token")
            .addHeader("apikey", Config.SUPABASE_ANON_KEY)
            .addHeader("Content-Type", "application/json")
            .post(body.toRequestBody(JSON))
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cb(false, e.message)
            override fun onResponse(call: Call, response: Response) {
                val text = response.body?.string() ?: ""
                val json = JSONObject(text)
                if (response.isSuccessful) {
                    accessToken = json.getString("access_token")
                    refreshToken = if (json.has("refresh_token")) json.getString("refresh_token") else savedRefreshToken
                    cb(true, null)
                } else {
                    cb(false, json.optString("error_description", "Session refresh fail, dobara login karein"))
                }
            }
        })
    }

    /** Har 20s me call hota hai taaki last_seen fresh rahe aur stale-cleanup galti se
     *  active phone ko offline na kare. */
    fun touchLastSeen(deviceId: String, status: String) {
        val body = JSONObject().apply {
            put("status", status)
            put("last_seen", java.time.Instant.now().toString())
        }.toString()
        val req = Request.Builder()
            .url("${Config.SUPABASE_URL}/rest/v1/devices?id=eq.$deviceId")
            .addHeader("apikey", Config.SUPABASE_ANON_KEY)
            .addHeader("Authorization", "Bearer $accessToken")
            .addHeader("Content-Type", "application/json")
            .patch(body.toRequestBody(JSON))
            .build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}
            override fun onResponse(call: Call, response: Response) { response.close() }
        })
    }

    /** Pehli baar is device ka naam save karna, ya agar pehle se hai to usi row ka id laana. */
    fun upsertDevice(name: String, cb: (deviceId: String?, error: String?) -> Unit) {
        val body = JSONObject().apply {
            put("user_id", userId)
            put("name", name)
            put("status", "offline")
        }.toString()

        val req = Request.Builder()
            .url("${Config.SUPABASE_URL}/rest/v1/devices?on_conflict=user_id,name")
            .addHeader("apikey", Config.SUPABASE_ANON_KEY)
            .addHeader("Authorization", "Bearer $accessToken")
            .addHeader("Content-Type", "application/json")
            .addHeader("Prefer", "resolution=merge-duplicates,return=representation")
            .post(body.toRequestBody(JSON))
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cb(null, e.message)
            override fun onResponse(call: Call, response: Response) {
                val text = response.body?.string() ?: "[]"
                if (!response.isSuccessful) { cb(null, text); return }
                val arr = org.json.JSONArray(text)
                cb(if (arr.length() > 0) arr.getJSONObject(0).getString("id") else null, null)
            }
        })
    }

    fun updateStatus(deviceId: String, status: String) {
        val body = JSONObject().apply {
            put("status", status)
            put("last_seen", java.time.Instant.now().toString())
        }.toString()
        val req = Request.Builder()
            .url("${Config.SUPABASE_URL}/rest/v1/devices?id=eq.$deviceId")
            .addHeader("apikey", Config.SUPABASE_ANON_KEY)
            .addHeader("Authorization", "Bearer $accessToken")
            .addHeader("Content-Type", "application/json")
            .patch(body.toRequestBody(JSON))
            .build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}
            override fun onResponse(call: Call, response: Response) { response.close() }
        })
    }
}