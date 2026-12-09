package dev.phoneagent.llm

/**
 * Classification of a configured model endpoint. Kept in the pure-JVM layer so the
 * "local-only" rule is unit-testable without Android.
 */
data class EndpointInfo(
    val scheme: String,
    val host: String,
    val port: Int,
    val isLoopback: Boolean,
    val isPrivateNetwork: Boolean
) {
    val isCleartext: Boolean get() = scheme == "http"
}

object EndpointClassifier {

    private val LOOPBACK_HOSTS = setOf("127.0.0.1", "localhost", "::1", "0:0:0:0:0:0:0:1")

    /**
     * Parses a base URL leniently. Returns null when the string cannot be understood at all,
     * which the UI must surface as a validation error instead of silently falling back.
     */
    fun classify(rawUrl: String): EndpointInfo? {
        val url = rawUrl.trim()
        if (url.isEmpty()) return null

        val schemeEnd = url.indexOf("://")
        val scheme = if (schemeEnd > 0) url.substring(0, schemeEnd).lowercase() else "http"
        if (scheme != "http" && scheme != "https") return null

        val afterScheme = if (schemeEnd > 0) url.substring(schemeEnd + 3) else url
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return null

        // Strip any userinfo, then parse host/port. Handles [::1]:8080 too.
        val hostAndPort = authority.substringAfterLast('@')
        val host: String
        val port: Int
        if (hostAndPort.startsWith("[")) {
            val close = hostAndPort.indexOf(']')
            if (close < 0) return null
            host = hostAndPort.substring(0, close + 1)
            port = hostAndPort.substring(close + 1).removePrefix(":").toIntOrNull() ?: defaultPort(scheme)
        } else {
            val parts = hostAndPort.split(':')
            host = parts[0]
            port = parts.getOrNull(1)?.toIntOrNull() ?: defaultPort(scheme)
        }
        if (host.isEmpty()) return null

        val bare = host.removePrefix("[").removeSuffix("]")
        val isLoopback = bare.lowercase() in LOOPBACK_HOSTS
        return EndpointInfo(
            scheme = scheme,
            host = bare,
            port = port,
            isLoopback = isLoopback,
            isPrivateNetwork = isLoopback || isPrivateIpv4(bare)
        )
    }

    private fun defaultPort(scheme: String) = if (scheme == "https") 443 else 80

    private fun isPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 169 && octets[1] == 254)
    }
}

/** Result of validating a configured endpoint against the user's safety switches. */
sealed interface EndpointVerdict {
    data class Allowed(val info: EndpointInfo, val isLocal: Boolean) : EndpointVerdict

    data class Blocked(val reason: String) : EndpointVerdict
}

/**
 * Implements safety requirement 5 (privacy for remote models): with "local-only models" on,
 * nothing but a loopback address may be used. Also blocks cleartext to a non-local host,
 * because Android's network security config will refuse it anyway (better to explain why).
 */
object LocalOnlyPolicy {

    fun check(rawUrl: String, localOnly: Boolean): EndpointVerdict {
        val info = EndpointClassifier.classify(rawUrl)
            ?: return EndpointVerdict.Blocked("Base URL is not a valid http(s) URL: \"$rawUrl\"")

        if (localOnly && !info.isLoopback) {
            return EndpointVerdict.Blocked(
                "Local-only mode is on, but ${info.host} is not this device. " +
                    "Turn it off in Settings to use a hosted provider."
            )
        }
        if (info.isCleartext && !info.isPrivateNetwork) {
            return EndpointVerdict.Blocked(
                "http:// to a public host is blocked. Use https:// for ${info.host}."
            )
        }
        return EndpointVerdict.Allowed(info, isLocal = info.isLoopback)
    }

    /** True when traffic to this endpoint would leave the device (used for the one-time warning). */
    fun isRemote(rawUrl: String): Boolean {
        val info = EndpointClassifier.classify(rawUrl) ?: return true
        return !info.isLoopback
    }
}
