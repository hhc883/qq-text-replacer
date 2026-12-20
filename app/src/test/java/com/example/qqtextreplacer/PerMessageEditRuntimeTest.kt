package com.example.qqtextreplacer

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PerMessageEditRuntimeTest {

    @After
    fun tearDown() {
        // 清空当前测试线程可能残留的状态
        while (PerMessageEditRuntime.popBinding() != null) {
            // drain
        }
        PerMessageEditRuntime.setBypassed(false)
    }

    @Test
    fun emptyStack_neverSuppressesGlobalRules() {
        assertFalse(PerMessageEditRuntime.shouldSuppressGlobalRules("原文"))
        assertNull(PerMessageEditRuntime.peekBinding())
        assertFalse(PerMessageEditRuntime.isBypassed())
    }

    @Test
    fun bindingWithOverride_suppressesGlobalRulesOnlyForOriginalText() {
        val binding = PerMessageEditRuntime.Binding(
            msgKey = "1:peer:100",
            originalText = "原文",
            overrideText = "改后",
            rootView = null
        )
        PerMessageEditRuntime.pushBinding(binding)

        assertTrue(PerMessageEditRuntime.shouldSuppressGlobalRules("原文"))
        assertFalse(PerMessageEditRuntime.shouldSuppressGlobalRules("改后"))
        assertFalse(PerMessageEditRuntime.shouldSuppressGlobalRules("其它文本"))

        assertSame(binding, PerMessageEditRuntime.popBinding())
        assertFalse(PerMessageEditRuntime.shouldSuppressGlobalRules("原文"))
    }

    @Test
    fun bindingWithoutOverride_neverSuppressesGlobalRules() {
        PerMessageEditRuntime.pushBinding(
            PerMessageEditRuntime.Binding("1:peer:100", "原文", null, null)
        )

        assertFalse(PerMessageEditRuntime.shouldSuppressGlobalRules("原文"))
        assertFalse(PerMessageEditRuntime.shouldSuppressGlobalRules("改后"))
    }

    @Test
    fun nestedBindings_arePoppedInLifoOrder() {
        val outer = PerMessageEditRuntime.Binding("1:a:1", "外层", "外层改", null)
        val inner = PerMessageEditRuntime.Binding("1:a:2", "内层", "内层改", null)

        PerMessageEditRuntime.pushBinding(outer)
        PerMessageEditRuntime.pushBinding(inner)

        // 栈顶（内层）优先
        assertTrue(PerMessageEditRuntime.shouldSuppressGlobalRules("内层"))
        assertFalse(PerMessageEditRuntime.shouldSuppressGlobalRules("外层"))

        assertSame(inner, PerMessageEditRuntime.popBinding())
        assertTrue(PerMessageEditRuntime.shouldSuppressGlobalRules("外层"))
        assertSame(outer, PerMessageEditRuntime.popBinding())
        assertNull(PerMessageEditRuntime.popBinding())
    }

    @Test
    fun bypassFlag_roundTrips() {
        assertFalse(PerMessageEditRuntime.isBypassed())
        PerMessageEditRuntime.setBypassed(true)
        assertTrue(PerMessageEditRuntime.isBypassed())
        PerMessageEditRuntime.setBypassed(false)
        assertFalse(PerMessageEditRuntime.isBypassed())
    }
}
