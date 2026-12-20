package com.example.qqtextreplacer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class QqReflectionTest {

    private class FakeMsgItem(private val record: Any?) {
        fun getMsgRecord(): Any? = record
    }

    private class FakeRecord(
        val msgId: Long,
        val chatType: Int,
        val peerUid: String,
        val elements: List<Any>
    )

    private class FakeElement(val textElement: Any?)

    private class FakeTextElement(val content: String)

    // 没有同名字段、只有 getXxx() 方法的对象
    private class GetterOnlyItem {
        fun getMsgRecord(): Any = GetterOnlyRecord()
    }

    private class GetterOnlyRecord {
        fun getMsgId(): Long = 42L
        fun getChatType(): Int = 1
        fun getPeerUid(): String = "u_getter"
        fun getElements(): List<Any> = listOf(GetterOnlyElement())
    }

    private class GetterOnlyElement {
        fun getTextElement(): Any = GetterOnlyText()
    }

    private class GetterOnlyText {
        fun getContent(): String = "getter 消息"
    }

    @Test
    fun describesPlainTextMessageWithStableKey() {
        val record = FakeRecord(
            msgId = 987654321L,
            chatType = 2,
            peerUid = "u_group_peer",
            elements = listOf(FakeElement(FakeTextElement("你好，世界")))
        )

        val data = QqReflection.describeEditableMessage(FakeMsgItem(record))

        assertNotNull(data)
        assertEquals("2:u_group_peer:987654321", data!!.msgKey)
        assertEquals("你好，世界", data.originalText)
    }

    @Test
    fun joinsMultipleTextElementsInOrder() {
        val record = FakeRecord(
            msgId = 1L,
            chatType = 1,
            peerUid = "u_friend",
            elements = listOf(
                FakeElement(FakeTextElement("第一段")),
                FakeElement(FakeTextElement("-第二段"))
            )
        )

        val data = QqReflection.describeEditableMessage(FakeMsgItem(record))

        assertEquals("第一段-第二段", data?.originalText)
    }

    @Test
    fun rejectsNonTextMessages() {
        // 含图片/卡片等没有 textElement 的元素：不提供逐条修改
        val record = FakeRecord(
            msgId = 2L,
            chatType = 1,
            peerUid = "u_friend",
            elements = listOf(FakeElement(FakeTextElement("文字")), FakeElement(null))
        )

        assertNull(QqReflection.describeEditableMessage(FakeMsgItem(record)))
    }

    @Test
    fun rejectsEmptyContentAndMissingRecord() {
        val empty = FakeRecord(
            msgId = 3L,
            chatType = 1,
            peerUid = "u_friend",
            elements = listOf(FakeElement(FakeTextElement("")))
        )
        assertNull(QqReflection.describeEditableMessage(FakeMsgItem(empty)))
        assertNull(QqReflection.describeEditableMessage(FakeMsgItem(null)))
        assertNull(QqReflection.describeEditableMessage(null))
    }

    @Test
    fun supportsGetterOnlyObjects() {
        // 没有同名字段、只有 getXxx() 方法的对象也应能解析
        val data = QqReflection.describeEditableMessage(GetterOnlyItem())

        assertEquals("1:u_getter:42", data?.msgKey)
        assertEquals("getter 消息", data?.originalText)
    }
}
