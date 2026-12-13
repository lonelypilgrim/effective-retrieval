package contract;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.plugin.java.JavaExtractionDiagnosticCodes;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import io.effective.retrieval.plugin.jpa.JpaExtractionDiagnosticCodes;
import io.effective.retrieval.plugin.jpa.JpaHibernateRetrievalPlugin;
import io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin;
import io.effective.retrieval.plugin.spring.SpringExtractionDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PluginDiagnosticDriftContractTest {
    @Test
    void representativePluginDescriptorsDeclareSharedOperationalAndSemanticDiagnostics() {
        PluginDescriptor java = new JavaSourceRetrievalPlugin().descriptor();
        PluginDescriptor spring = new SpringBeansRetrievalPlugin().descriptor();
        PluginDescriptor jpa = new JpaHibernateRetrievalPlugin().descriptor();

        assertThat(java.diagnostics()).contains(
                JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                JavaExtractionDiagnosticCodes.PARSE_FAILURE,
                JavaExtractionDiagnosticCodes.READ_FAILURE,
                JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE,
                JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK);
        assertThat(spring.diagnostics()).contains(
                SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                SpringExtractionDiagnosticCodes.PARSE_FAILURE,
                SpringExtractionDiagnosticCodes.READ_FAILURE,
                SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE,
                SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS,
                SpringExtractionDiagnosticCodes.CONFIGURED_AS_UNRESOLVED);
        assertThat(jpa.diagnostics()).contains(
                JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                JpaExtractionDiagnosticCodes.PARSE_FAILED,
                JpaExtractionDiagnosticCodes.READ_FAILED,
                JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE,
                JpaExtractionDiagnosticCodes.SCHEMA_QUALIFIED_TABLE_DEFERRED,
                JpaExtractionDiagnosticCodes.RELATIONSHIP_UNRESOLVED);
    }

    @Test
    void sharedOperationalNamespacesDoNotHidePluginSemanticDiagnostics() {
        assertThat(new SpringBeansRetrievalPlugin().descriptor().diagnostics())
                .filteredOn(this::isSharedOperational)
                .containsExactly(
                        SpringExtractionDiagnosticCodes.PARSE_FAILURE,
                        SpringExtractionDiagnosticCodes.READ_FAILURE,
                        SpringExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                        SpringExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                        SpringExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE);
        assertThat(new JpaHibernateRetrievalPlugin().descriptor().diagnostics())
                .filteredOn(this::isSharedOperational)
                .containsExactly(
                        JpaExtractionDiagnosticCodes.PARSE_FAILED,
                        JpaExtractionDiagnosticCodes.READ_FAILED,
                        JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                        JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                        JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE);
    }

    @Test
    void pluginDocsMentionRootKindsAndSharedOperationalDiagnostics() throws IOException {
        assertDocMentions("retrieval-plugin-java-source/src/main/resources/docs/overview.md",
                "java.source", "java.test", "profile.source_root_missing", "io.parse_failure");
        assertDocMentions("retrieval-plugin-spring-beans/src/main/resources/docs/overview.md",
                "java.source", "resource.main", "profile.source_root_fallback",
                "xml.missing_required_attribute");
        assertDocMentions("retrieval-plugin-jpa-hibernate/src/main/resources/docs/overview.md",
                "java.source", "resource.main", "profile.source_root_missing",
                "xml.missing_required_attribute");
    }

    private boolean isSharedOperational(String code) {
        return code.startsWith("io.") || code.startsWith("profile.") || code.startsWith("xml.");
    }

    private void assertDocMentions(String path, String... expected) throws IOException {
        Path doc = Path.of(path);
        if (!Files.exists(doc)) {
            doc = Path.of("..").resolve(path).normalize();
        }
        String text = Files.readString(doc);
        assertThat(text).contains(expected);
        assertThat(text).doesNotContain("java.test_source", "extraction.");
    }
}
