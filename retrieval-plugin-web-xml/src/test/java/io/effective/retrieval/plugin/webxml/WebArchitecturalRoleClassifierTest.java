package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 150 (T018, FR-008/C-1) — {@code web.mapping} → ENTRY; {@code web.servlet}/{@code web.filter}/
 * {@code web.listener} → NO role (no double anchor; their resolved {@code java.class} is the entry).
 */
class WebArchitecturalRoleClassifierTest {

    private final WebArchitecturalRoleClassifier classifier = new WebArchitecturalRoleClassifier();

    @Test
    void webMappingIsEntry() {
        assertThat(classify("web.mapping").role()).isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void servletFilterListenerCarryNoRole() {
        assertThat(classify("web.servlet").role()).isNull();
        assertThat(classify("web.filter").role()).isNull();
        assertThat(classify("web.listener").role()).isNull();
    }

    private io.effective.retrieval.core.api.plugin.RoleClassificationResult classify(String kind) {
        Evidence evidence = new Evidence("web-xml", "WEB-INF/web.xml", 1, 1, "", "x", Confidence.EXACT);
        Artifact artifact = new Artifact(kind + ":WEB-INF/web.xml#x", kind, "root", "x", "x", "x", "x",
                "WEB-INF/web.xml", Map.of(), "web-xml", "artifacts-1", List.of(evidence));
        ProjectProfile profile = new ProjectProfile("p", java.nio.file.Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "artifacts-1");
        return classifier.classify(RoleClassificationContext.forArtifact(profile, artifact, "artifacts-1"));
    }
}
