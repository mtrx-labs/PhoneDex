package com.phonedex.agent.accessibility

import com.phonedex.agent.core.RectBoundsDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityTargetMatcherTest {

    private fun candidate(
        key: String,
        id: String? = null,
        bounds: RectBoundsDto = RectBoundsDto(100, 100, 500, 200),
        editable: Boolean = false,
        clickable: Boolean = false,
        enabled: Boolean = true,
        visible: Boolean = true,
        password: Boolean = false,
        hint: String? = null,
        text: String? = null,
        className: String = "android.widget.EditText"
    ) = ElementCandidate(
        nodeKey = key,
        resourceId = id,
        text = text,
        hintText = hint,
        contentDescription = null,
        className = className,
        bounds = bounds,
        clickable = clickable,
        longClickable = false,
        editable = editable,
        scrollable = false,
        enabled = enabled,
        visibleToUser = visible,
        password = password
    )

    @Test
    fun `exact resource id match selects unique target`() {
        val nodes = listOf(
            candidate("a", id = "com.app:id/search", editable = true),
            candidate("b", id = "com.app:id/other", editable = true)
        )
        val result = AccessibilityTargetMatcher.matchEditable(
            nodes,
            "com.app:id/search",
            RectBoundsDto(100, 100, 500, 200)
        )
        assertTrue(result is TargetMatch.Unique)
        assertEquals("a", (result as TargetMatch.Unique).candidate.nodeKey)
    }

    @Test
    fun `missing target is not found and never falls back to first editable`() {
        val nodes = listOf(candidate("first", id = "com.app:id/search", editable = true))
        val result = AccessibilityTargetMatcher.matchEditable(
            nodes,
            "com.app:id/missing",
            RectBoundsDto(100, 100, 500, 200)
        )
        assertEquals(TargetMatch.NotFound, result)
    }

    @Test
    fun `ambiguous duplicate resource ids are rejected unless bounds disambiguate`() {
        val nodes = listOf(
            candidate("a", id = "com.app:id/entry", editable = true, bounds = RectBoundsDto(100, 100, 500, 200)),
            candidate("b", id = "com.app:id/entry", editable = true, bounds = RectBoundsDto(100, 400, 500, 500))
        )
        assertEquals(TargetMatch.Ambiguous(2), AccessibilityTargetMatcher.matchEditable(nodes, "com.app:id/entry", null))

        val disambiguated = AccessibilityTargetMatcher.matchEditable(
            nodes,
            "com.app:id/entry",
            RectBoundsDto(100, 400, 500, 500)
        )
        assertTrue(disambiguated is TargetMatch.Unique)
        assertEquals("b", (disambiguated as TargetMatch.Unique).candidate.nodeKey)
    }

    @Test
    fun `password metadata is detected without relying only on labels`() {
        assertTrue(AccessibilityTargetMatcher.isSensitiveField(candidate("pw", password = true)))
        assertTrue(AccessibilityTargetMatcher.isSensitiveField(candidate("pw2", id = "com.bank:id/password_input")))
        assertTrue(AccessibilityTargetMatcher.isSensitiveField(candidate("otp", id = "com.app:id/otpInput")))
        assertTrue(AccessibilityTargetMatcher.isSensitiveField(candidate("pin", hint = "Enter PIN")))
        assertTrue(AccessibilityTargetMatcher.isSensitiveField(candidate("cvv", hint = "CVV")))
        assertFalse(AccessibilityTargetMatcher.isSensitiveField(candidate("search", id = "com.app:id/search")))
    }

    @Test
    fun `sensitive editable fields are rejected as text targets`() {
        val nodes = listOf(
            candidate("pw", id = "com.app:id/password", editable = true, password = true)
        )
        assertEquals(
            TargetMatch.NotFound,
            AccessibilityTargetMatcher.matchEditable(nodes, "com.app:id/password", RectBoundsDto(100, 100, 500, 200))
        )
    }

    @Test
    fun `disabled invisible and non-editable nodes are rejected`() {
        val disabled = listOf(candidate("a", id = "com.app:id/f", editable = true, enabled = false))
        val invisible = listOf(candidate("a", id = "com.app:id/f", editable = true, visible = false))
        val readOnly = listOf(candidate("a", id = "com.app:id/f", editable = false, clickable = true))
        val bounds = RectBoundsDto(100, 100, 500, 200)

        assertEquals(TargetMatch.NotFound, AccessibilityTargetMatcher.matchEditable(disabled, "com.app:id/f", bounds))
        assertEquals(TargetMatch.NotFound, AccessibilityTargetMatcher.matchEditable(invisible, "com.app:id/f", bounds))
        assertEquals(TargetMatch.NotFound, AccessibilityTargetMatcher.matchEditable(readOnly, "com.app:id/f", bounds))
    }

    @Test
    fun `bounds-only matching rejects ambiguous overlapping candidates`() {
        val nodes = listOf(
            candidate("a", id = "com.app:id/a", bounds = RectBoundsDto(100, 100, 500, 200)),
            candidate("b", id = "com.app:id/b", bounds = RectBoundsDto(100, 100, 500, 200))
        )
        assertEquals(
            TargetMatch.Ambiguous(2),
            AccessibilityTargetMatcher.match(nodes, null, RectBoundsDto(100, 100, 500, 200))
        )
    }

    @Test
    fun `moved node bounds are rejected as stale target`() {
        val nodes = listOf(candidate("a", id = "com.app:id/f", editable = true, bounds = RectBoundsDto(100, 400, 500, 500)))
        val staleBounds = RectBoundsDto(100, 100, 500, 200)
        assertEquals(
            TargetMatch.NotFound,
            AccessibilityTargetMatcher.matchEditable(nodes, "com.app:id/f", staleBounds)
        )
    }
}
