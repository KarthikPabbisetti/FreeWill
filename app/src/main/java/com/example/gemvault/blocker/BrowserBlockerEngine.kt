package com.example.gemvault.blocker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.example.gemvault.ExternalDetectionRules
import com.example.gemvault.ShortsDetectionRules
import com.example.gemvault.data.local.entity.WebsiteRuleEntity
import com.example.gemvault.data.local.model.ShortFormPlatform
import com.example.gemvault.data.local.model.WebsiteRuleType
import java.net.URI
import java.util.Locale

data class ParsedBrowserUrl(
    val raw: String,
    val host: String,
    val path: String,
    val query: String
)

enum class BrowserBlockReason {
    WEB_SHORT_FORM,
    ADULT_CONTENT,
    CUSTOM_BLOCKED_SITE,
    NOT_IN_STUDY_WHITELIST,
    APP_WEB_MIRROR
}

sealed interface BrowserBlockDecision {
    data object Allowed : BrowserBlockDecision
    data class Blocked(
        val displayDomain: String,
        val reason: BrowserBlockReason
    ) : BrowserBlockDecision
}

/**
 * Multi-browser URL-bar extractor and offline blocking engine.
 * Reads ONLY the address-bar node matching [ExternalDetectionRules.browserUrlBarIds] and
 * evaluates web Shorts/Reels, custom blocked domains, bundled adult filters, and Study Whitelist.
 */
object BrowserBlockerEngine {

    private val PLACEHOLDER_PREFIXES = listOf(
        "search or type",
        "search or enter",
        "search with",
        "search the web",
        "enter search",
        "address bar",
        "type url"
    )

    private const val MAX_FALLBACK_SCAN_DEPTH = 16

    val WEB_MIRROR_DOMAINS_BY_PACKAGE: Map<String, List<String>> = mapOf(
        ShortsDetectionRules.YOUTUBE_PACKAGE to listOf("youtube.com", "m.youtube.com", "youtu.be"),
        ShortsDetectionRules.INSTAGRAM_PACKAGE to listOf("instagram.com"),
        ShortsDetectionRules.INSTAGRAM_LITE_PACKAGE to listOf("instagram.com"),
        ShortsDetectionRules.X_PACKAGE to listOf("x.com", "twitter.com"),
        ShortsDetectionRules.X_LITE_PACKAGE to listOf("x.com", "twitter.com"),
        ShortsDetectionRules.FACEBOOK_PACKAGE to listOf("facebook.com", "fb.com"),
        ShortsDetectionRules.FACEBOOK_LITE_PACKAGE to listOf("facebook.com", "fb.com"),
        ShortsDetectionRules.SNAPCHAT_PACKAGE to listOf("snapchat.com")
    )

    fun getMirroredDomainsForPackages(blockedPackages: Set<String>): Set<String> {
        if (blockedPackages.isEmpty()) return emptySet()
        return buildSet {
            for (pkg in blockedPackages) {
                WEB_MIRROR_DOMAINS_BY_PACKAGE[pkg]?.let { addAll(it) }
            }
        }
    }

    val DEFAULT_STUDY_TOOL_DOMAINS: Set<String> = setOf(
        "gemini.google.com",
        "aistudio.google.com"
    )

    fun isProtectedStudyTool(parsed: ParsedBrowserUrl): Boolean =
        DEFAULT_STUDY_TOOL_DOMAINS.any { matchesDomainRule(parsed, it) }

    private val EXEMPT_INTERNAL_PREFIXES = listOf(
        "about:",
        "chrome://",
        "edge://",
        "brave://",
        "opera://",
        "duckduckgo://",
        "moz-extension://",
        "file://"
    )

    private val ADULT_DOMAINS: Set<String> = setOf(
        "pornhub.com",
        "xvideos.com",
        "xnxx.com",
        "xhamster.com",
        "redtube.com",
        "youporn.com",
        "tube8.com",
        "spankbang.com",
        "eporner.com",
        "beeg.com",
        "brazzers.com",
        "bangbros.com",
        "naughtyamerica.com",
        "realitykings.com",
        "onlyfans.com",
        "chaturbate.com",
        "stripchat.com",
        "livejasmin.com",
        "cam4.com",
        "bongacams.com",
        "myfreecams.com",
        "rule34.xxx",
        "nhentai.net",
        "hanime.tv",
        "hentaihaven.xxx",
        "erome.com",
        "tnaflix.com",
        "motherless.com",
        "youjizz.com",
        "xvids.com",
        "porn.com",
        "sex.com"
    )

    private val ADULT_TOKENS: Set<String> = setOf(
        "porn",
        "pornhub",
        "xvideos",
        "xnxx",
        "xhamster",
        "hentai",
        "nsfw",
        "xxx",
        "onlyfans",
        "chaturbate",
        "stripchat",
        "livejasmin",
        "redtube",
        "youporn",
        "spankbang",
        "brazzers",
        "erotica"
    )

    /**
     * Reads address-bar nodes identified by [ExternalDetectionRules.browserUrlBarIds] (checking
     * `node.text` first, then `node.contentDescription`), with a safe toolbar `EditText` fallback
     * (`top < 25%` or `bottom > 80%` of window height, non-password) in case a browser update
     * renames its URL bar ID. Never scans page content or password fields, and recycles all nodes.
     */
    @Suppress("DEPRECATION")
    fun extractBrowserUrl(
        root: AccessibilityNodeInfo?,
        packageName: String,
        rules: ExternalDetectionRules
    ): String? {
        if (root == null) return null
        val urlBarIds = rules.browserUrlBarIds[packageName] ?: return null

        for (viewId in urlBarIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(viewId) ?: continue
            try {
                for (node in nodes) {
                    if (node.isPassword) continue
                    val candidate = readNonPlaceholderCandidate(node)
                    if (candidate != null) {
                        return candidate
                    }
                }
            } finally {
                for (node in nodes) {
                    node.recycle()
                }
            }
        }

        // Safe fallback: scan toolbar EditText nodes (top < 25% or bottom > 80% of window height)
        val winRect = Rect()
        root.getBoundsInScreen(winRect)
        val winHeight = winRect.height()
        val topBandLimit = if (winHeight > 0) winRect.top + (winHeight * 0.25f) else Float.MAX_VALUE
        val bottomBandLimit = if (winHeight > 0) winRect.top + (winHeight * 0.80f) else Float.MIN_VALUE

        return findFallbackToolbarUrl(
            node = root,
            depth = 0,
            urlBarIds = urlBarIds.toSet(),
            winHeight = winHeight,
            topBandLimit = topBandLimit,
            bottomBandLimit = bottomBandLimit
        )
    }

    private fun readNonPlaceholderCandidate(node: AccessibilityNodeInfo): String? {
        val textCandidate = node.text?.toString()?.trim().orEmpty()
        if (textCandidate.isNotEmpty()) {
            val lower = textCandidate.lowercase(Locale.ROOT)
            if (PLACEHOLDER_PREFIXES.none { lower.startsWith(it) }) {
                return textCandidate
            }
        }
        val descCandidate = node.contentDescription?.toString()?.trim().orEmpty()
        if (descCandidate.isNotEmpty()) {
            val lower = descCandidate.lowercase(Locale.ROOT)
            if (PLACEHOLDER_PREFIXES.none { lower.startsWith(it) }) {
                return descCandidate
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun findFallbackToolbarUrl(
        node: AccessibilityNodeInfo,
        depth: Int,
        urlBarIds: Set<String>,
        winHeight: Int,
        topBandLimit: Float,
        bottomBandLimit: Float
    ): String? {
        if (depth > MAX_FALLBACK_SCAN_DEPTH) return null
        if (!node.isPassword) {
            val viewId = node.viewIdResourceName.orEmpty()
            if (viewId in urlBarIds) {
                val candidate = readNonPlaceholderCandidate(node)
                if (candidate != null) {
                    return candidate
                }
            }
            val className = node.className?.toString().orEmpty()
            if (className.contains("EditText", ignoreCase = true)) {
                val nodeRect = Rect()
                node.getBoundsInScreen(nodeRect)
                val inToolbarBand = winHeight <= 0 ||
                    nodeRect.top < topBandLimit ||
                    nodeRect.bottom > bottomBandLimit
                if (inToolbarBand) {
                    val candidate = readNonPlaceholderCandidate(node)
                    if (candidate != null && normalizeUrlOrDomain(candidate) != null) {
                        return candidate
                    }
                }
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = try {
                findFallbackToolbarUrl(child, depth + 1, urlBarIds, winHeight, topBandLimit, bottomBandLimit)
            } finally {
                child.recycle()
            }
            if (found != null) return found
        }
        return null
    }

    fun normalizeUrlOrDomain(raw: String): ParsedBrowserUrl? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lowerTrimmed = trimmed.lowercase(Locale.ROOT)

        if (EXEMPT_INTERNAL_PREFIXES.any { lowerTrimmed.startsWith(it) }) {
            return null
        }

        val normalizedInput = trimmed.replace('\\', '/')
        val lower = normalizedInput.lowercase(Locale.ROOT)
        val hasExplicitScheme = lower.startsWith("http://") || lower.startsWith("https://")

        // Ignore plain multi-word search box input while typing unless the prefix before
        // whitespace is already a valid host or host/path prefix.
        val firstWhitespaceIdx = normalizedInput.indexOfFirst { it.isWhitespace() }
        if (!hasExplicitScheme && firstWhitespaceIdx >= 0) {
            val prefixBeforeWhitespace = normalizedInput.substring(0, firstWhitespaceIdx)
            val prefixHost = stripPortAndValidateHost(parseHostFallback("https://$prefixBeforeWhitespace"))
            if (prefixHost.isEmpty()) {
                return null
            }
        }

        val withScheme = if (hasExplicitScheme) {
            normalizedInput
        } else {
            if (!lower.contains('.') && !lower.startsWith("localhost") && !lower.startsWith("[")) {
                return null
            }
            "https://$normalizedInput"
        }

        val uriInput = encodeWhitespace(withScheme)
        val uri = runCatching { URI.create(uriInput) }.getOrNull()
        val rawHost = uri?.host?.takeIf { it.isNotBlank() } ?: parseHostFallback(uriInput)
        val parsedHost = stripPortAndValidateHost(rawHost)
        if (parsedHost.isEmpty()) return null

        val path = normalizeUrlPath(
            decodeUnreservedPercentEncoding(uri?.rawPath ?: parsePathFallback(uriInput))
                .lowercase(Locale.ROOT)
        )
        val query = decodeUnreservedPercentEncoding(uri?.rawQuery ?: parseQueryFallback(uriInput))
            .lowercase(Locale.ROOT)

        return ParsedBrowserUrl(
            raw = trimmed,
            host = parsedHost,
            path = path,
            query = query
        )
    }

    fun evaluateUrl(
        rawUrl: String,
        blockWebShortForm: Boolean,
        blockWebsitesEnabled: Boolean,
        browserStudyModeEnabled: Boolean,
        adultFilterEnabled: Boolean,
        rules: List<WebsiteRuleEntity>,
        blockedMirrorPackages: Set<String> = emptySet()
    ): BrowserBlockDecision = evaluateUrl(
        rawUrl = rawUrl,
        activeShortFormPlatforms = if (blockWebShortForm) ShortFormPlatform.entries.toSet() else emptySet(),
        blockWebsitesEnabled = blockWebsitesEnabled,
        browserStudyModeEnabled = browserStudyModeEnabled,
        adultFilterEnabled = adultFilterEnabled,
        rules = rules,
        blockedMirrorPackages = blockedMirrorPackages
    )

    fun evaluateUrl(
        rawUrl: String,
        activeShortFormPlatforms: Set<ShortFormPlatform>,
        blockWebsitesEnabled: Boolean,
        browserStudyModeEnabled: Boolean,
        adultFilterEnabled: Boolean,
        rules: List<WebsiteRuleEntity>,
        blockedMirrorPackages: Set<String> = emptySet()
    ): BrowserBlockDecision {
        val parsed = normalizeUrlOrDomain(rawUrl) ?: return BrowserBlockDecision.Allowed

        val mirroredDomains = getMirroredDomainsForPackages(blockedMirrorPackages)
        if (mirroredDomains.any { matchesWebsiteRule(parsed, it) }) {
            return BrowserBlockDecision.Blocked(parsed.host, BrowserBlockReason.APP_WEB_MIRROR)
        }

        if (activeShortFormPlatforms.isNotEmpty() && isWebShortFormUrl(parsed, activeShortFormPlatforms)) {
            return BrowserBlockDecision.Blocked(parsed.host, BrowserBlockReason.WEB_SHORT_FORM)
        }

        val customAdultRules = rules.filter { it.ruleType == WebsiteRuleType.ADULT_FILTER }
        val isStudyTool = isProtectedStudyTool(parsed)
        if (adultFilterEnabled && !isStudyTool && isAdultContent(parsed, customAdultRules)) {
            return BrowserBlockDecision.Blocked(parsed.host, BrowserBlockReason.ADULT_CONTENT)
        }

        if (blockWebsitesEnabled) {
            val blockRules = rules.filter { it.ruleType == WebsiteRuleType.BLOCK }
            val explicitWhitelistRules = rules.filter { it.ruleType == WebsiteRuleType.STUDY_WHITELIST }
            val explicitlyWhitelisted = isStudyTool ||
                explicitWhitelistRules.any { matchesStudyWhitelistRule(parsed, it.pattern) }
            if (!isStudyTool && blockRules.any { rule ->
                    val cleaned = cleanPattern(rule.pattern)
                    val isKeyword = cleaned.isNotEmpty() && !cleaned.contains('.') && !cleaned.contains('/')
                    if (isKeyword && explicitlyWhitelisted) {
                        false
                    } else {
                        matchesWebsiteRule(parsed, rule.pattern)
                    }
                }
            ) {
                return BrowserBlockDecision.Blocked(parsed.host, BrowserBlockReason.CUSTOM_BLOCKED_SITE)
            }
        }

        if (browserStudyModeEnabled) {
            val whitelistRules = rules.filter { it.ruleType == WebsiteRuleType.STUDY_WHITELIST }
            val isAllowed = DEFAULT_STUDY_TOOL_DOMAINS.any { matchesDomainRule(parsed, it) } ||
                whitelistRules.any { matchesStudyWhitelistRule(parsed, it.pattern) }
            if (!isAllowed) {
                return BrowserBlockDecision.Blocked(parsed.host, BrowserBlockReason.NOT_IN_STUDY_WHITELIST)
            }
        }

        return BrowserBlockDecision.Allowed
    }

    fun isWebShortFormUrl(
        parsed: ParsedBrowserUrl,
        activePlatforms: Set<ShortFormPlatform> = ShortFormPlatform.entries.toSet()
    ): Boolean {
        if (activePlatforms.isEmpty()) return false
        val canonicalHost = parsed.host.removePrefix("m.")
        val path = parsed.path
        return when {
            ShortFormPlatform.YT_SHORTS in activePlatforms &&
                (canonicalHost == "youtube.com" || canonicalHost == "youtu.be" || canonicalHost.endsWith(".youtube.com")) &&
                (path == "/shorts" || path.startsWith("/shorts/")) -> true
            ShortFormPlatform.IG_REELS in activePlatforms &&
                (canonicalHost == "instagram.com" || canonicalHost.endsWith(".instagram.com")) &&
                (path == "/reel" || path.startsWith("/reel/") || path == "/reels" || path.startsWith("/reels/")) -> true
            ShortFormPlatform.FB_REELS in activePlatforms &&
                (canonicalHost == "facebook.com" || canonicalHost.endsWith(".facebook.com")) &&
                (path == "/reel" || path.startsWith("/reel/") || path == "/reels" || path.startsWith("/reels/")) -> true
            ShortFormPlatform.SNAP_SPOTLIGHT in activePlatforms &&
                (canonicalHost == "snapchat.com" || canonicalHost.endsWith(".snapchat.com")) &&
                (path == "/spotlight" || path.startsWith("/spotlight/")) -> true
            else -> false
        }
    }

    fun isAdultContent(
        parsed: ParsedBrowserUrl,
        customAdultRules: List<WebsiteRuleEntity> = emptyList()
    ): Boolean {
        val hostNoMobile = parsed.host.removePrefix("m.")
        if (ADULT_DOMAINS.any { hostNoMobile == it || hostNoMobile.endsWith(".$it") }) {
            return true
        }
        if (customAdultRules.any { matchesWebsiteRule(parsed, it.pattern) }) {
            return true
        }

        val hostTokens = hostNoMobile
            .lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() }
        if (hostTokens.any { it in ADULT_TOKENS }) {
            return true
        }

        // Never match adult tokens in raw query strings or on search engine / benign search paths
        // (e.g., "https://www.google.com/search?q=how+to+block+nsfw").
        val isSearchHost = hostNoMobile == "google.com" || hostNoMobile.endsWith(".google.com") ||
            hostNoMobile == "duckduckgo.com" || hostNoMobile.endsWith(".duckduckgo.com") ||
            hostNoMobile == "bing.com" || hostNoMobile.endsWith(".bing.com") ||
            hostNoMobile == "search.yahoo.com" || hostNoMobile == "search.brave.com"
        val lowerPath = parsed.path.lowercase(Locale.ROOT)
        val isSearchPath = lowerPath == "/search" || lowerPath.startsWith("/search/")
        if (isSearchHost || isSearchPath) {
            return false
        }

        val pathTokens = lowerPath.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        return pathTokens.any { it in ADULT_TOKENS }
    }

    private fun cleanPattern(rawPattern: String): String =
        rawPattern.trim()
            .lowercase(Locale.ROOT)
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .trimEnd('/')
            .trimEnd('.')

    private fun matchesDomainRule(parsed: ParsedBrowserUrl, cleanedDomainOrPath: String): Boolean {
        val slashIdx = cleanedDomainOrPath.indexOf('/')
        val patternHost = (if (slashIdx >= 0) cleanedDomainOrPath.substring(0, slashIdx) else cleanedDomainOrPath)
            .trimEnd('.')
        val patternPath = if (slashIdx >= 0) {
            normalizeUrlPath(cleanedDomainOrPath.substring(slashIdx))
        } else {
            ""
        }

        val hostMatches = parsed.host == patternHost ||
            parsed.host.endsWith(".$patternHost") ||
            parsed.host.removePrefix("m.") == patternHost
        if (!hostMatches) return false

        if (patternPath.isEmpty()) return true
        return parsed.path == patternPath || parsed.path.startsWith("$patternPath/")
    }

    private fun matchesStudyWhitelistRule(parsed: ParsedBrowserUrl, rawPattern: String): Boolean {
        val cleaned = cleanPattern(rawPattern)
        if (cleaned.isEmpty()) return false
        if (cleaned.contains('.') || cleaned.contains('/')) {
            return matchesDomainRule(parsed, cleaned)
        }
        val hostAndPathTokens = "${parsed.host} ${parsed.path}"
            .lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() }
        return hostAndPathTokens.any { it == cleaned }
    }

    fun matchesWebsiteRule(parsed: ParsedBrowserUrl, rawPattern: String): Boolean {
        val cleaned = cleanPattern(rawPattern)
        if (cleaned.isEmpty()) return false

        // Domain or domain/path rule
        if (cleaned.contains('.') || cleaned.contains('/')) {
            return matchesDomainRule(parsed, cleaned)
        }

        // Keyword rule (e.g., "gambling", "betting", "shorts") using strict token-boundary matching
        if (isProtectedStudyTool(parsed)) return false
        val combined = "${parsed.host} ${parsed.path} ${parsed.query}".lowercase(Locale.ROOT)
        val tokens = combined.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        return tokens.any { it == cleaned }
    }

    /** Decode RFC 3986 unreserved bytes once, without turning encoded separators into syntax. */
    private fun decodeUnreservedPercentEncoding(raw: String): String {
        if (!raw.contains('%')) return raw
        val decoded = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            if (raw[index] == '%' && index + 2 < raw.length) {
                val high = raw[index + 1].digitToIntOrNull(16)
                val low = raw[index + 2].digitToIntOrNull(16)
                if (high != null && low != null) {
                    val char = ((high shl 4) or low).toChar()
                    val isUnreserved = char in 'a'..'z' ||
                        char in 'A'..'Z' ||
                        char in '0'..'9' ||
                        char == '-' || char == '.' || char == '_' || char == '~'
                    if (isUnreserved) {
                        decoded.append(char)
                        index += 3
                        continue
                    }
                }
            }
            decoded.append(raw[index])
            index++
        }
        return decoded.toString()
    }

    internal fun normalizeUrlPath(rawPath: String): String {
        if (rawPath.isEmpty()) return ""
        val normalizedSlashes = rawPath.replace('\\', '/')
        val hasLeadingSlash = normalizedSlashes.startsWith('/')
        val segments = ArrayDeque<String>()
        for (segment in normalizedSlashes.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeLast()
                else -> segments.addLast(segment)
            }
        }
        if (segments.isEmpty()) {
            return if (hasLeadingSlash) "/" else ""
        }
        val joined = segments.joinToString("/")
        return if (hasLeadingSlash) "/$joined" else joined
    }

    private fun encodeWhitespace(value: String): String {
        if (value.none { it.isWhitespace() }) return value
        val encoded = StringBuilder(value.length + 8)
        for (ch in value) {
            when {
                ch == ' ' -> encoded.append("%20")
                ch.isWhitespace() -> {
                    val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                    for (b in bytes) {
                        encoded.append('%')
                        encoded.append(((b.toInt() ushr 4) and 0xF).toString(16).uppercase(Locale.ROOT))
                        encoded.append((b.toInt() and 0xF).toString(16).uppercase(Locale.ROOT))
                    }
                }
                else -> encoded.append(ch)
            }
        }
        return encoded.toString()
    }

    private fun stripPortAndValidateHost(rawHostPort: String): String {
        val decoded = decodeUnreservedPercentEncoding(rawHostPort)
            .trim()
            .lowercase(Locale.ROOT)
        if (decoded.isEmpty()) return ""

        if (decoded.startsWith('[')) {
            val closeIdx = decoded.indexOf(']')
            if (closeIdx <= 1) return ""
            val afterBracket = decoded.substring(closeIdx + 1)
            if (afterBracket.isNotEmpty()) {
                if (!afterBracket.startsWith(':')) return ""
                val port = afterBracket.substring(1)
                if (port.isNotEmpty() && !port.all { it in '0'..'9' }) return ""
            }
            val ipv6Host = decoded.substring(0, closeIdx + 1)
            val inner = ipv6Host.substring(1, ipv6Host.length - 1)
            val isValidIpv6 = inner.contains(':') && inner.all {
                it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.'
            }
            return if (isValidIpv6) ipv6Host else ""
        }

        val colonIdx = decoded.indexOf(':')
        val hostOnly = if (colonIdx >= 0) {
            val port = decoded.substring(colonIdx + 1)
            if (port.isNotEmpty() && !port.all { it in '0'..'9' }) return ""
            decoded.substring(0, colonIdx)
        } else {
            decoded
        }

        val cleaned = hostOnly
            .removePrefix("www.")
            .trimEnd('.')
        if (cleaned.isEmpty()) return ""
        if (cleaned.startsWith('.') || cleaned.contains("..")) return ""
        if (!cleaned.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' }) {
            return ""
        }
        if (!cleaned.contains('.') && cleaned != "localhost") return ""
        return cleaned
    }

    internal fun parseHostFallback(urlWithScheme: String): String {
        val afterScheme = urlWithScheme.substringAfter("://", urlWithScheme)
        val authorityEnd = afterScheme.indexOfFirst {
            it == '/' || it == '\\' || it == '?' || it == '#'
        }
        val authority = if (authorityEnd >= 0) {
            afterScheme.substring(0, authorityEnd)
        } else {
            afterScheme
        }
        return stripPortAndValidateHost(authority.substringAfterLast('@'))
    }

    private fun parsePathFallback(urlWithScheme: String): String {
        val afterScheme = urlWithScheme.substringAfter("://", urlWithScheme)
        val pathStart = afterScheme.indexOfFirst { it == '/' || it == '\\' }
        if (pathStart < 0) return ""
        val queryOrFrag = afterScheme.indexOfFirst { it == '?' || it == '#' }
        if (queryOrFrag in 0 until pathStart) return ""
        return afterScheme.substring(pathStart).substringBefore('?').substringBefore('#')
    }

    private fun parseQueryFallback(urlWithScheme: String): String {
        val queryPart = urlWithScheme.substringAfter('?', "")
        return queryPart.substringBefore('#')
    }
}
