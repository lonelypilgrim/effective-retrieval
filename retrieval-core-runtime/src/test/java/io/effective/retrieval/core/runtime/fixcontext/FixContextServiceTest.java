package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 086 — T015: the shared service resolves the on-disk snapshot per call, returns the not-indexed
 * envelope on degenerate inputs, never throws, and delegates a happy path to the pure read model.
 */
class FixContextServiceTest {

    private final FixContextService service = new FixContextService();
    private static final String SUBJECT = "java.method:com.example.Svc#m()";

    @Test
    void nullProjectRootYieldsNotIndexed() {
        assertThat(service.assemble(null, SUBJECT, new GraphSnapshotStore()).status())
                .isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }

    @Test
    void nullStoreYieldsNotIndexed(@TempDir Path root) {
        assertThat(service.assemble(root, SUBJECT, null).status())
                .isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }

    @Test
    void missingSnapshotYieldsNotIndexed(@TempDir Path root) {
        assertThat(service.assemble(root, SUBJECT, new GraphSnapshotStore()).status())
                .isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }

    @Test
    void unboundRetrievalServiceReturnsNotIndexedWithoutThrowing() {
        // A default (unbound) RetrievalService has no projectRoot → the shared service path yields the
        // not-indexed envelope (FR-016: never throws on degenerate inputs).
        io.effective.retrieval.core.runtime.service.RetrievalService service =
                new io.effective.retrieval.core.runtime.service.RetrievalService();
        FixContextPacket packet = service.assembleFixContext(SUBJECT);
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
        assertThat(packet.subject()).isNull();
    }

    @Test
    void unreadableSnapshotYieldsNotIndexed(@TempDir Path root) throws Exception {
        // A snapshot file that exists but is not a valid snapshot → load throws → not-indexed (never bubbles).
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(snapshotPath.getParent());
        Files.writeString(snapshotPath, "not-a-valid-snapshot");
        assertThat(service.assemble(root, SUBJECT, new GraphSnapshotStore()).status())
                .isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }

    @Test
    void loadsOnDiskSnapshotAndAssemblesPacket(@TempDir Path root) throws Exception {
        GraphSnapshotStore store = new GraphSnapshotStore();
        String callee = "java.method:com.example.Dao#persist()";
        GraphSnapshot snap = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .add(callee, "java.method", "persist", "b/Dao.java")
                .calls(SUBJECT, callee, Confidence.INFERRED, "declaring-class-fallback", 3)
                .build();
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(snapshotPath.getParent());
        store.save(snapshotPath, snap);

        FixContextPacket packet = service.assemble(root, SUBJECT, store);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.subject().id()).isEqualTo(SUBJECT);
        assertThat(packet.callees().neighbors()).singleElement().satisfies(n -> {
            assertThat(n.targetId()).isEqualTo(callee);
            assertThat(n.resolutionStrategy()).isEqualTo("declaring-class-fallback");
            assertThat(n.candidateCount()).isEqualTo(3);
        });
    }
}
