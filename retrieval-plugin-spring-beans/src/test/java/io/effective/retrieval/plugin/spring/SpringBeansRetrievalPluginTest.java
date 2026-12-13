package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Files;
import java.nio.file.Path;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ServiceLoader;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringBeansRetrievalPluginTest {
    @Test
    void descriptorAndLifecycleExposeAnnotationExtractorsAndLinkExtractor() {
        SpringBeansRetrievalPlugin plugin = new SpringBeansRetrievalPlugin();

        assertThat(plugin.descriptor().id()).isEqualTo("spring-beans");
        // Feature 150: spring.endpoint kind + spring.endpoint.handled_by link join the descriptor.
        assertThat(plugin.descriptor().artifactKinds()).containsExactly("spring.bean", "spring.endpoint");
        // Feature 344: the client-side rendezvous type joins the descriptor (and the frozen vocabulary).
        assertThat(plugin.descriptor().linkTypes())
                .containsExactly("configured_as", "injects", "spring.endpoint.handled_by",
                        "spring.http.invokes", "feign.http.invokes");
        // Feature 522 (plan D7): the native Feign request-line type and both of its codes are declared.
        assertThat(FeignRequestLineLinkExtractor.LINK_TYPE).isEqualTo("feign.http.invokes");
        assertThat(plugin.descriptor().diagnostics()).contains(
                FeignRequestLineLinkExtractor.DIAGNOSTIC_AMBIGUOUS,
                FeignRequestLineLinkExtractor.DIAGNOSTIC_NOT_LITERAL);
        // Feature 522 (plan D7): links only, so the plugin version stays where 517 left it (344 precedent).
        assertThat(plugin.descriptor().version()).isEqualTo("0.1.2");
        assertThat(plugin.descriptor().diagnostics()).contains(
                SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS,
                SpringExtractionDiagnosticCodes.CONFIGURED_AS_UNRESOLVED,
                SpringExtractionDiagnosticCodes.INJECTION_UNRESOLVED,
                SpringExtractionDiagnosticCodes.QUALIFIER_UNRESOLVED,
                SpringExtractionDiagnosticCodes.ANNOTATION_UNRECOGNIZED,
                SpringEndpointLinkExtractor.DIAGNOSTIC_AMBIGUOUS,
                SpringEndpointLinkExtractor.DIAGNOSTIC_UNRESOLVED,
                // Feature 344 (FR-016): the client-path fan-out WARN is declared, not just emitted.
                SpringHttpInvokesLinkExtractor.DIAGNOSTIC_AMBIGUOUS,
                // Feature 517 (D7): an unfoldable mapping path is declared, not just emitted.
                SpringExtractionDiagnosticCodes.MAPPING_PATH_UNRESOLVED);
        // Feature 150: a third artifact extractor (spring.endpoint) + a third link extractor join.
        assertThat(plugin.artifactExtractors()).hasSize(3);
        // Feature 344: a fourth link extractor (the spring.http.invokes client rendezvous) joins, as a
        // registered INSTANCE — it implements LinkExtractor directly, unlike the endpoint linker lambda.
        // Feature 522: a fifth, the native Feign request-line extractor, registered after 344's.
        assertThat(plugin.linkExtractors()).hasSize(5);
        assertThat(plugin.linkExtractors().get(0)).isInstanceOf(SpringInjectionLinkExtractor.class);
        assertThat(plugin.linkExtractors().get(1)).isInstanceOf(SpringXmlInjectionLinkExtractor.class);
        assertThat(plugin.linkExtractors().get(2)).isInstanceOf(SpringHttpInvokesLinkExtractor.class);
        assertThat(plugin.linkExtractors().get(3)).isInstanceOf(FeignRequestLineLinkExtractor.class);
        // Feature 116: a second FOREIGN classifier (java.class types by Spring annotations) joins the
        // spring.bean stereotype classifier. Feature 150: a third (spring.endpoint → role.entry).
        assertThat(plugin.roleClassifiers()).hasSize(3)
                .anySatisfy(c -> assertThat(c).isInstanceOf(SpringArchitecturalRoleClassifier.class))
                .anySatisfy(c -> assertThat(c).isInstanceOf(SpringTypeRoleClassifier.class))
                .anySatisfy(c -> assertThat(c).isInstanceOf(SpringEndpointRoleClassifier.class));
    }

    @Test
    void serviceLoaderDiscoversSpringBeansRetrievalPlugin() {
        assertThat(ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(provider -> provider.type().getName())
                .toList())
                .contains("io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin");
    }

    @Test
    void xmlExtractorEmitsDiagnosticsIntoExtractionContext(@TempDir Path project) throws Exception {
        Path resources = project.resolve("src/main/resources");
        Files.createDirectories(resources);
        Files.writeString(resources.resolve("valid.xml"), """
                <beans>
                  <bean id="validBean" class="com.acme.ValidBean"/>
                </beans>
                """);
        Files.writeString(resources.resolve("broken.xml"), """
                <beans>
                  <bean id="brokenBean" class="com.acme.BrokenBean">
                </beans>
                """);
        Files.writeString(resources.resolve("missing.xml"), """
                <beans>
                  <bean id="missingClass"/>
                </beans>
                """);
        SpringBeansRetrievalPlugin plugin = new SpringBeansRetrievalPlugin();
        ProjectProfile profile = new ProjectProfile("spring-plugin-test", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of("resources", List.of("src/main/resources")), "spring-plugin-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);

        List<Artifact> artifacts = plugin.artifactExtractors().get(1).extract(project, context);

        assertThat(artifacts).extracting(Artifact::id).containsExactly("spring.bean:validBean");
        assertThat(context.diagnostics()).extracting(diagnostic -> diagnostic.code() + ":" + diagnostic.sourceLocation())
                .containsExactly(
                        "io.parse_failure:src/main/resources/broken.xml",
                        "xml.missing_required_attribute:src/main/resources/missing.xml");
        assertThat(context.diagnostics().getFirst()).satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(SpringExtractionDiagnosticCodes.PARSE_FAILURE);
            assertThat(diagnostic.producer()).isEqualTo("spring-beans");
            assertThat(diagnostic.generationId()).isEqualTo("spring-plugin-generation");
            assertThat(diagnostic.sourceLocation()).isEqualTo("src/main/resources/broken.xml");
            assertThat(diagnostic.recommendedAction()).isEqualTo("Fix XML syntax or exclude this Spring XML file.");
        });
        assertThat(context.diagnostics().get(1).details()).containsEntry("missingAttributes", List.of("class"));
    }
}
