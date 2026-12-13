package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 edge cases — the AST scanner / link extractor honest-silence corners: a delegator call in a
 * constructor body or field initializer (no java.method anchor → skipped), an unqualified call (no
 * receiver → not a delegator call), an EntityQuery.from with a non-EntityQuery root, and the full
 * reads/writes classification coverage (findByAnd, createOrStore, makeValue, removeByAnd).
 */
class OfbizScannerEdgeCaseTest {

    @TempDir
    Path projectRoot;

    @Test
    void delegatorCallInConstructorBodyHasNoMethodAnchorAndIsSkipped() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/CtorCall.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        public class CtorCall {
                            private final Delegator delegator;
                            public CtorCall(Delegator delegator) {
                                this.delegator = delegator;
                                delegator.findOne("Party", false);
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        // The constructor-body call has no java.method to anchor → no edge (v1 scope).
        assertThat(run.links).isEmpty();
    }

    @Test
    void unqualifiedCallIsNotADelegatorCall() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/Unqualified.java", """
                        package com.example;
                        public class Unqualified {
                            Object findOne(String name, boolean useCache) { return null; }
                            Object run() { return findOne("Party", false); }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        assertThat(run.links).isEmpty();
        assertThat(run.linkContext.diagnostics()).isEmpty();
    }

    @Test
    void entityQueryFromWithNonEntityQueryRootIsNotRecognized() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/FakeFrom.java", """
                        package com.example;
                        public class FakeFrom {
                            interface Builder { Builder use(Object o); Builder from(String s); Object queryOne(); }
                            Builder other;
                            Object run() throws Exception {
                                // .from on a non-EntityQuery fluent root → not a delegator read.
                                return other.use(this).from("Party").queryOne();
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        assertThat(run.links).isEmpty();
        assertThat(run.linkContext.diagnostics()).isEmpty();
    }

    @Test
    void fullReadsAndWritesClassificationCoverage() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/AllVerbs.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        public class AllVerbs {
                            private final Delegator delegator;
                            AllVerbs(Delegator delegator) { this.delegator = delegator; }
                            void run() throws Exception {
                                delegator.findByAnd("Party");        // reads
                                delegator.findList("Party");         // reads
                                delegator.createOrStore("OrderHeader"); // writes
                                delegator.makeValue("OrderHeader");  // writes
                                delegator.removeByAnd("PartyRole");  // writes
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        assertThat(run.linksOfType("reads")).hasSize(2);
        assertThat(run.linksOfType("writes")).hasSize(3);
    }
}
