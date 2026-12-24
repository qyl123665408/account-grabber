package com.qyl.accountgrabber.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager

class Migration6To7Test {

    @Test
    fun `migration6to7 creates daily tables and adds config and log columns with defaults`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { st ->
                st.execute("CREATE TABLE configs (id INTEGER PRIMARY KEY, base_url TEXT NOT NULL)")
                st.execute("INSERT INTO configs (id, base_url) VALUES (1, 'https://example.test/')")
                st.execute("CREATE TABLE logs (id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, level TEXT NOT NULL, step TEXT NOT NULL, message TEXT NOT NULL)")
                st.execute("INSERT INTO logs (time, level, step, message) VALUES (100, 'INFO', 'STEP', 'legacy')")
                Migration6To7Sql.statements.forEach { st.execute(it) }
            }
            conn.createStatement().use { st ->
                st.executeQuery("SELECT daily_config_json, last_automation_mode FROM configs WHERE id = 1").use { rs ->
                    rs.next()
                    assertEquals("", rs.getString(1))
                    assertEquals("claim", rs.getString(2))
                }
            }
            conn.createStatement().use { st ->
                st.executeQuery("SELECT daily_run_id FROM logs WHERE id = 1").use { rs ->
                    rs.next()
                    assertEquals(null, rs.getObject(1))
                }
            }
            conn.createStatement().use { st ->
                st.executeQuery("SELECT name FROM sqlite_master WHERE type='index' AND name IN ('index_daily_batches_run_date','index_daily_runs_batch_id_account_id','index_daily_runs_account_id')").use { rs ->
                    val names = mutableListOf<String>()
                    while (rs.next()) names += rs.getString(1)
                    assertEquals(3, names.size)
                }
            }
            conn.createStatement().use { st ->
                // run_date 唯一索引应生效
                st.execute("INSERT INTO daily_batches (run_date,status,scope,group_ids_json,targets_json,config_snapshot_json,created_at,started_at) VALUES ('2026-12-24','RUNNING','ALL','[]','{}','{}',1,1)")
                var failed = false
                try {
                    st.execute("INSERT INTO daily_batches (run_date,status,scope,group_ids_json,targets_json,config_snapshot_json,created_at,started_at) VALUES ('2026-12-24','RUNNING','ALL','[]','{}','{}',2,2)")
                } catch (_: Throwable) {
                    failed = true
                }
                assertTrue("run_date 唯一约束应拒绝同日重复批次", failed)
            }
            conn.createStatement().use { st ->
                st.execute("INSERT INTO daily_runs (batch_id,account_id,username,group_id,status,shelf_count,like_count,read_count,sign_in_done,claim_done,cleanup_done,logout_done,attempt_count,last_step,source_slot,created_at,updated_at) VALUES (1,9,'daily001',3,'PENDING',0,0,0,0,0,0,0,0,'',0,1,1)")
                st.executeQuery("SELECT status, username FROM daily_runs WHERE batch_id=1").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("PENDING", rs.getString(1))
                    assertEquals("daily001", rs.getString(2))
                }
            }
            assertNotNull(conn)
        }
    }
}