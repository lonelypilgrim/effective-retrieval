package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T030, FR-009/FR-010): DETECT-AND-SURFACE — requesting status twice on an incompatible index
 * returns the IDENTICAL structured status AND does not mutate the workspace (every workspace file's bytes are
 * unchanged). Mere detection never rebuilds/deletes/mutates.
 */
class DetectIsSideEffectFreeTest {
    @TempDir
    Path projectRoot;

    @Test
    void repeatedDetectionIsIdempotentAndDoesNotMutateWorkspace() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);
        IncompatibleIndexTestSupport.setManifestFingerprint(root, "1", "10.1", "effective-retrieval/1");

        Path workspace = IndexingCoordinator.workspacePath(root);
        TreeMap<String, String> before = digestTree(workspace);

        RetrievalStatus first = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);
        RetrievalStatus second = IncompatibleIndexTestSupport.freshService(root).loadStoredIndex(root);

        // Idempotent: identical freshness + diagnostic code + details across both calls.
        assertThat(first.freshness()).isEqualTo("INCOMPATIBLE");
        assertThat(second.freshness()).isEqualTo(first.freshness());
        assertThat(second.diagnostics().get(0).code()).isEqualTo(first.diagnostics().get(0).code());
        assertThat(second.diagnostics().get(0).details()).isEqualTo(first.diagnostics().get(0).details());

        // Side-effect-free: every workspace file's bytes are unchanged by detection.
        TreeMap<String, String> after = digestTree(workspace);
        assertThat(after).isEqualTo(before);
    }

    private static TreeMap<String, String> digestTree(Path root) throws Exception {
        TreeMap<String, String> digests = new TreeMap<>();
        try (var walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                digests.put(root.relativize(p).toString(),
                        HexFormat.of().formatHex(md.digest(Files.readAllBytes(p))));
            }
        }
        return digests;
    }
}
