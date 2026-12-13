package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T103 (diff-gate Important #1, FR-007) — the EntityQuery fluent path honors the delegator receiver
 * gate: EntityQuery.use(nonDelegator).from("Party") → 0 edges, 0 diagnostics (parity with the plain
 * non-delegator receiver gate, T063). EntityQuery.use(delegator).from("Party") still mints a read.
 */
class OfbizEntityQueryReceiverGateTest {

    @TempDir
    Path projectRoot;

    @Test
    void entityQueryUseNonDelegatorIsHonestlySilent() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/Eq.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.util.EntityQuery;
                        public class Eq {
                            Object someOther;
                            Object run() throws Exception {
                                // use(someOther) — NOT a delegator → no edge, no diagnostic.
                                return EntityQuery.use(someOther).from("Party").queryOne();
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        assertThat(run.links).isEmpty();
        assertThat(run.linkContext.diagnostics()).isEmpty();
        assertThat(run.linkContext.diagnosticSummaries()).isEmpty();
    }

    @Test
    void entityQueryUseDelegatorStillMintsRead() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .writeJava("EntityQueryForm");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        assertThat(run.linksOfType("reads")).hasSize(1);
    }

    @Test
    void twoSameTargetCallSitesInOneMethodStayDistinctEdges() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/Twice.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        public class Twice {
                            private final Delegator delegator;
                            Twice(Delegator delegator) { this.delegator = delegator; }
                            void run() {
                                delegator.findOne("Party", false);
                                delegator.findOne("Party", false);
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        // Two reads edges to the same PARTY table, but DISTINCT ids (line-qualified) → no collapse.
        assertThat(run.linksOfType("reads")).hasSize(2);
        assertThat(run.linksOfType("reads")).extracting(Link::id)
                .doesNotHaveDuplicates();
    }
}
