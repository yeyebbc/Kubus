package io.github.slopcommunistcooperative.meowmos.data.service

import io.ktor.http.Url

/** Preserve self-hosted ports and path prefixes. Only an explicit HTTP scheme opts out of TLS. */
internal fun normalizeMemosHost(input: String): String? {
    val raw = input.trim()
    if (raw.any { it.isWhitespace() || it.isISOControl() || it in "\\?#" }) return null
    val scheme = raw.substringBefore("://", "https").lowercase()
    if (scheme != "http" && scheme != "https") return null
    val target = raw.substringAfter("://")
    val authority = target.substringBefore('/')
    if (authority.isEmpty() || '@' in authority || authority.startsWith(':') || authority.endsWith(':')) return null
    val base = "$scheme://" + target.trimEnd('/') + "/"
    val url = runCatching { Url(base) }.getOrNull() ?: return null
    return base.takeIf { url.host.isNotBlank() && url.port in 1..65535 }
}
