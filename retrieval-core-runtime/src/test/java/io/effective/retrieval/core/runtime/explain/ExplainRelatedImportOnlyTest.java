package io.effective.retrieval.core.runtime.explain;

import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.T;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.TYPE;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.U;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.V;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T032, W6, R6): {@code explain_related} with {@code to} (through traverse) proves no relation over an
 * unused import and echoes {@code linkSites} on a sited hop; without {@code to} (the flow walk) it does not follow
 * an import-only link unless the link scope names its type.
 */
class ExplainRelatedImportOnlyTest {

    @TempDir
    Path projectRoot;

    @Test
    void targetModeProvesNoRelationOverAnUnusedImport() {
        ExplainRelatedFormatter formatter = new ExplainRelatedFormatter(ImportOnlyWalkFixture.service(projectRoot),
                null);

        ProofTrace none = formatter.formatTargetMode(ExplainRelatedRequest.of(V, T));
        assertThat(none.paths()).isEmpty();
        assertThat(none.whyNot()).isNotNull();

        ProofTrace proved = formatter.formatTargetMode(ExplainRelatedRequest.of(U, T));
        assertThat(proved.paths()).singleElement().satisfies(path -> assertThat(path.hops()).singleElement()
                .satisfies(hop -> {
                    assertThat(hop.linkType()).isEqualTo(TYPE);
                    assertThat(hop.linkSites()).containsExactly("field");
                }));
    }

    @Test
    void theFlowWalkFollowsItOnlyWhenScoped() {
        RetrievalService service = ImportOnlyWalkFixture.service(projectRoot);

        assertThat(steps(service, V, Set.of())).isEmpty();
        // Depth 2: past T the unscoped walk also follows T's declares link to a().
        assertThat(steps(service, U, Set.of())).containsExactly(T, ImportOnlyWalkFixture.A);
        assertThat(steps(service, V, Set.of(TYPE))).containsExactly(T);
    }

    private static List<String> steps(RetrievalService service, String entry, Set<String> scope) {
        RetrievalControls d = RetrievalControls.defaults();
        RetrievalControls controls = new RetrievalControls(d.minScore(), d.maxResults(), d.maxResponseSize(),
                d.maxHops(), 2, d.bm25MaxCandidates(), d.includeLowConfidence(), scope, Set.of(), d.detailLevel());
        return service.explainFlow(new FlowExplanationQuery(entry, controls, Set.of(), null)).steps().stream()
                .map(FlowStep::artifactId).toList();
    }
}
