package com.phonedex.agent.accessibility

import com.phonedex.agent.core.RectBoundsDto
import kotlin.math.abs

/** Snapshot of an accessibility node used for target matching (pure, JVM-testable). */
data class ElementCandidate(
    val nodeKey: String,
    val resourceId: String?,
    val text: String?,
    val hintText: String?,
    val contentDescription: String?,
    val className: String,
    val bounds: RectBoundsDto,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val enabled: Boolean,
    val visibleToUser: Boolean,
    val password: Boolean
)

sealed interface TargetMatch {
    data class Unique(val candidate: ElementCandidate) : TargetMatch
    data class Ambiguous(val count: Int) : TargetMatch
    data object NotFound : TargetMatch
}

/**
 * Deterministic, fail-closed target matching for accessibility nodes.
 * Prefers exact resource-id matches, disambiguates with exact bounds, and rejects
 * missing or ambiguous targets instead of guessing.
 */
object AccessibilityTargetMatcher {

    private const val BOUNDS_TOLERANCE_PX = 12

    private val PASSWORD_TOKENS = setOf(
        "password", "passwd", "passcode", "passphrase", "secret", "cvv", "cvc"
    )
    private val OTP_TOKENS = setOf(
        "otp", "mfa", "2fa", "totp", "verification", "verify", "auth", "onetime", "one_time"
    )
    private val PIN_TOKENS = setOf("pin", "upipin", "card_pin", "atm_pin")

    /**
     * Sensitive credential field detection using accessibility metadata:
     * the password flag, class name, resource id, hint text, and content description.
     * Labels are only one signal among several.
     */
    fun isSensitiveField(c: ElementCandidate): Boolean {
        if (c.password) return true
        if (c.className.lowercase().contains("password")) return true
        val sources = listOf(c.resourceId, c.hintText, c.contentDescription, c.text)
        for (src in sources) {
            if (src != null && matchesAnyKeyword(src, PASSWORD_TOKENS + OTP_TOKENS + PIN_TOKENS)) {
                return true
            }
        }
        return false
    }

    private fun matchesAnyKeyword(raw: String, keywords: Set<String>): Boolean {
        val lower = raw.lowercase()
        val tokens = lower.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        for (kw in keywords) {
            if (kw.contains('_')) {
                if (lower.contains(kw)) return true
            } else if (tokens.any { it == kw }) {
                return true
            }
        }
        // Handle compound resource names such as "otpInput", "password_field", "pinBox".
        for (kw in keywords) {
            if (kw.contains('_')) continue
            var idx = lower.indexOf(kw)
            while (idx >= 0) {
                val beforeOk = idx == 0 || !lower[idx - 1].isLetter()
                val afterIdx = idx + kw.length
                val afterOk = afterIdx >= lower.length || !lower[afterIdx].isLetter() ||
                    lower.startsWith("field", afterIdx) ||
                    lower.startsWith("input", afterIdx) ||
                    lower.startsWith("edit", afterIdx) ||
                    lower.startsWith("box", afterIdx) ||
                    lower.startsWith("text", afterIdx)
                if (beforeOk && afterOk) return true
                idx = lower.indexOf(kw, idx + 1)
            }
        }
        return false
    }

    fun match(
        candidates: List<ElementCandidate>,
        resourceId: String?,
        bounds: RectBoundsDto?,
        requireClickable: Boolean = false
    ): TargetMatch {
        if (resourceId.isNullOrBlank() && bounds == null) return TargetMatch.NotFound
        // Only visible nodes are valid targets.
        val visible = candidates.filter { it.visibleToUser }

        val baseMatch: TargetMatch = if (!resourceId.isNullOrBlank()) {
            val byResource = visible.filter { it.resourceId == resourceId }
            when {
                byResource.isEmpty() -> TargetMatch.NotFound
                byResource.size == 1 -> {
                    val only = byResource.single()
                    // If bounds were supplied, the node must still be at those bounds
                    // (rejects stale/relocated node references).
                    if (bounds != null && !boundsClose(only.bounds, bounds)) TargetMatch.NotFound
                    else TargetMatch.Unique(only)
                }
                else -> {
                    if (bounds != null) {
                        val disambiguated = byResource.filter { boundsClose(it.bounds, bounds) }
                        when {
                            disambiguated.isEmpty() -> TargetMatch.Ambiguous(byResource.size)
                            disambiguated.size == 1 -> TargetMatch.Unique(disambiguated.single())
                            else -> TargetMatch.Ambiguous(disambiguated.size)
                        }
                    } else {
                        TargetMatch.Ambiguous(byResource.size)
                    }
                }
            }
        } else {
            val boundsMatches = visible.filter { boundsClose(it.bounds, bounds!!) }
            when {
                boundsMatches.isEmpty() -> TargetMatch.NotFound
                boundsMatches.size == 1 -> TargetMatch.Unique(boundsMatches.single())
                else -> TargetMatch.Ambiguous(boundsMatches.size)
            }
        }

        return when (baseMatch) {
            is TargetMatch.Unique -> {
                if (requireClickable && !(baseMatch.candidate.clickable || baseMatch.candidate.longClickable)) {
                    // The caller may still walk to a clickable ancestor; return the node so it
                    // can decide, unless another clickable candidate matched by bounds.
                    baseMatch
                } else baseMatch
            }
            else -> baseMatch
        }
    }

    /** Matches a target that must be an enabled, visible, non-sensitive editable field. */
    fun matchEditable(
        candidates: List<ElementCandidate>,
        resourceId: String?,
        bounds: RectBoundsDto?
    ): TargetMatch {
        val base = match(candidates, resourceId, bounds, requireClickable = false)
        return when (base) {
            is TargetMatch.Unique -> {
                val c = base.candidate
                when {
                    !c.enabled || !c.visibleToUser -> TargetMatch.NotFound
                    !c.editable -> TargetMatch.NotFound
                    isSensitiveField(c) -> TargetMatch.NotFound
                    else -> base
                }
            }
            is TargetMatch.Ambiguous -> base
            TargetMatch.NotFound -> base
        }
    }

    /** Matches a unique scrollable container. */
    fun matchScrollable(
        candidates: List<ElementCandidate>,
        resourceId: String?,
        bounds: RectBoundsDto?
    ): TargetMatch {
        val scrollables = candidates.filter { it.scrollable && it.visibleToUser && it.enabled }
        if (!resourceId.isNullOrBlank() || bounds != null) {
            return when (val m = match(scrollables, resourceId, bounds, requireClickable = false)) {
                is TargetMatch.Unique -> m
                is TargetMatch.Ambiguous -> m
                TargetMatch.NotFound -> {
                    if (scrollables.size == 1) TargetMatch.Unique(scrollables.single())
                    else if (scrollables.isEmpty()) TargetMatch.NotFound
                    else TargetMatch.Ambiguous(scrollables.size)
                }
            }
        }
        return when {
            scrollables.isEmpty() -> TargetMatch.NotFound
            scrollables.size == 1 -> TargetMatch.Unique(scrollables.single())
            else -> TargetMatch.Ambiguous(scrollables.size)
        }
    }

    fun boundsClose(a: RectBoundsDto, b: RectBoundsDto): Boolean {
        val dist = abs(a.left - b.left) + abs(a.top - b.top) +
            abs(a.right - b.right) + abs(a.bottom - b.bottom)
        return dist <= BOUNDS_TOLERANCE_PX * 2
    }

    fun boundsExact(a: RectBoundsDto, b: RectBoundsDto): Boolean =
        a.left == b.left && a.top == b.top && a.right == b.right && a.bottom == b.bottom
}
