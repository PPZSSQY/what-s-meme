package com.ohmymeme.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ShortcutDraftTest {
    @Test fun liveInputWinsEvenWithoutATextEvent() {
        assertEquals("新".repeat(30),ShortcutDraft.select("新".repeat(32),false,"旧",false,99999))
    }
    @Test fun emptyOrProtectedDoesNotReuseDraft() {
        assertEquals("",ShortcutDraft.select("",false,"旧",true,1))
        assertEquals("",ShortcutDraft.select(null,true,"旧",true,1))
        assertEquals("",ShortcutDraft.select("敏感",true,"旧",true,1))
    }
    @Test fun missingNodeRequiresFreshSameWindow() {
        assertEquals("刚输入",ShortcutDraft.select(null,false,"刚输入",true,10))
        assertEquals("",ShortcutDraft.select(null,false,"旧",false,1))
        assertEquals("",ShortcutDraft.select(null,false,"旧",true,15000))
    }
}
