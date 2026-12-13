package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiagnosticSummary;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T070 (US3, FR-009/SC-015) — multiple HEURISTIC edges (mixed reads + at least one writes) →
 * budgeted reduced_precision summary: sampled≤10, exact total covers BOTH reads and writes, exact
 * omitted.
 */
class OfbizReducedPrecisionBudgetTest {

    @TempDir
    Path projectRoot;

    @Test
    void reducedPrecisionIsBudgetSampledOverAllHeuristicEdges() {
        // The Overflow fixture mixes 11 findOne (reads) + 1 create (writes) over 12 distinct
        // unmodeled entities → 12 HEURISTIC edges.
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <entity entity-name="Anchor"/>
                        </entitymodel>
                        """)
                .writeJava("Overflow");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        // 12 HEURISTIC edges total: 11 reads + 1 writes.
        assertThat(run.linksOfType("reads")).hasSize(11);
        assertThat(run.linksOfType("writes")).hasSize(1);

        DiagnosticSummary summary = run.summary("ofbiz.entity.reduced_precision").getFirst();
        assertThat(summary.totalCount()).isEqualTo(12);
        assertThat(summary.sampledCount()).isEqualTo(10);
        assertThat(summary.omittedCount()).isEqualTo(2);
    }
}
