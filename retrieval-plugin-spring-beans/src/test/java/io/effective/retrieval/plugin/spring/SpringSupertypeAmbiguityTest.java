package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 201 US2 (T009/T010, SC-003, FR-004/FR-005) — a supertype implemented by TWO beans is genuinely
 * ambiguous: with no {@code @Qualifier}, NO edge is built and the EXISTING {@code INJECTION_AMBIGUOUS}
 * diagnostic is emitted naming BOTH candidate beans (no new diagnostic code, no name fallback). With a
 * {@code @Qualifier} matching exactly one bean's name, exactly one edge is built and no ambiguity diagnostic.
 */
class SpringSupertypeAmbiguityTest {
    @TempDir
    Path project;

    @Test
    void twoImplementersWithoutQualifierEmitAmbiguityDiagnosticAndNoEdge() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/pay", "Beans.java", """
                package com.acme.pay;

                import com.acme.pay.spi.PaymentGateway;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.stereotype.Service;

                @Service("checkoutService")
                class CheckoutService {
                    @Autowired
                    private PaymentGateway gateway;
                }
                """);
        List<Artifact> artifacts = twoGatewayImpls();
        LinkContext context = SpringLinkTestFixtures.context(SpringAnnotationTestFixtures.profile(project), artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(links).isEmpty();
        List<Diagnostic> ambiguous = context.diagnostics().stream()
                .filter(d -> SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS.equals(d.code()))
                .toList();
        assertThat(ambiguous).hasSize(1);
        // The diagnostic names BOTH candidate beans (no guess).
        assertThat(ambiguous.getFirst().details().get("candidateIds"))
                .isEqualTo(List.of("spring.bean:cardGateway", "spring.bean:paypalGateway"));
        assertThat(ambiguous.getFirst().details())
                .containsEntry("targetType", "com.acme.pay.spi.PaymentGateway");
    }

    @Test
    void twoImplementersWithQualifierResolveToExactlyOneEdgeAndNoAmbiguity() throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "com/acme/pay", "Beans.java", """
                package com.acme.pay;

                import com.acme.pay.spi.PaymentGateway;
                import org.springframework.beans.factory.annotation.Autowired;
                import org.springframework.beans.factory.annotation.Qualifier;
                import org.springframework.stereotype.Service;

                @Service("checkoutService")
                class CheckoutService {
                    @Autowired
                    @Qualifier("paypalGateway")
                    private PaymentGateway gateway;
                }
                """);
        List<Artifact> artifacts = twoGatewayImpls();
        LinkContext context = SpringLinkTestFixtures.context(SpringAnnotationTestFixtures.profile(project), artifacts);

        List<Link> links = injectsLinks(context);

        assertThat(context.diagnostics()).noneMatch(d ->
                SpringExtractionDiagnosticCodes.INJECTION_AMBIGUOUS.equals(d.code()));
        assertThat(links).extracting(Link::id)
                .containsExactly("spring.bean:checkoutService:injects:spring.bean:paypalGateway:L10");
        assertThat(links.getFirst().fields()).containsEntry("qualifier", "paypalGateway");
    }

    private List<Artifact> twoGatewayImpls() throws Exception {
        ProjectProfile profile = SpringAnnotationTestFixtures.profile(project);
        List<Artifact> artifacts = new ArrayList<>(new SpringBeanArtifactExtractor()
                .extractWithDiagnostics(project, profile).artifacts());
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.pay.spi.PaymentGateway"));
        artifacts.add(SpringLinkTestFixtures.javaClass("com.acme.pay.CheckoutService"));
        // Two beans whose impls each implement PaymentGateway -> the supertype index keys both under the FQCN.
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.pay.impl.CardGateway",
                List.of("PaymentGateway"), "", List.of("com.acme.pay.spi.PaymentGateway"), List.of()));
        artifacts.add(SpringLinkTestFixtures.javaClassWithSupertypes(
                "com.acme.pay.impl.PaypalGateway",
                List.of("PaymentGateway"), "", List.of("com.acme.pay.spi.PaymentGateway"), List.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:cardGateway", "cardGateway",
                "com.acme.pay.impl.CardGateway", Map.of()));
        artifacts.add(SpringLinkTestFixtures.springBean("spring.bean:paypalGateway", "paypalGateway",
                "com.acme.pay.impl.PaypalGateway", Map.of()));
        return artifacts;
    }

    private static List<Link> injectsLinks(LinkContext context) {
        return new SpringInjectionLinkExtractor().extract(context).stream()
                .filter(link -> link.type().equals("injects"))
                .toList();
    }
}
