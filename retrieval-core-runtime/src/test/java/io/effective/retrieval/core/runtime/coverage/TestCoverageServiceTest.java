package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 113 — TQ-004: shared service resolves the on-disk snapshot; not-indexed on absence; never throws. */
class TestCoverageServiceTest {

    private final TestCoverageService service = new TestCoverageService();
    private static final String TEST = "test.junit.method:com.example.GreeterServiceTest#shouldGreet";
    private static final String IMPL = "java.method:com.example.GreeterServiceImpl#greet()";

    @Test
    void nullProjectRootYieldsNotIndexed() {
        assertThat(service.coverage(null, TEST, new GraphSnapshotStore()).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
    }

    @Test
    void nullStoreYieldsNotIndexed(@TempDir Path root) {
        assertThat(service.coverage(root, TEST, null).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
    }

    @Test
    void missingSnapshotYieldsNotIndexed(@TempDir Path root) {
        assertThat(service.coverage(root, TEST, new GraphSnapshotStore()).status())
                .isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
    }

    @Test
    void loadsOnDiskSnapshotAndComputesCoverage(@TempDir Path root) throws Exception {
        GraphSnapshotStore store = new GraphSnapshotStore();
        GraphSnapshot snap = CoverageFixtures.builder()
                .add(TEST, "test.junit.method", "shouldGreet")
                .add(IMPL, "java.method", "greet")
                .add("java.class:com.example.GreeterServiceImpl", "java.class", "GreeterServiceImpl")
                .declares("java.class:com.example.GreeterServiceImpl", IMPL)
                .calls(TEST, IMPL, Confidence.INFERRED)
                .build();
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(snapshotPath.getParent());
        store.save(snapshotPath, snap);

        TestCoverageView view = service.coverage(root, TEST, store);

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(view.entries()).singleElement()
                .satisfies(e -> {
                    assertThat(e.targetId()).isEqualTo(IMPL);
                    assertThat(e.evidence()).isEqualTo(TestCoverageView.EVIDENCE_CALL);
                    assertThat(e.confidence()).isEqualTo("INFERRED");
                });
    }
}
