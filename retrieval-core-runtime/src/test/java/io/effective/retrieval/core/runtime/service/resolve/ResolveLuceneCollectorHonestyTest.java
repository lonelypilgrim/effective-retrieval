package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 — Lucene collector ceiling honesty for bare-member resolve queries. */
class ResolveLuceneCollectorHonestyTest {

    @TempDir
    Path projectRoot;

    @Test
    void ownedMemberSurvivesManyBareNameHitsWithUnboundedCollector() {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>();
        artifacts.add(ResolveSymbolTestFixtures.javaClass("java.class:org.example.Owner",
                "Owner", "org.example.Owner"));
        artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:org.example.Owner#needle",
                "needle", "org.example.Owner#needle", "org.example.Owner"));
        for (int i = 0; i < 12; i++) {
            artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:org.example.X" + i + "#needle",
                    "needle", "org.example.X" + i + "#needle", "org.example.X" + i));
        }
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, artifacts);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("Owner#needle", null, 10));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.method:org.example.Owner#needle");
    }

    @Test
    void luceneCollectorCapEmitsTruncationDiagnosticForBareMemberQuery() {
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            artifacts.add(ResolveSymbolTestFixtures.javaMethod("java.method:org.example.X" + i + "#needle",
                    "needle", "org.example.X" + i + "#needle", "org.example.X" + i));
        }
        // Feature 357: the lowered collector cap belongs to THIS test's own Lucene instance.
        RetrievalService service =
                ResolveSymbolTestFixtures.serviceWithCollectorCap(projectRoot, artifacts, 5);
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("needle", null, 10));
        assertThat(outcome.diagnostics()).extracting(d -> d.code())
                .contains(ResolveDiagnosticCodes.CANDIDATE_SCAN_TRUNCATED);
    }
}
