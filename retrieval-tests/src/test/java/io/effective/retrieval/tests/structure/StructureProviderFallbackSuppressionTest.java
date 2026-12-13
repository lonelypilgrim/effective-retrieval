package io.effective.retrieval.tests.structure;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 063 — end-to-end proof (FR-006) that registering the FreeMarker and Spring
 * Security structure providers via {@code META-INF/services} (discovered by
 * {@link StructureProviderRegistry#fromServiceLoader()}) makes
 * {@link ArtifactStructureService} produce rich sections AND suppress the
 * {@code artifact_structure.generic_fallback} diagnostic for {@code ftl.template} and
 * {@code security.rule}. A wrong class name in either service file would leave the
 * registry empty for that kind and re-trigger the fallback — caught here.
 */
class StructureProviderFallbackSuppressionTest {

    private final ArtifactStructureService service =
            new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());

    @Test
    void ftlTemplateGetsRichSectionsAndNoGenericFallback() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("modelVars", List.of(mapOf("name", "user", "line", 6)));
        fields.put("includes", List.of(mapOf("path", "/inc/header.ftl", "line", 2)));
        Artifact ftl = artifact("ftl.template:WEB-INF/ftl/detail.ftl", "ftl.template", "detail.ftl", fields,
                "freemarker", "WEB-INF/ftl/detail.ftl");
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(ftl), List.of());

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of(ftl.id()), List.of());

        assertThat(codes(result)).doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.sections()).extracting(StructureSection::name)
                .containsExactly("includes", "modelVars");
    }

    @Test
    void securityRuleGetsRichSectionAndNoGenericFallback() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("pattern", "/setup/analytics/**");
        fields.put("access", "hasRole('ROLE_REPORTS_ACCESS')");
        Artifact rule = artifact("security.rule:applicationContext-security.xml:19:0", "security.rule",
                "/setup/analytics/**", fields, "spring-security",
                "src/main/resources/applicationContext-security.xml");
        GraphSnapshot snapshot = new GraphSnapshotStore().build("gen-1", "gen-1", List.of(rule), List.of());

        ArtifactStructure result = service.describe(snapshot, StructureRequest.of(rule.id()), List.of());

        assertThat(codes(result)).doesNotContain("artifact_structure.generic_fallback");
        assertThat(result.sections()).extracting(StructureSection::name).containsExactly("rule");
        assertThat(result.sections().get(0).items()).extracting(item -> item.label() + "=" + item.value())
                .containsExactly("pattern=/setup/analytics/**", "access=hasRole('ROLE_REPORTS_ACCESS')");
    }

    private static List<String> codes(ArtifactStructure result) {
        return result.diagnostics().stream().map(Diagnostic::code).toList();
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static Artifact artifact(String id, String kind, String name, Map<String, Object> fields,
            String producer, String sourcePath) {
        return new Artifact(id, kind, "module", name, name, kind + " " + name, name, sourcePath, fields,
                producer, "gen-1",
                List.of(new Evidence(producer, sourcePath, 1, 1, "", "test", Confidence.EXACT)));
    }
}
