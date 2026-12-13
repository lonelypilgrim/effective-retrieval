package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — the remaining delegator verbs in an end-to-end run (findByPrimaryKey, findAll,
 * makeValidValue, removeByCondition) AND the FQCN reconstruction for a method declared inside a
 * NESTED type (the enclosing-type walk must qualify Outer.Inner).
 */
class OfbizScannerVerbsAndFqcnTest {

    @TempDir
    Path projectRoot;

    @Test
    void remainingVerbsClassifyCorrectly() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/MoreVerbs.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        public class MoreVerbs {
                            private final Delegator delegator;
                            MoreVerbs(Delegator delegator) { this.delegator = delegator; }
                            void run() throws Exception {
                                delegator.findByPrimaryKey("Party");   // reads
                                delegator.findAll("Party");            // reads
                                delegator.makeValidValue("OrderHeader"); // writes
                                delegator.removeByCondition("PartyRole"); // writes
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        assertThat(run.linksOfType("reads")).hasSize(2);
        assertThat(run.linksOfType("writes")).hasSize(2);
    }

    @Test
    void nestedTypeMethodFqcnIsQualifiedWithTheEnclosingType() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/Outer.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        public class Outer {
                            static class Inner {
                                private final Delegator delegator;
                                Inner(Delegator delegator) { this.delegator = delegator; }
                                Object load() { return delegator.findOne("Party", false); }
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        Link reads = run.linksOfType("reads").getFirst();
        assertThat(reads.sourceId())
                .isEqualTo("java.method:com.example.Outer.Inner#load()");
    }
    /**
     * Feature 519: java-source stores a local class under every enclosing type, so a delegator call in a local
     * class's method is sourced at {@code Outer.Local}, the id java-source mints (before 519 both spelled it
     * {@code com.example.Local}). The scanner mirrors java-source's walk; this pins the mirror.
     */
    @Test
    void localTypeMethodFqcnIsQualifiedWithItsEnclosingTypes() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/Outer.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        public class Outer {
                            void schedule() {
                                class Local {
                                    private final Delegator delegator;
                                    Local(Delegator delegator) { this.delegator = delegator; }
                                    Object load() { return delegator.findOne("Party", false); }
                                }
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        assertThat(run.linksOfType("reads")).extracting(Link::sourceId)
                .containsExactly("java.method:com.example.Outer.Local#load()");
    }
}
