package com.qyl.accountgrabber.data.db

import org.junit.Assert.assertEquals
import org.junit.Test
import java.sql.DriverManager

class Migration5To6Test {

    @Test
    fun `resets legacy non-zero success delay to zero and keeps existing config`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { st ->
                st.execute("CREATE TABLE configs (id INTEGER PRIMARY KEY, base_url TEXT NOT NULL, success_delay_sec INTEGER NOT NULL DEFAULT 0)")
                st.execute("INSERT INTO configs (id, base_url, success_delay_sec) VALUES (1, 'http://127.0.0.1:8080/mock/', 210)")
            }
            conn.createStatement().use { st ->
                st.execute(Migration5To6Sql.RESET_SUCCESS_DELAY_SEC)
            }
            conn.createStatement().use { st ->
                st.executeQuery("SELECT base_url, success_delay_sec FROM configs WHERE id = 1").use { rs ->
                    rs.next()
                    assertEquals("http://127.0.0.1:8080/mock/", rs.getString(1))
                    assertEquals("V1.014 旧成功等待值应清零", 0, rs.getInt(2))
                }
            }
        }
    }
}