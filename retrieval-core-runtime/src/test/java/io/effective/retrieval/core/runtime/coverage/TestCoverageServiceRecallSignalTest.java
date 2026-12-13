package io.effective.retrieval.core.runtime.coverage;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 259 lane (caveat) — the {@link TestCoverageService}'s persisted-signal loader: it filters the
 * manifest diagnostics to the generic recall-incompleteness convention and returns empty on any unbound /
 * missing-manifest path (so a caller that cannot load a signal never trips the caveat).
 */
class TestCoverageServiceRecallSignalTest {

    @TempDir
    Path projectRoot;

    @Test
    void recallSignalsAreEmptyWithoutAProjectOrStore() {
        assertThat(TestCoverageService.recallSignals(null, new IndexingManifestStore())).isEmpty();
        assertThat(TestCoverageService.recallSignals(projectRoot, null)).isEmpty();
    }

    @Test
    void recallSignalsAreEmptyWhenNoManifestExists() {
        // No index has been written under projectRoot → no manifest → empty (no caveat).
        assertThat(TestCoverageService.recallSignals(projectRoot, new IndexingManifestStore())).isEmpty();
    }

    @Test
    void serviceWithNullManifestStoreEmitsNoCaveat() {
        // The 3-arg overload (no manifest store) → the legacy path → no signal → no caveat, never throws.
        TestCoverageView view = new TestCoverageService().coverage(projectRoot,
                "java.method:com.x.Foo#bar", null);

        assertThat(view.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
    }

    @Test
    void unboundProjectReturnsNotIndexedWithoutCaveat() {
        TestCoverageView view = new TestCoverageService().coverage(null, "java.method:com.x.Foo#bar",
                null, new IndexingManifestStore());

        assertThat(view.status()).isEqualTo(TestCoverageView.STATUS_NOT_INDEXED);
        assertThat(view.diagnostics()).noneSatisfy(d ->
                assertThat(d.code()).isEqualTo(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND));
    }

    @Test
    void genericSignalFilterIsFrameworkAgnostic() {
        // A direct check that the filter the service uses keys on the suffix only.
        Diagnostic junitSignal = new Diagnostic("tests.recall_incomplete", DiagnosticSeverity.INFO, "x",
                List.of(), null, List.of(), null, "g", "tests-junit");
        Diagnostic ofbizSignal = new Diagnostic("ofbiz.testdef.recall_incomplete", DiagnosticSeverity.INFO,
                "x", List.of(), null, List.of(), null, "g", "ofbiz-testdef");
        Diagnostic unrelated = new Diagnostic("spring.injection_ambiguous", DiagnosticSeverity.WARN, "x",
                List.of(), null, List.of(), null, "g", "spring-beans");

        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal(junitSignal.code())).isTrue();
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal(ofbizSignal.code())).isTrue();
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal(unrelated.code())).isFalse();
    }
}
