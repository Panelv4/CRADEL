package dev.phoneagent.auth

import kotlinx.serialization.json.Json

/**
 * Shared JSON instance for the auth package. Lenient (ignore unknown keys) so a future token
 * endpoint that adds fields never breaks [TokenSet] deserialization.
 */
internal val AuthJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = false
}
