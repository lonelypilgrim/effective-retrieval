package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SpringInjectionLinkExtractorEdgeTest {
    @TempDir
    Path project;

    @Test
    void emitsNoInjectsLinkForUnresolvedProjectTypeAndIgnoresCommentsAndStrings() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/orders", "UnresolvedInjection.java", """
                package com.acme.orders;

                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service
                class OrderService {
                    String text = "@Autowired MissingRepository fake";
                    // @Autowired MissingRepository fake;

                    @Autowired
                    void setRepository(MissingRepository repository) {
                    }
                }
                """);
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.orders.OrderService"));
        LinkContext context = SpringLinkTestFixtures.context(profile, artifacts);

        List<Link> links = new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();

        assertThat(links).isEmpty();
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .containsExactly(SpringExtractionDiagnosticCodes.INJECTION_UNRESOLVED);
        assertThat(context.diagnostics().getFirst().details()).containsEntry("injectionType", "MissingRepository");
    }
}
