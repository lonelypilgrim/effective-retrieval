package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageService;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 259 — cross-lane oracle through the REAL coordinator + ServiceLoader. One fixture exercises:
 * lane (a) base-class/inherited recall, lane (b) OFBiz testdef suites, and the lane-(caveat) FR-018
 * round-trip (a plugin emits the persisted {@code tests.recall_incomplete} signal → the core caveat
 * {@code test_coverage.recall_lower_bound} fires on a still-unlinked subject — NO hand-seeded diagnostic).
 */
class TestLinkageRecall259RuntimeTest {

    @TempDir
    Path projectRoot;

    @Test
    void inheritedAndTestdefRecallPlusPersistedCaveatRoundTrip() throws IOException {
        // ---- production code under test ----
        write("src/main/java/com/acme/PaymentService.java",
                "package com.acme;\npublic class PaymentService {\n  public void charge() {}\n}\n");
        write("src/main/java/com/acme/Delegator.java",
                "package com.acme;\npublic class Delegator {\n  public void store() {}\n}\n");
        // A genuinely-unlinked-but-real production class (no test links it directly).
        write("src/main/java/com/acme/Untested.java",
                "package com.acme;\npublic class Untested {\n  public void run() {}\n}\n");

        // ---- lane (a): a base class providing an inherited @Test, and a subclass with no local @Test ----
        write("src/test/java/com/acme/AbstractServiceTest.java",
                "package com.acme;\nimport org.junit.jupiter.api.Test;\n"
                        + "abstract class AbstractServiceTest {\n  @Test void shouldCharge() {}\n}\n");
        // PaymentServiceTest inherits shouldCharge() — recognized & attributed to the subclass.
        write("src/test/java/com/acme/PaymentServiceTest.java",
                "package com.acme;\nclass PaymentServiceTest extends AbstractServiceTest {\n}\n");
        // A test-shaped class whose ancestor is UNRESOLVED → emits tests.recall_incomplete (the signal).
        write("src/test/java/com/acme/MysteryServiceTest.java",
                "package com.acme;\n"
                        + "public class MysteryServiceTest extends com.external.AbstractBigTests {\n}\n");

        // ---- lane (b): an OFBiz testdef suite pointing at DelegatorUnitTests (resolves to Delegator) ----
        write("src/main/java/com/acme/DelegatorUnitTests.java",
                "package com.acme;\npublic class DelegatorUnitTests {\n}\n");
        write("framework/base/testdef/basetests.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<test-suite suite-name=\"basetests\">\n"
                        + "  <junit-test-suite class-name=\"com.acme.DelegatorUnitTests\"/>\n"
                        + "</test-suite>\n");

        IndexingManifest manifest = indexManifest();
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot));

        // SC-005 — lane (a): the inherited test links PaymentServiceTest → PaymentService (inbound tests
        // count 0 → ≥1 on PaymentService).
        List<Link> paymentTests = testsLinksTo(snapshot, "java.class:com.acme.PaymentService");
        assertThat(paymentTests).extracting(Link::sourceId)
                .contains("test.junit.method:com.acme.PaymentServiceTest#shouldCharge");

        // SC-004 — lane (b): the testdef suite links its synthetic source → Delegator (inbound count 0 → ≥1).
        List<Link> delegatorTests = testsLinksTo(snapshot, "java.class:com.acme.Delegator");
        assertThat(delegatorTests).extracting(Link::sourceId)
                .contains("test.junit.method:com.acme.DelegatorUnitTests#ofbizTestdefSuite");
        assertThat(delegatorTests).extracting(Link::producer).contains("ofbiz-testdef");

        // FR-018 round-trip — the recall signal is PERSISTED in the manifest (generic suffix match), NOT
        // hand-seeded.
        List<Diagnostic> persistedSignals = manifest.diagnostics().stream()
                .filter(d -> TestCoverageDiagnosticCodes.isRecallIncompleteSignal(d.code()))
                .toList();
        assertThat(persistedSignals).as("a plugin emitted a persisted recall-incompleteness signal")
                .isNotEmpty();

        // The TestCoverageService loads the manifest signal and the read model fires the caveat on the
        // still-unlinked production class (Untested).
        TestCoverageView untestedView = new TestCoverageService().coverage(projectRoot,
                "java.class:com.acme.Untested", new GraphSnapshotStore(), new IndexingManifestStore());
        assertThat(untestedView.diagnostics()).anySatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));

        // T071 parity — get_test_coverage and a direct read-model call agree on the exact caveat code +
        // message for the same target (the recommend path delegates to the SAME read model).
        TestCoverageView direct = new TestCoverageReadModel().coverage(snapshot,
                "java.class:com.acme.Untested", persistedSignals);
        Diagnostic viaService = caveat(untestedView.diagnostics());
        Diagnostic viaModel = caveat(direct.diagnostics());
        assertThat(viaService.code()).isEqualTo(viaModel.code());
        assertThat(viaService.message()).isEqualTo(viaModel.message());
        assertThat(viaService.recommendedAction()).isEqualTo(viaModel.recommendedAction());

        // The well-linked PaymentService must NOT receive the caveat (it has a tests link) only if it has
        // CALL evidence; here it is naming-only so the conservative project-level signal MAY surface it.
        // The binding guard is: a corpus with NO signal would NOT fire — covered by the unit suite.
    }

    private static Diagnostic caveat(List<Diagnostic> diagnostics) {
        return diagnostics.stream()
                .filter(d -> TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND.equals(d.code()))
                .findFirst().orElseThrow();
    }

    private static List<Link> testsLinksTo(GraphSnapshot snapshot, String targetId) {
        List<Link> result = new ArrayList<>();
        for (Link link : snapshot.linksTo(targetId)) {
            if (link.type().equals("tests")) {
                result.add(link);
            }
        }
        return result;
    }

    private IndexingManifest indexManifest() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
