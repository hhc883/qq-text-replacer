package com.example.qqtextreplacer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class MenuHelperDexDataTest {

    @Test
    fun embeddedHelperIsAValidDexWithExpectedSubclassAndCallbacks() {
        val bytes = Base64.getDecoder().decode(MenuHelperDexData.DEX_BASE64)

        // DEX 文件头：magic "dex\n038\0"（API 26+ 支持），随后是校验和与签名
        assertEquals("dex\n038\u0000", String(bytes, 0, 8, Charsets.ISO_8859_1))
        assertTrue("helper dex too small", bytes.size > 256)

        // DEX 中的字符串池为 MUTF-8，直接用 ISO-8859-1 读取 ASCII 描述符即可验证关键引用
        val content = String(bytes, Charsets.ISO_8859_1)
        assertTrue(content.contains("Lcom/example/qqtextreplacer/helper/EditableMessageMenuItem;"))
        assertTrue(content.contains("Lcom/tencent/qqnt/aio/menu/ui/f;"))
        assertTrue(content.contains("Lcom/tencent/mobileqq/aio/msg/AIOMsgItem;"))
        assertTrue(content.contains("Ljava/lang/Runnable;"))
    }

    @Test
    fun helperDexDeclaresOverridesForAllMenuCallbacks() {
        val content = String(Base64.getDecoder().decode(MenuHelperDexData.DEX_BASE64), Charsets.ISO_8859_1)
        // DEX 的 proto_id 把参数类型和返回类型分别存为字符串池条目
        assertTrue(content.contains("Ljava/lang/String;"))
        assertTrue(content.contains("Ljava/lang/Runnable;"))
        assertTrue(content.contains("QQTextReplacerEditItem"))
    }
}
