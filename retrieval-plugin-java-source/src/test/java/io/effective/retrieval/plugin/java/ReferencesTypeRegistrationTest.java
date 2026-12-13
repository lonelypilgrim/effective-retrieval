package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 490 (T024a, FR-008): the link type is declared in both registries (the derivation from them is
 * all-or-nothing), with the frozen v1 shape and the OPEN posture, and its extractor runs right after calls.
 */
class ReferencesTypeRegistrationTest {

    private final JavaSourceRetrievalPlugin plugin = new JavaSourceRetrievalPlugin();

    @Test
    void theLinkTypeIsDeclared() {
        assertThat(plugin.descriptor().linkTypes()).contains("references_type");
    }

    @Test
    void theEdgeTypeDeclarationHasTheFrozenShapeAndIsOpen() {
        List<EdgeTypeDeclaration> declarations = plugin.descriptor().edgeTypeDeclarations().stream()
                .filter(declaration -> declaration.name().equals("references_type")).toList();

        assertThat(declarations).containsExactly(
                new EdgeTypeDeclaration("references_type", "", "varies", 1, false, NegativeClaimPosture.OPEN));
    }

    @Test
    void theExtractorRunsRightAfterTheCallsExtractor() {
        List<LinkExtractor> extractors = plugin.linkExtractors();
        int calls = indexOf(extractors, JavaCallLinkExtractor.class);
        int references = indexOf(extractors, JavaTypeReferenceLinkExtractor.class);

        assertThat(calls).isNotNegative();
        assertThat(references).isEqualTo(calls + 1);
        assertThat(extractors).filteredOn(JavaTypeReferenceLinkExtractor.class::isInstance).hasSize(1);
    }

    @Test
    void everyReferencesTypeDiagnosticIsDeclared() {
        assertThat(plugin.descriptor().diagnostics())
                .contains(JavaTypeReferenceLinkExtractor.REFUSED, JavaTypeReferenceLinkExtractor.OBSCURED,
                        JavaTypeReferenceLinkExtractor.EXTRACTION_FAILURE);
    }

    @Test
    void theSettingIsAKnownConfigKeyDefaultingOn() {
        assertThat(plugin.descriptor().configSchema()).anySatisfy(key -> {
            assertThat(key.key()).isEqualTo("referencesType");
            assertThat(key.valueType()).isEqualTo("switch");
            assertThat(key.defaultValue()).isEqualTo("on"); // feature 492 (T051)
        });
    }

    private static int indexOf(List<LinkExtractor> extractors, Class<?> type) {
        for (int i = 0; i < extractors.size(); i++) {
            if (type.isInstance(extractors.get(i))) {
                return i;
            }
        }
        return -1;
    }
}
