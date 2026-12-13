package contract;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.plugin.java.JavaArtifactFields;
import io.effective.retrieval.plugin.java.JavaExtractionDiagnosticCodes;
import io.effective.retrieval.plugin.java.JavaSourceArtifactExtractor;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JavaExtractorArtifactContractTest {
    @Test
    void javaArtifactsExposeStableKindsFieldsEvidenceAndNoRawSource() {
        List<Artifact> artifacts = new JavaSourceArtifactExtractor().extract(Path.of("samples/sample-enterprise-app"));

        Artifact service = artifact(artifacts, "java.class:com.example.orders.OrderService");
        Artifact constructor = artifact(artifacts, "java.constructor:com.example.orders.OrderService#<init>(OrderDao)");
        Artifact method = artifact(artifacts, "java.method:com.example.orders.OrderService#loadOrder(String)");
        Artifact field = artifact(artifacts, "java.field:com.example.orders.OrderService#orderDao");

        assertThat(service.kind()).isEqualTo("java.class");
        assertThat(constructor.kind()).isEqualTo("java.constructor");
        assertThat(method.kind()).isEqualTo("java.method");
        assertThat(field.kind()).isEqualTo("java.field");
        assertThat(service.fields()).containsEntry(JavaArtifactFields.PACKAGE_NAME, "com.example.orders")
                .containsEntry(JavaArtifactFields.DECLARATION_KIND, "class")
                .containsEntry(JavaArtifactFields.SOURCE_ROOT, "src/main/java")
                .containsEntry(JavaArtifactFields.TEST_SCOPE, false);
        assertThat(method.fields()).containsEntry(JavaArtifactFields.RETURN_TYPE, "String")
                .containsEntry(JavaArtifactFields.CONTAINING_TYPE, "com.example.orders.OrderService");
        assertThat(field.fields()).containsEntry(JavaArtifactFields.FIELD_TYPE, "OrderDao")
                .containsEntry(JavaArtifactFields.FINAL, true);
        assertThat(service.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo("src/main/java/com/example/orders/OrderService.java");
            assertThat(evidence.lineStart()).isEqualTo(4);
            assertThat(evidence.lineEnd()).isEqualTo(14);
            assertThat(evidence.snippet()).isEqualTo("Java class com.example.orders.OrderService");
        });
        assertThat(artifacts).allSatisfy(artifact -> assertThat(artifact.fields())
                .doesNotContainKeys("body", "methodBody", "bodyPreview", "snippet", "rawSource", "sourceText", "source"));
    }

    @Test
    void javaPluginDescriptorAdvertisesCallsAndDeclaresDiagnosticsAndLifecycleMetadata() throws IOException {
        String descriptor = Files.readString(projectPath(
                "retrieval-plugin-java-source/src/main/resources/META-INF/retrieval-plugin.yml"));
        JavaSourceRetrievalPlugin plugin = new JavaSourceRetrievalPlugin();

        // Feature 075: the java plugin now also produces `declares` (type → member) links.
        // Feature 273 (CG1): the java plugin additionally produces three inheritance edge types —
        // `extends` / `implements` / `overrides` — appended AFTER `has_risk` (plan-pinned tail order
        // so the existing prefix stays byte-stable; purely additive churn).
        // Feature 348 (ROADMAP #185): `exits_repository` appended, again at the tail so the existing
        // prefix stays byte-stable. It must ALSO be in edgeTypeDeclarations() — asserted by
        // ClosedPostureDeclarationTest, because the derivation from this list is all-or-nothing and a
        // type present in only one of the two is silently absent from the registry.
        assertThat(plugin.descriptor().linkTypes()).containsExactly("calls", "declares",
                MigrationRiskFields.HAS_RISK, "extends", "implements", "overrides", "exits_repository",
                // Feature 490: `references_type` appended at the tail, in both lists, for the same reason.
                "references_type");
        assertThat(plugin.descriptor().diagnostics()).contains(
                JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE,
                JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK,
                JavaExtractionDiagnosticCodes.CALL_EVIDENCE_REDUCED_PRECISION,
                // Feature 273 (CG1): honest inheritance-edge drop diagnostics.
                "inheritance.supertype-unresolved",
                "inheritance.override-target-unresolved");
        assertThat(descriptor)
                .contains("java.annotation_member, migration.risk, external.java.type]")
                // Feature 273 (CG1): the descriptive manifest now lists the three additive inheritance
                // edge types (appended after has_risk) — kept in sync with the code descriptor.
                .contains("linkTypes: [calls, declares, has_risk, extends, implements, overrides, "
                        + "exits_repository, references_type]")
                .contains("external.java.type]")
                .contains("java.unresolved_project_reference")
                .contains("java.ambiguous_call_reference")
                .contains("java.call_resolution_fallback")
                .contains("inheritance.supertype-unresolved")
                .contains("inheritance.override-target-unresolved")
                .doesNotContain("linkTypes: [calls, invokes]")
                .doesNotContain("java.unresolved_symbol");
        assertThat(Files.readString(projectPath(
                "retrieval-plugin-java-source/src/main/resources/META-INF/services/io.effective.retrieval.core.api.plugin.RetrievalPlugin")))
                .isEqualTo("io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin\n");
    }

    @Test
    void javaCallExtractionProductionCodeDoesNotContainSampleOnlyLinks() throws IOException {
        String extractor = Files.readString(projectPath(
                "retrieval-plugin-java-source/src/main/java/io/effective/retrieval/plugin/java/JavaCallLinkExtractor.java"));

        assertThat(extractor).doesNotContain(
                "com.example.orders.OrderService",
                "com.example.orders.OrderDao",
                "mybatis.statement",
                "OrderService calls OrderDao",
                ":invokes:");
    }

    private Artifact artifact(List<Artifact> artifacts, String id) {
        return artifacts.stream()
                .filter(artifact -> artifact.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing artifact " + id));
    }

    private Path projectPath(String relativePath) {
        Path fromRoot = Path.of(relativePath);
        if (Files.exists(fromRoot)) {
            return fromRoot;
        }
        return Path.of("..").resolve(relativePath).normalize();
    }
}
