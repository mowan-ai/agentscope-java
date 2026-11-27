# Remote filesystem existence query memory fix

Goal: avoid reading and deserializing every historical file to check a missing session file, while preserving exact-file, directory-prefix and namespace isolation semantics.

Evidence: deployed JFR allocation stacks lead through TranscriptMiddleware → SessionTree.restoreFromMirror → OverlayFilesystem.read → RemoteFilesystem.exists → searchAllItems → JdbcStore.search. A test user's namespace contains approximately 48MB of file JSON. The current 100-call diagnostic peaks above 2GB, then live data returns to approximately 146MB after GC; state-cache retention is a separate unresolved issue.

1. Add regression tests: JDBC-backed filesystem existence must succeed even when unrelated stored values contain invalid JSON; verify missing paths, exact files, nested directories, escaped wildcard characters and namespace boundaries. Confirm these fail with the current scan.
2. Add compatible BaseStore default existence/key-prefix methods, with JDBC implementations selecting only a constant for exact checks or matching keys for prefixes, returning at the first literal match. RemoteFilesystem uses those instead of loading all items. Other filesystem operations retain their behavior; no schema changes or new caches.
3. Run targeted red/green tests, full framework verify and BOM synchronization. Assign a fresh private version (never overwrite mowan.4). Publish only after verification and remote version uniqueness checks.
4. Upgrade the business dependency, run Agent verify, push main, wait for Drone and check actual deployed dependency/health. Compare a bounded real diagnostic load and allocation profile with identical request shape. Keep ASR failures separate from memory results.
5. Report evidence and limitations, send results through Gmail, preserve Sunday quota-reset test. Do not describe cache retention as fixed or heap expansion as a root-cause solution.
