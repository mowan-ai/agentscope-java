package io.agentscope.harness.agent.filesystem;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.remote.RemoteFilesystem;
import io.agentscope.harness.agent.filesystem.remote.store.InMemoryStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RemoteFilesystemExistenceTest {
    @Test
    void defaultStoreMethodsPreservePagingAndLegacyDirectoryKeys() {
        InMemoryStore store = new InMemoryStore();
        List<String> ns = List.of("users", "test");
        for (int i = 0; i < 150; i++) {
            store.put(ns, "/a" + i, Map.of("content", "body"));
        }
        store.put(ns, "z-directory/child", Map.of("content", "body"));
        store.put(List.of("users", "test", "nested"), "/nested/child", Map.of());
        RemoteFilesystem fs = new RemoteFilesystem(store, ns);
        RuntimeContext rc = RuntimeContext.empty();
        assertTrue(fs.exists(rc, "/a1"));
        assertTrue(fs.exists(rc, "/z-directory"));
        assertTrue(fs.exists(rc, "/nested"));
        assertFalse(fs.exists(rc, "/z"));
        assertFalse(fs.exists(rc, "/missing"));
        assertFalse(new RemoteFilesystem(store, List.of("users", "other")).exists(rc, "/nested"));
    }
}
