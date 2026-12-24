package com.qyl.accountgrabber.data.export

import com.qyl.accountgrabber.model.AccountInfo
import com.qyl.accountgrabber.model.AccountStatus
import com.qyl.accountgrabber.model.ExportFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountExportFieldsTest {

    private val autoSaved = AccountInfo(
        id = 1,
        groupId = 21,
        groupName = "分组 21",
        username = "QMJU872",
        password = "Groups1234",
        initPassword = "809954",
        status = AccountStatus.SUCCESS,
        createdAt = 1_700_000_000_000,
        sourceTaskId = 91,
        sourceSlot = 0,
        attemptId = "att-1",
    )

    private val manualAdded = AccountInfo(
        id = 2,
        groupId = 21,
        groupName = "分组 21",
        username = "MANUAL001",
        password = "ManualPass123",
        initPassword = null,
        status = AccountStatus.SUCCESS,
        createdAt = 1_700_000_100_000,
        sourceTaskId = null,
        sourceSlot = null,
        attemptId = null,
    )

    @Test
    fun `csv keeps account in username and current password in password column`() {
        val csv = Exporter.buildCsv(listOf(autoSaved, manualAdded), includeInitPassword = false, withBom = false)
        assertTrue(csv.contains("QMJU872,Groups1234"))
        assertTrue(csv.contains("MANUAL001,ManualPass123"))
        assertFalse("默认导出不包含初始密码", csv.contains("809954"))
        assertFalse("初始密码不能出现在账号列", csv.contains("809954,Groups1234"))
    }

    @Test
    fun `include init password adds separate trailing column not account column`() {
        val csv = Exporter.buildCsv(listOf(autoSaved), includeInitPassword = true, withBom = false)
        val header = csv.lineSequence().first()
        assertTrue(header.endsWith(",initPassword"))
        val row = csv.trimEnd().lineSequence().last()
        assertTrue(row.contains("QMJU872,Groups1234,"))
        assertTrue(row.endsWith(",success,809954"))
    }

    @Test
    fun `txt and json use username and password and export manual account`() {
        val txt = Exporter.buildTxt(listOf(autoSaved, manualAdded), includeInitPassword = false)
        assertTrue(txt.contains("QMJU872,Groups1234"))
        assertTrue(txt.contains("MANUAL001,ManualPass123"))
        assertFalse(txt.contains("809954"))

        val json = Exporter.buildJson(listOf(manualAdded), pretty = false, includeInitPassword = false)
        assertTrue(json.contains("\"username\":\"MANUAL001\""))
        assertTrue(json.contains("\"password\":\"ManualPass123\""))
        assertFalse(json.contains("initPassword"))

        val jsonWithInit = Exporter.buildJson(listOf(autoSaved), pretty = false, includeInitPassword = true)
        assertTrue(jsonWithInit.contains("\"username\":\"QMJU872\""))
        assertTrue(jsonWithInit.contains("\"password\":\"Groups1234\""))
        assertTrue(jsonWithInit.contains("\"initPassword\":\"809954\""))
    }

    @Test
    fun `build dispatches all formats with same field semantics`() {
        val csv = Exporter.build(ExportFormat.CSV, listOf(manualAdded), includeInitPassword = false)
        val txt = Exporter.build(ExportFormat.TXT, listOf(manualAdded), includeInitPassword = false)
        val json = Exporter.build(ExportFormat.JSON, listOf(manualAdded), includeInitPassword = false).replace(" ", "")
        assertTrue(csv.contains("MANUAL001,ManualPass123"))
        assertTrue(txt.contains("MANUAL001,ManualPass123"))
        assertTrue(json.contains("\"username\":\"MANUAL001\""))
        assertTrue(json.contains("\"password\":\"ManualPass123\""))
    }
}