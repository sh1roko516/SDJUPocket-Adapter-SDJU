package com.sh1roko.sdjupocket.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BoundedJsonTest {
    private fun invalid(text: String, depth: Int = 16) {
        val error = assertThrows(IllegalArgumentException::class.java) { boundedJsonObject(text, depth) }
        assertNull(error.cause)
        assertFalse(error.message.orEmpty().contains("sensitive"))
    }

    @Test fun readsOneObjectAndIgnoresPunctuationInsideEscapedStrings() {
        val raw = """{"list":[{"k\u0065y":"sensitive [\"/] :{}; # '=' \\"}],"zero":0}"""
        val row = boundedJsonObject(raw, 3).getJSONArray("list").getJSONObject(0)
        assertEquals("sensitive [\"/] :{}; # '=' \\", row.getString("key"))
        invalid(raw, 2)
    }

    @Test fun rejectsRepeatedKeysEvenInArrayMembersAndEscapedSpellings() {
        invalid("""{"data":1,"data":0}""")
        invalid("""{"items":[{"id":1,"\u0069d":2}]}""")
        invalid("""{"a":{"x":1},"a":{"y":2}}""")
        assertEquals(2, boundedJsonObject("""{"a":{"x":1},"b":{"x":2}}""", 2).length())
    }

    @Test fun rejectsDeepInputBeforeParsingAndRejectsTrailingContent() {
        invalid("""{"a":""" + "[".repeat(100000) + "0" + "]".repeat(100000) + "}")
        invalid("{}", 33)
        invalid("{}", 0)
        for (text in listOf(
            "[]", """{"sensitive":""", """{}sensitive""", "{}\u0000{}", "{'sensitive':2}",
            """{"a":0 /* sensitive */}""", """{"a":0}{}""", """{"a"=0}""",
        )) invalid(text)
    }
}
