package io.github.xiaocan.database;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoGrabMigrationContractTest {

    @Test
    void existingDatabaseMigrationIsNonDestructiveAndComplete() throws Exception {
        String sql = Files.readString(Path.of("migrations", "001_auto_grab_monitor.sql"))
                .toLowerCase(Locale.ROOT);

        assertFalse(sql.contains("drop table"));
        assertTrue(sql.contains("start_at"));
        assertTrue(sql.contains("interval_minutes"));
        assertTrue(sql.contains("next_run_at"));
        assertTrue(sql.contains("auto_stopped"));
        assertTrue(sql.contains("grab_run_id"));
        assertTrue(sql.contains("information_schema.statistics"));
        assertTrue(sql.contains("add index `idx_status_next_run`"));
        assertTrue(sql.contains("create table if not exists `xiaocan_account`"));
        assertTrue(sql.contains("create table if not exists `xiaocan_grab_attempt`"));
        assertTrue(sql.contains("pending、failed、unknown、success"));
    }
}
