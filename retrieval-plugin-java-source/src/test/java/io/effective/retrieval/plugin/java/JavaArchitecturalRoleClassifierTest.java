package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 116 — the {@code java-source} classifier owns its OWN type artifacts and the PLATFORM
 * web-entrypoint contracts (Servlet API + JAX-RS). THIRD-PARTY framework roles (Spring) are NOT here.
 * Every rule is a platform annotation/base type; a name-only POJO stays unclassified.
 */
class JavaArchitecturalRoleClassifierTest {
    private final JavaArchitecturalRoleClassifier classifier = new JavaArchitecturalRoleClassifier();

    @Test
    void classifiesExplicitWebEntryAndViewArtifactsFromExistingMetadataKinds() {
        assertThat(classifier.classify(context(artifact("struts.action:/orders", "struts.action",
                Map.of("type", "com.acme.OrderAction")))).role()).isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(classifier.classify(context(artifact("template.view:orders.ftl", "template.view",
                Map.of("templatePath", "orders.ftl")))).role()).isEqualTo(ArchitecturalRole.VIEW);
    }

    @Test
    void classifiesServletApiBaseTypesAsEntry() {
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.OrderServlet",
                List.of(), imports(List.of(), List.of()), "HttpServlet", List.of()))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.AuditFilter",
                List.of(), imports(List.of(), List.of()), "", List.of("Filter")))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.AppListener",
                List.of(), imports(List.of(), List.of()), "", List.of("ServletContextListener")))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void classifiesServlet30AnnotationsAsEntry() {
        for (String ann : List.of("WebServlet", "WebFilter", "WebListener")) {
            assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.X",
                    List.of(ann), imports(List.of(), List.of()), "", List.of()))).role())
                    .as(ann).isEqualTo(ArchitecturalRole.ENTRY);
        }
    }

    @Test
    void classifiesJaxRsPathResourceAsEntryForJavaxAndJakarta() {
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.R1",
                List.of("Path"), imports(List.of("javax.ws.rs.Path"), List.of()), "", List.of()))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.R2",
                List.of("Path"), imports(List.of("jakarta.ws.rs.Path"), List.of()), "", List.of()))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void recordsAFrameworkReasonForClassifiedTypes() {
        // A HttpServlet-superclass type is classified via the SERVLET_BASE_TYPES branch, which emits the
        // exact reason "Servlet API base type <simpleName>" (JavaArchitecturalRoleClassifier#classifyType).
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.OrderServlet",
                List.of(), imports(List.of(), List.of()), "HttpServlet", List.of()))).reason())
                .isEqualTo("Servlet API base type HttpServlet");
    }

    // ===== negatives (the corpus-specificity guard) =====

    @Test
    void returnsNoRoleForNameOnlyServiceLikeJavaClasses() {
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.OrderService",
                List.of(), imports(List.of(), List.of()), "", List.of()))).role()).isNull();
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.QuuxServlet",
                List.of(), imports(List.of(), List.of()), "AbstractBase", List.of("Serializable")))).role())
                .isNull();
    }

    @Test
    void jaxRsPathWithoutWsRsImportDoesNotMatch() {
        // @Path with no JAX-RS import (or a java.nio.file.Path import) stays unclassified.
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.NotAResource",
                List.of("Path"), imports(List.of(), List.of()), "", List.of()))).role()).isNull();
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.NotAResource",
                List.of("Path"), imports(List.of("java.nio.file.Path"), List.of()), "", List.of()))).role())
                .isNull();
    }

    @Test
    void doesNotClassifyMemberArtifacts() {
        assertThat(classifier.classify(context(artifact("java.method:com.acme.X#run()", "java.method",
                Map.of(JavaArtifactFields.ANNOTATIONS, List.of("WebServlet"))))).role()).isNull();
        assertThat(classifier.classify(context(artifact("java.field:com.acme.X#f", "java.field",
                Map.of()))).role()).isNull();
    }

    @Test
    void jaxRsPathWithWrongWildcardPackageDoesNotMatch() {
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.X",
                List.of("Path"), imports(List.of(), List.of("java.nio.file")), "", List.of()))).role())
                .isNull();
    }

    @Test
    void nonWebAnnotationsDoNotMatch() {
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.X",
                List.of("Entity", "Table", "Generated"), imports(List.of(), List.of()), "", List.of()))).role())
                .isNull();
    }

    @Test
    void doesNotClassifySpringFrameworkAnnotationsHere() {
        // Spring roles are contributed by the spring plugins via foreign classifiers, NOT java-source.
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.OrderController",
                List.of("RestController"), imports(List.of(), List.of()), "", List.of()))).role()).isNull();
    }

    @Test
    void classifiesAllServletApiBaseTypeVariants() {
        for (String base : List.of("HttpServlet", "GenericServlet", "Servlet")) {
            assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.S",
                    List.of(), imports(List.of(), List.of()), base, List.of()))).role())
                    .as("superclass " + base).isEqualTo(ArchitecturalRole.ENTRY);
        }
        for (String iface : List.of("Servlet", "Filter", "ServletContextListener",
                "HttpSessionListener", "ServletRequestListener")) {
            assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.I",
                    List.of(), imports(List.of(), List.of()), "", List.of(iface)))).role())
                    .as("interface " + iface).isEqualTo(ArchitecturalRole.ENTRY);
        }
    }

    @Test
    void jaxRsPathResolvesViaWildcardImportToo() {
        assertThat(classifier.classify(context(typeArtifact("java.class:com.acme.R",
                List.of("Path"), imports(List.of(), List.of("javax.ws.rs")), "", List.of()))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void appliesToTypeKindsBeyondClass() {
        assertThat(classifier.classify(context(typeArtifact("java.interface:com.acme.I",
                List.of("WebFilter"), imports(List.of(), List.of()), "", List.of()))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(classifier.classify(context(typeArtifact("java.enum:com.acme.E",
                List.of(), imports(List.of(), List.of()), "", List.of("Filter")))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
        assertThat(classifier.classify(context(typeArtifact("java.record:com.acme.Rec",
                List.of("WebServlet"), imports(List.of(), List.of()), "", List.of()))).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void classificationIsIdempotent() {
        Artifact servlet = typeArtifact("java.class:com.acme.S", List.of(),
                imports(List.of(), List.of()), "HttpServlet", List.of());
        assertThat(classifier.classify(context(servlet)).role())
                .isEqualTo(classifier.classify(context(servlet)).role())
                .isEqualTo(ArchitecturalRole.ENTRY);
    }

    @Test
    void exposesOnlySharedCommonRoles() {
        assertThat(classifier.supportedRoles()).isEmpty();
    }

    @Test
    void isNotAForeignClassifier() {
        assertThat(classifier.appliesToForeignArtifacts()).isFalse();
    }

    private RoleClassificationContext context(Artifact artifact) {
        return RoleClassificationContext.forArtifact(new ProjectProfile("default", Path.of("."), List.of(),
                List.of(), Map.of(), List.of(), Map.of(), "gen-1"), artifact, "gen-1");
    }

    private Map<String, Object> imports(List<String> normal, List<String> wildcard) {
        return Map.of("normal", normal, "static", List.of(), "wildcard", wildcard);
    }

    private Artifact typeArtifact(String id, List<String> annotations, Map<String, Object> imports,
            String superclass, List<String> interfaces) {
        String kind = id.substring(0, id.indexOf(':'));
        return new Artifact(id, kind, "m", id.substring(id.indexOf(':') + 1), id, "summary", id,
                "src/X.java", Map.of(
                        JavaArtifactFields.ANNOTATIONS, annotations,
                        JavaArtifactFields.IMPORTS, imports,
                        JavaArtifactFields.SUPERCLASS, superclass,
                        JavaArtifactFields.INTERFACES, interfaces),
                "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/X.java", 1, 2, id, "fixture", Confidence.EXACT)));
    }

    private Artifact artifact(String id, String kind, Map<String, Object> fields) {
        return new Artifact(id, kind, "orders", id.substring(id.indexOf(':') + 1), id, "summary",
                id, "src/Order.java", fields, "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/Order.java", 1, 2, id, "fixture", Confidence.EXACT)));
    }
}
