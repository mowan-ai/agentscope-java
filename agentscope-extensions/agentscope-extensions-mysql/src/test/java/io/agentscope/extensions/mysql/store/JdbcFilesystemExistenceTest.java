package io.agentscope.extensions.mysql.store;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.remote.RemoteFilesystem;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

class JdbcFilesystemExistenceTest {
    @TempDir Path directory;

    @Test
    void existenceChecksDoNotDecodeFileBodies() throws Exception {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + directory.resolve("store.db"));
        JdbcStore store =
                JdbcStore.builder(dataSource)
                        .dialect(new SqliteJdbcStoreDialect())
                        .initializeSchema(true)
                        .build();
        // Deliberately invalid JSON: presence checks must not inspect or deserialize bodies.
        try (Connection c = dataSource.getConnection();
                PreparedStatement s =
                        c.prepareStatement("INSERT INTO agentscope_store VALUES (?, ?, ?, 1, 0)")) {
            for (String key :
                    List.of(
                            "/large.jsonl",
                            "/folder/child.jsonl",
                            "legacy/child",
                            "/a%_!/child",
                            "/other/child")) {
                s.setString(1, "users\u001ftest\u001fsessions\u001f");
                s.setString(2, key);
                s.setString(3, "invalid JSON body");
                s.executeUpdate();
            }
        }
        RemoteFilesystem fs = new RemoteFilesystem(store, List.of("users", "test", "sessions"));
        RuntimeContext rc = RuntimeContext.empty();
        assertTrue(fs.exists(rc, "/large.jsonl"));
        assertTrue(fs.exists(rc, "/folder"));
        assertTrue(fs.exists(rc, "/folder/"));
        assertTrue(fs.exists(rc, "/legacy"));
        assertTrue(fs.exists(rc, "/a%_!"));
        assertFalse(fs.exists(rc, "/a"));
        assertFalse(fs.exists(rc, "/FOLDER"));
        assertFalse(fs.exists(rc, "/missing.jsonl"));
        assertFalse(fs.exists(rc, "/fold"));
        assertFalse(new RemoteFilesystem(store, List.of("users", "tes")).exists(rc, "/folder"));
        assertFalse(new RemoteFilesystem(store, List.of("users", "other")).exists(rc, "/folder"));
    }
}
