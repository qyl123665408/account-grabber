package com.qyl.accountgrabber.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManualAccountRulesTest {

    @Test
    fun `normalizes username by trimming outer whitespace`() {
        assertEquals("QMJU872", ManualAccountRules.normalizeUsername("  QMJU872 \t"))
    }

    @Test
    fun `rejects blank account or password after trimming`() {
        assertEquals("账号不能为空", ManualAccountRules.validateInput("   ", "Groups1234"))
        assertEquals("账号不能为空", ManualAccountRules.validateInput("\t", "\t"))
        assertEquals("密码不能为空", ManualAccountRules.validateInput("QMJU872", "   "))
        assertNull(ManualAccountRules.validateInput("QMJU872", "Groups1234"))
    }

    @Test
    fun `accepts password with inner space and does not share fields`() {
        assertNull(ManualAccountRules.validateInput("QMJU872", "Pass 1234"))
        assertEquals("QMJU872", ManualAccountRules.normalizeUsername(" QMJU872 "))
    }

    @Test
    fun `rejects duplicate account and full group with expected messages`() {
        assertNull(ManualAccountRules.validateDuplicate(false))
        assertEquals("该账号已存在", ManualAccountRules.validateDuplicate(true))
        assertNull(ManualAccountRules.validateCapacity(2, 3))
        assertEquals("该组已满，请选择其他分组或新建分组", ManualAccountRules.validateCapacity(3, 3))
        assertEquals("该组已满，请选择其他分组或新建分组", ManualAccountRules.validateCapacity(4, 3))
    }
}