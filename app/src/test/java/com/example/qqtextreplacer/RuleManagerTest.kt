package com.example.qqtextreplacer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RuleManagerTest {

    @Test
    fun parseRules_ignoresCommentsBlankLinesAndTrimsWhitespace() {
        val raw = """
            # 这是注释
            测试123 => 我V你50

               hello  =>  world
              # 缩进后的注释也会被忽略
        """.trimIndent()

        val rules = RuleManager.parseRules(raw)

        assertEquals(listOf("测试123", "hello"), rules.keys.toList())
        assertEquals("我V你50", rules["测试123"])
        assertEquals("world", rules["hello"])
    }

    @Test
    fun parseRules_splitsOnFirstSeparatorOnly() {
        val rules = RuleManager.parseRules("a=>b=>c")

        assertEquals("b=>c", rules["a"])
    }

    @Test
    fun parseRules_reportsInvalidLinesWithOneBasedLineNumbers() {
        val analysis = RuleManager.analyzeRules("ok=>yes\nbroken\n=>empty target\n   \n# note\nlast=>")

        assertEquals(listOf("ok", "last"), analysis.rules.keys.toList())
        assertEquals("", analysis.rules["last"])
        assertEquals(listOf(2, 3), analysis.invalidLineNumbers)
        assertEquals(2, analysis.validCount)
        assertEquals(2, analysis.invalidCount)
    }

    @Test
    fun parseRules_laterDuplicateOverridesEarlierOne() {
        val rules = RuleManager.parseRules("a=>1\nb=>2\na=>3")

        assertEquals("3", rules["a"])
        assertEquals("2", rules["b"])
        assertEquals(2, rules.size)
    }

    @Test
    fun parseRules_emptyInputProducesNoRules() {
        assertEquals(emptyMap<String, String>(), RuleManager.parseRules(""))
        assertEquals(emptyMap<String, String>(), RuleManager.parseRules("# only\n\n   "))
    }

    @Test
    fun exactMode_replacesOnlyWhenWholeTextMatches() {
        val rules = RuleManager.parseRules("测试123=>替换成功\nhello=>world")

        assertEquals("替换成功", RuleManager.replaceText("测试123", rules, containsMode = false))
        assertEquals("world", RuleManager.replaceText("hello", rules, containsMode = false))
        assertNull(RuleManager.replaceText("这是测试123呀", rules, containsMode = false))
        assertNull(RuleManager.replaceText("测试", rules, containsMode = false))
        assertNull(RuleManager.replaceText("", rules, containsMode = false))
    }

    @Test
    fun exactMode_returnsNullWhenReplacementIsIdentical() {
        val rules = RuleManager.parseRules("same=>same")

        assertNull(RuleManager.replaceText("same", rules, containsMode = false))
    }

    @Test
    fun containsMode_replacesEveryOccurrence() {
        val rules = RuleManager.parseRules("测试=>验证\n123=>一二三")

        assertEquals(
            "验证成功，验证一二三和验证一二三",
            RuleManager.replaceText("测试成功，测试123和测试123", rules, containsMode = true)
        )
        assertNull(RuleManager.replaceText("没有命中", rules, containsMode = true))
    }

    @Test
    fun containsMode_isSinglePassPerRuleAndAppliesRulesInOrder() {
        val rules = RuleManager.parseRules("A=>AA")

        // 同一条规则不会对刚生成的文本再次生效（不存在无限替换）。
        assertEquals("AA", RuleManager.replaceText("A", rules, containsMode = true))

        val chained = RuleManager.parseRules("A=>B\nB=>C")
        assertEquals("C", RuleManager.replaceText("A", chained, containsMode = true))
    }

    @Test
    fun emptyReplacementDeletesMatchedText() {
        val containsRules = RuleManager.parseRules("广告=>")
        assertEquals("这是消息", RuleManager.replaceText("这是广告消息", containsRules, containsMode = true))

        val exactRules = RuleManager.parseRules("广告=>")
        assertEquals("", RuleManager.replaceText("广告", exactRules, containsMode = false))
    }

    @Test
    fun replacementTreatsRegexAndDollarSignsLiterally() {
        val containsRules = RuleManager.parseRules("price=>\$1\\n.*")
        assertEquals(
            "value: \$1\\n.*!",
            RuleManager.replaceText("value: price!", containsRules, containsMode = true)
        )
    }

    @Test
    fun emptyRulesNeverReplace() {
        assertNull(RuleManager.replaceText("测试123", emptyMap(), containsMode = false))
        assertNull(RuleManager.replaceText("测试123", emptyMap(), containsMode = true))
    }
}
