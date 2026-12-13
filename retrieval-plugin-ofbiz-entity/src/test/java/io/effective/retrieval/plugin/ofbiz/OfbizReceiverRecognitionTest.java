package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T100 — receiver recognition (FR-007): a {@code this.delegator} field-access receiver and a
 * delegator-suffixed variable name ({@code myDelegator}) ARE recognized; a plainly-named service
 * variable is NOT. Distinct from T063 (which uses a typed non-delegator interface).
 */
class OfbizReceiverRecognitionTest {

    @TempDir
    Path projectRoot;

    @Test
    void thisFieldAccessAndDelegatorSuffixedNamesAreRecognized() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/Receivers.java", """
                        package com.example;
                        import org.apache.ofbiz.entity.Delegator;
                        public class Receivers {
                            private final Delegator delegator;
                            Receivers(Delegator delegator) { this.delegator = delegator; }
                            Object a() { return this.delegator.findOne("Party", false); }
                            Object b(Delegator myDelegator) { return myDelegator.findOne("Party", false); }
                            Object c(Object service) {
                                // 'service' is not a delegator receiver → no edge.
                                return ((Receivers) null);
                            }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        // Two recognized reads (this.delegator + myDelegator), both to PARTY.
        assertThat(run.linksOfType("reads")).hasSize(2);
        assertThat(run.linksOfType("reads")).allSatisfy(l ->
                assertThat(l.targetId()).isEqualTo(
                        "db.table:catalog=@missing;schema=@missing;table=u:PARTY"));
    }

    @Test
    void plainServiceVariableReceiverIsNotRecognized() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .writeResource("golden-entitymodel.xml", "entitydef/entitymodel.xml")
                .write("src/main/java/com/example/Service.java", """
                        package com.example;
                        public class Service {
                            interface Repo { Object findOne(String n, boolean c); }
                            Repo service;
                            Object run() { return service.findOne("Party", false); }
                        }
                        """);
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);
        assertThat(run.links).isEmpty();
        assertThat(run.linkContext.diagnostics()).isEmpty();
    }
}
