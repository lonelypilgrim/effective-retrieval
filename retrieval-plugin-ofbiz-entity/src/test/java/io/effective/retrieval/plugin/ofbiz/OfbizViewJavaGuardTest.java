package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T069 (US3, FR-004a/SC-013) — from("OrderHeaderAndItems") (a declared view) → 0 tables, 0 edges,
 * one view_entity_skipped (NOT entity_not_modeled).
 */
class OfbizViewJavaGuardTest {

    @TempDir
    Path projectRoot;

    @Test
    void javaViewCallEmitsViewSkippedNotEntityNotModeled() {
        OfbizFixture fixture = OfbizFixture.at(projectRoot)
                .write("entitydef/entitymodel.xml", """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <entitymodel>
                            <view-entity entity-name="OrderHeaderAndItems"/>
                        </entitymodel>
                        """)
                .writeJava("ViewCall");
        OfbizUs3Support run = OfbizUs3Support.index(fixture, projectRoot);

        // No physical table for the view; no edge for the view call.
        assertThat(run.tables()).isEmpty();
        assertThat(run.links).isEmpty();
        // entity_not_modeled must NOT fire for a known view.
        assertThat(run.summary("ofbiz.entity.entity_not_modeled")).isEmpty();
        // The view-skip fires (XML declaration owns it). The Java leg does not double-count (T093).
        assertThat(run.artifactContext.diagnosticSummaries()).anyMatch(
                s -> "ofbiz.entity.view_entity_skipped".equals(s.code()) && s.totalCount() == 1);
    }
}
