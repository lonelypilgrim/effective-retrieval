package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.DiagnosticSummary;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — entity_not_modeled is deduped PER DISTINCT entity-name (not per call site): two distinct
 * unmodeled entities → exactly TWO entity_not_modeled (one each), even with repeated call sites.
 */
class OfbizNotModeledMultiEntityTest {

    @TempDir
    Path projectRoot;

    @Test
    void twoDistinctUnmodeledEntitiesYieldExactlyTwoDiagnostics() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <entity entity-name="Anchor"/>
                        </entitymodel>
                        """)
                .write("src/main/java/com/example/Two.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        public class Two {
                            private final Delegator delegator;
                            Two(Delegator delegator) { this.delegator = delegator; }
                            void run() {
                                delegator.findOne("Alpha", false);
                                delegator.findOne("Alpha", false);
                                delegator.findOne("Beta", false);
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        // Three reads edges (one per call site), targeting ALPHA(x2) + BETA.
        assertThat(run.linksOfType("reads")).hasSize(3);
        // But exactly TWO entity_not_modeled (deduped per entity-name: Alpha, Beta).
        DiagnosticSummary notModeled = run.summary("ofbiz.entity.entity_not_modeled").getFirst();
        assertThat(notModeled.totalCount()).isEqualTo(2);
    }
}
