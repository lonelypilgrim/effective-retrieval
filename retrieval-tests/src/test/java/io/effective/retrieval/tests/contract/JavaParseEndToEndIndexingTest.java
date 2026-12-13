package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 end-to-end: drives the modern-syntax recall fix and the parse-seam language-level diagnostic
 * through the REAL {@link io.effective.retrieval.core.runtime.index.IndexingCoordinator} + the full
 * ServiceLoader plugin set (not the standalone extractor the unit tests in
 * {@code retrieval-plugin-java-source} exercise via an explicitly-pinned {@code ParseService}). This is the
 * only test that proves the seam holds across the persisted-snapshot + manifest boundary of a complete index
 * run: the run resolves ONE language level (via {@code ParseService.forRun(ExtractionContext)} inside the
 * coordinator), reports it once, and the modern class survives into the on-disk graph snapshot.
 *
 * <ul>
 *   <li>(a) recall end-to-end — the sealed + pattern-matching-{@code switch} + {@code List.getFirst()} class
 *       lands as a typed {@code java.class:*} artifact in the PERSISTED snapshot (the host JDK level the run
 *       resolves comfortably accepts the modern syntax that regressed at Java 17).</li>
 *   <li>(b) per-run enricher seam — the auto-on ASM enricher, built once per run via {@code
 *       AsmBytecodeEnricher.forRun(EnricherContext)} inside the coordinator and fed the shared {@code
 *       ParseRunState}, self-skips over this source-only tree with EXACTLY ONE {@code java.parse.asm.skipped}
 *       INFO carrying {@code reason=no-roots} in the run manifest — proving the seam's per-run diagnostic
 *       reaches the manifest once (not once-per-extractor) across the full pipeline.</li>
 * </ul>
 *
 * <p>(c) ASM-enrichment end-to-end with a token in {@code searchableText} is intentionally NOT asserted here:
 * ContractFixture indexes a source-only tree and wiring compiled {@code .class} bytecode + an explicit {@code
 * bytecodeRoots} profile through the real coordinator is impractical without a build step. The enricher's
 * source-wins / token-emission path is covered by the targeted enricher tests in {@code retrieval-java-parse};
 * what this test adds end-to-end is the enricher's auto-skip wiring (its {@code asm.skipped} INFO is the only
 * {@code java-parse}-produced diagnostic that the coordinator surfaces into the manifest over a source tree).
 */
class JavaParseEndToEndIndexingTest {

    @TempDir
    static Path projectRoot;

    private static ContractFixture.IndexedRun run;

    @BeforeAll
    static void indexOnce() throws Exception {
        run = ContractFixture.indexModernSyntaxFixture(projectRoot, ContractFixture.plugins());
    }

    @Test
    void modernSyntaxClassSurvivesIntoThePersistedSnapshot() {
        // Recall fix end-to-end: the modern class is a typed java.class artifact in the loaded snapshot, and
        // the legacy sibling is present too (so a failure means "modern syntax dropped", not "nothing indexed").
        List<String> classIds = classIds();
        assertThat(classIds)
                .contains("java.class:com.acme.svc.SourceFragmentService",
                        "java.class:com.acme.svc.Nothing",
                        "java.class:com.acme.svc.LegacyService");

        // The recovered artifact is genuinely typed (kind java.class, java-source producer), not a stub.
        Artifact modern = run.snapshot().artifact("java.class:com.acme.svc.SourceFragmentService").orElseThrow();
        assertThat(modern.kind()).isEqualTo("java.class");
        assertThat(modern.qualifiedName()).isEqualTo("com.acme.svc.SourceFragmentService");
    }

    @Test
    void recoveredModernClassBringsItsMembersAndDeclaresLinkIntoTheSnapshot() {
        // Recall recovers the WHOLE declaration subtree, not just the bare type node: the modern class's
        // methods are present as typed java.method artifacts and the structural declares link reaches the
        // persisted graph (a stub-only recovery would leave the members and the edge missing).
        String methodPrefix = "java.method:com.acme.svc.SourceFragmentService#describe(";
        Artifact describe = null;
        for (Artifact a : run.snapshot().artifacts()) {
            if (a.id().startsWith(methodPrefix)) {
                describe = a;
            }
        }
        assertThat(describe).as("recovered modern class exposes its describe(...) method artifact").isNotNull();
        assertThat(describe.kind()).isEqualTo("java.method");
        assertThat(describe.qualifiedName()).startsWith("com.acme.svc.SourceFragmentService#describe(");

        boolean declares = false;
        for (Link l : run.snapshot().linksFrom("java.class:com.acme.svc.SourceFragmentService")) {
            if ("declares".equals(l.type()) && l.targetId().equals(describe.id())) {
                declares = true;
            }
        }
        assertThat(declares)
                .as("the recovered modern class declares its describe(...) method in the persisted graph")
                .isTrue();
    }

    @Test
    void asmEnricherSelfSkipsExactlyOncePerRunOverSourceOnlyTree() {
        // Per-run enricher seam: the auto-on ASM enricher is built ONCE per run (forRun(EnricherContext) in
        // the coordinator, sharing the run's ParseRunState) and, finding no compiled bytecode roots, emits a
        // single asm.skipped INFO into the manifest — not one per routed extractor.
        // Codes are stable machine-readable contract strings (JavaParseDiagnosticCodes.ASM_SKIPPED /
        // .PRODUCER); asserting the literals keeps this cross-module test off the parse-seam compile classpath.
        List<Diagnostic> skipped = run.manifest().diagnostics().stream()
                .filter(d -> "java.parse.asm.skipped".equals(d.code()))
                .toList();
        assertThat(skipped).hasSize(1);

        Diagnostic d = skipped.get(0);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(d.producer()).isEqualTo("java-parse");
        assertThat(d.details()).containsEntry("reason", "no-roots");
        // Feature 278 / CG6 (SC-003/RC-003/FR-008): the no-roots record reaches the PERSISTED manifest
        // surface MCP/CLI read after a run, carrying its actionable recovery hint — the operator can tell
        // heuristic-only call edges from a missing-bytecode-roots cause without reparsing prose.
        assertThat(d.recommendedAction())
                .isEqualTo("Build the project (compile classes) or set java-parse.bytecodeRoots.");
    }

    @Test
    void noParseFailureOrRecallMissForTheModernClassEndToEnd() {
        // The whole point of the recall fix: at the run's resolved level the modern class neither fails to
        // parse nor trips the recall-miss detector anywhere in the real pipeline.
        assertThat(run.manifest().diagnostics()).noneSatisfy(d -> {
            assertThat(d.code()).isEqualTo("java.recall.typed-miss");
            assertThat(String.valueOf(d.details().get("fqn"))).contains("SourceFragmentService");
        });
        assertThat(run.manifest().diagnostics()).noneSatisfy(d -> {
            assertThat(d.code()).isEqualTo("io.parse_failure");
            assertThat(String.valueOf(d.details().get("path"))).contains("SourceFragmentService");
        });
    }

    private List<String> classIds() {
        List<String> ids = new java.util.ArrayList<>();
        run.snapshot().artifacts().forEach(a -> {
            if (a.id().startsWith("java.class:")) {
                ids.add(a.id());
            }
        });
        return ids;
    }
}
