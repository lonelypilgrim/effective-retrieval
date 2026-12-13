package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JavaSourceRetrievalPluginTest {
    @Test
    void descriptorAndLifecycleExposeJavaCallLinkExtractor() {
        JavaSourceRetrievalPlugin plugin = new JavaSourceRetrievalPlugin();

        assertThat(plugin.descriptor().id()).isEqualTo("java-source");
        assertThat(plugin.descriptor().artifactKinds()).containsExactly(
                "java.class",
                "java.interface",
                "java.enum",
                "java.record",
                "java.annotation",
                "java.method",
                "java.constructor",
                "java.field",
                "java.enum_constant",
                "java.record_component",
                "java.annotation_member",
                MigrationRiskFields.KIND,
                // Feature 348 (ROADMAP #185): a type this repository references and does not declare.
                JavaExternalBoundaryFields.KIND);
        assertThat(plugin.descriptor().linkTypes()).containsExactly(
                "calls", "declares", MigrationRiskFields.HAS_RISK,
                // Feature 075 + 088 + 273 (CG1 inheritance edges) + 348 (external boundary).
                "extends", "implements", "overrides",
                JavaExternalBoundaryFields.EXITS_REPOSITORY,
                // Feature 490: the type-reference link (emitted only with referencesType on).
                JavaTypeReferenceLinkExtractor.LINK_TYPE);
        assertThat(plugin.descriptor().diagnostics()).contains(
                JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE,
                JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK,
                JavaExtractionDiagnosticCodes.CALL_EVIDENCE_REDUCED_PRECISION,
                // Feature 273 (CG1): the inheritance-edge honest-drop diagnostic codes are declared.
                JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED,
                JavaInheritanceLinkExtractor.OVERRIDE_TARGET_UNRESOLVED);
        assertThat(plugin.artifactExtractors()).hasSize(1);
        // Feature 075: calls + declares; Feature 088: has_risk; Feature 273: inheritance.
        // Feature 348: the last is JavaExternalBoundaryLinkExtractor (usage channel).
        // Feature 490: references_type runs right after calls.
        assertThat(plugin.linkExtractors()).hasSize(6);
        assertThat(plugin.linkExtractors()).last().isInstanceOf(JavaExternalBoundaryLinkExtractor.class);
        assertThat(plugin.linkExtractors()).element(0).isInstanceOf(JavaCallLinkExtractor.class);
        assertThat(plugin.linkExtractors()).element(1).isInstanceOf(JavaTypeReferenceLinkExtractor.class);
        assertThat(plugin.linkExtractors()).element(2).isInstanceOf(JavaDeclaresLinkExtractor.class);
        assertThat(plugin.linkExtractors()).element(4).isInstanceOf(JavaInheritanceLinkExtractor.class);
        assertThat(plugin.roleClassifiers()).singleElement().isInstanceOf(JavaArchitecturalRoleClassifier.class);
    }

    @Test
    void serviceLoaderDiscoversJavaSourceRetrievalPlugin() {
        assertThat(ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(provider -> provider.type().getName())
                .toList())
                .contains("io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin");
    }
}
