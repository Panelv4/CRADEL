package dev.phoneagent.auth

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/** Raw token-endpoint response (before we verify and store it). */
@Serializable
data class TokenResponse(
    val accessToken: String,
    val refreshToken: String? = null,
    val idToken: String? = null,
    val expiresInSeconds: Long = 0,
    val scope: String = "",
)

/** The refresh token was rejected (`invalid_grant`): the connection is revoked/expired. */
class RefreshRejectedException(message: String) : Exception(message)

/** Network / server operations the controller needs. Faked in tests. */
interface AuthApi {
    suspend fun exchangeCode(code: String, codeVerifier: String, redirectUri: String, clientId: String): TokenResponse
    suspend fun refresh(refreshToken: String, clientId: String): TokenResponse

    /** Revokes the refresh token at OpenAI. Returns true on HTTP success. Throws on network error. */
    suspend fun revoke(refreshToken: String, clientId: String): Boolean
}

/** Concrete OkHttp client for the OAuth token + revocation endpoints. */
class OpenAiOAuthClient(
    private val config: AuthConfig,
    private val http: OkHttpClient = OkHttpClient(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : AuthApi {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun exchangeCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
        clientId: String,
    ): TokenResponse =
        postToken(
            FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", redirectUri)
                .add("client_id", clientId)
                .add("code_verifier", codeVerifier)
                .add("resource", config.resource)
                .build(),
        )

    override suspend fun refresh(refreshToken: String, clientId: String): TokenResponse =
        postToken(
            FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .add("client_id", clientId)
                .add("resource", config.resource)
                .build(),
        )

    override suspend fun revoke(refreshToken: String, clientId: String): Boolean {
        val body = FormBody.Builder()
            .add("token", refreshToken)
            .add("token_type_hint", "refresh_token")
            .add("client_id", clientId)
            .build()
        val req = Request.Builder().url(config.revokeEndpoint).post(body).build()
        http.newCall(req).execute().use { return it.isSuccessful }
    }

    private fun postToken(body: FormBody): TokenResponse {
        val req = Request.Builder().url(config.tokenEndpoint).post(body).build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 400 && text.contains("invalid_grant")) {
                throw RefreshRejectedException("refresh rejected")
            }
            if (!resp.isSuccessful) throw AuthHttpException(resp.code, text)
            val obj: JsonObject = json.parseToJsonElement(text).jsonObject
            return TokenResponse(
                accessToken = obj["access_token"]!!.jsonPrimitive.content,
                refreshToken = obj["refresh_token"]?.jsonPrimitive?.content,
                idToken = obj["id_token"]?.jsonPrimitive?.content,
                expiresInSeconds = obj["expires_in"]?.jsonPrimitive?.longOrNull ?: 0,
                scope = obj["scope"]?.jsonPrimitive?.content.orEmpty(),
            )
        }
    }
}

class AuthHttpException(val code: Int, detail: String) : Exception("auth HTTP $code")
