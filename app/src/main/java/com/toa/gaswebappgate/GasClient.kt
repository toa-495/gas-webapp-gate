package com.toa.gaswebappgate

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class Connection(val url: String, val secret: String, val cacheId: String)

class GasClient {
    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val GAS_PATH = Regex("^/macros/s/[A-Za-z0-9_-]+/exec$")
        private const val MAX_BYTES = 16L * 1024 * 1024

        fun validateUrl(value: String): String {
            val url = value.trim().toHttpUrlOrNull()
            require(url != null && url.isHttps && url.host == "script.google.com" &&
                url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null && GAS_PATH.matches(url.encodedPath)) {
                "https://script.google.com/macros/s/.../exec 形式のURLを入力してください。"
            }
            return url.toString()
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false) // GAS functions can have side effects.
        .build()

    fun getHtml(connection: Connection): String {
        val response = post(connection, JSONObject().put("action", "getHtml"))
        if (!response.getBoolean("ok")) throw IOException(response.optString("error", "GASエラー"))
        val html = response.opt("html") as? String
        if (html.isNullOrBlank()) throw IOException("HTMLが空、または不正です。")
        return html
    }

    fun call(connection: Connection, fn: String, args: JSONArray): JSONObject =
        post(connection, JSONObject().put("action", "call").put("fn", fn).put("args", args))

    private fun post(connection: Connection, payload: JSONObject): JSONObject {
        val target = validateUrl(connection.url)
        payload.put("secret", connection.secret)
        var request = Request.Builder().url(target)
            .header("Accept", "application/json")
            .post(payload.toString().toRequestBody(JSON)).build()
        repeat(6) {
            client.newCall(request).execute().use { response ->
                if (response.code == 302 || response.code == 303) {
                    val next = response.header("Location")?.let { request.url.resolve(it) }
                        ?: throw IOException("リダイレクト先がありません。")
                    if (!next.isHttps || next.host != "script.googleusercontent.com" ||
                        next.port != 443 || next.username.isNotEmpty() || next.password.isNotEmpty()) {
                        throw IOException("GASの公開設定またはURLを確認してください（許可外リダイレクト）。")
                    }
                    // Construct a fresh GET: no secret, JSON body, cookie or Authorization forwarded.
                    request = Request.Builder().url(next).get()
                        .header("Accept", "application/json").build()
                } else {
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body ?: throw IOException("レスポンスが空です。")
                    val source = body.source()
                    if (source.request(MAX_BYTES + 1)) throw IOException("レスポンスが大きすぎます。")
                    val raw = source.readUtf8()
                    val result = try { JSONObject(raw) } catch (_: Exception) {
                        throw IOException("JSONを取得できません。GASの公開設定とdoPostを確認してください。")
                    }
                    if (result.opt("ok") !is Boolean) throw IOException("不正なレスポンス形式です。")
                    return result
                }
            }
        }
        throw IOException("リダイレクト回数の上限を超えました。")
    }

    fun cancelAll() = client.dispatcher.cancelAll()
}
