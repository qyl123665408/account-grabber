package com.qyl.accountgrabber.data.db

import org.junit.Assert.assertEquals
import org.junit.Test
import java.sql.DriverManager

class Migration4To5Test {

    @Test
    fun `adds success delay column with zero default for existing config rows`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { st ->
                st.execute("CREATE TABLE configs (id INTEGER PRIMARY KEY, base_url TEXT NOT NULL)")
                st.execute("INSERT INTO configs (id, base_url) VALUES (1, 'http://127.0.0.1:8080/mock/')")
                st.execute(Migration4To5Sql.ADD_SUCCESS_DELAY_SEC)
            }
            conn.createStatement().use { st ->
                st.executeQuery("SELECT success_delay_sec FROM configs WHERE id = 1").use { rs ->
                    rs.next()
                    assertEquals("V1.013 旧配置升级后成功延迟默认 0 秒", 0, rs.getInt(1))
                }
            }
        }
    }
}