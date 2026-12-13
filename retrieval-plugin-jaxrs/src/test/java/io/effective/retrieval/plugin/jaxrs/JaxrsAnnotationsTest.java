package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 — the JAX-RS annotation vocabulary.
 *
 * <p>Recognition is by simple name so both {@code jakarta.ws.rs} and the older {@code javax.ws.rs}
 * are covered without resolving a classpath — the same approach {@code SpringEndpointArtifactExtractor}
 * takes for its own annotations. The cases below are the ones where a naive implementation differs.
 */
class JaxrsAnnotationsTest {

    private static ClassOrInterfaceDeclaration type(String source) {
        CompilationUnit unit = StaticJavaParser.parse(source);
        return unit.findAll(ClassOrInterfaceDeclaration.class).getFirst();
    }

    private static MethodDeclaration method(String source) {
        return StaticJavaParser.parse(source).findAll(MethodDeclaration.class).getFirst();
    }

    private static AnnotationExpr annotation(String text) {
        return StaticJavaParser.parse(text + " class F {}")
                .findAll(AnnotationExpr.class).getFirst();
    }

    @Test
    @DisplayName("the simple name is the LAST segment, so a fully-qualified usage matches")
    void theSimpleNameIsTheLastSegment() {
        assertThat(JaxrsAnnotations.simpleName(annotation("@jakarta.ws.rs.Path(\"/x\")")))
                .isEqualTo("Path");
        assertThat(JaxrsAnnotations.simpleName(annotation("@javax.ws.rs.GET"))).isEqualTo("GET");
        assertThat(JaxrsAnnotations.simpleName(annotation("@Path(\"/x\")"))).isEqualTo("Path");
    }

    @Test
    @DisplayName("javax and jakarta are both recognised without resolving a classpath")
    void javaxAndJakartaAreBothRecognised() {
        assertThat(JaxrsAnnotations.has(type("@javax.ws.rs.Path(\"/a\") class A {}"),
                JaxrsAnnotations.PATH)).isTrue();
        assertThat(JaxrsAnnotations.has(type("@jakarta.ws.rs.Path(\"/a\") class A {}"),
                JaxrsAnnotations.PATH)).isTrue();
    }

    @Test
    @DisplayName("the seven standard designators are the complete v1 set")
    void theSevenStandardDesignatorsAreTheCompleteSet() {
        // Exact, not a superset check: a stray entry here would silently widen what counts as an
        // endpoint, and a missing one would silently drop a whole verb's routes.
        assertThat(JaxrsAnnotations.DESIGNATORS)
                .containsExactlyInAnyOrder("GET", "POST", "PUT", "DELETE", "HEAD", "OPTIONS", "PATCH");
    }

    @Test
    @DisplayName("hasAnyJaxrs sees a PARAM annotation, which is what FR-010's clause turns on")
    void hasAnyJaxrsSeesAParamAnnotation() {
        // §3.6 makes inheritance all-or-nothing over the method AND its parameters, so this
        // predicate has to recognise the param annotations too — not just @Path and the designators.
        assertThat(JaxrsAnnotations.hasAnyJaxrs(method("class A { void m(@PathParam(\"i\") String i) {} }")
                .getParameter(0))).isTrue();
        assertThat(JaxrsAnnotations.hasAnyJaxrs(method("class A { void m(@QueryParam(\"q\") String q) {} }")
                .getParameter(0))).isTrue();
        assertThat(JaxrsAnnotations.hasAnyJaxrs(method("class A { void m(@Context String c) {} }")
                .getParameter(0))).isTrue();
    }

    @Test
    @DisplayName("hasAnyJaxrs sees @Produces, the annotation that DROPS an inherited designator")
    void hasAnyJaxrsSeesProduces() {
        // A lone @Produces on an implementing method discards every inherited JAX-RS annotation.
        // If this predicate missed it, FR-010 would inherit a @GET the runtime does not honour.
        assertThat(JaxrsAnnotations.hasAnyJaxrs(
                method("class A { @Produces(\"application/json\") String m() { return null; } }"))).isTrue();
        assertThat(JaxrsAnnotations.hasAnyJaxrs(
                method("class A { @Consumes(\"application/json\") String m() { return null; } }"))).isTrue();
    }

    @Test
    @DisplayName("hasAnyJaxrs ignores an unrelated annotation")
    void hasAnyJaxrsIgnoresAnUnrelatedAnnotation() {
        // Without this the predicate could return true for everything and FR-010 would never inherit.
        assertThat(JaxrsAnnotations.hasAnyJaxrs(
                method("class A { @Override public String m() { return null; } }"))).isFalse();
        assertThat(JaxrsAnnotations.hasAnyJaxrs(
                method("class A { @Deprecated String m() { return null; } }"))).isFalse();
    }

    @Test
    @DisplayName("valueOf reads a single-member annotation")
    void valueOfReadsASingleMemberAnnotation() {
        assertThat(JaxrsAnnotations.valueOf(annotation("@Path(\"/accounts\")")))
                .isEqualTo(new JaxrsPathValue.Literal(List.of("/accounts")));
    }

    @Test
    @DisplayName("valueOf reads both the `value` and the `path` member names")
    void valueOfReadsBothValueAndPathMembers() {
        // JAX-RS names the member `value`; some code writes `path` for readability with Spring
        // habits. Reading only one of the two would drop those templates silently.
        assertThat(JaxrsAnnotations.valueOf(annotation("@Path(value = \"/a\")")))
                .isEqualTo(new JaxrsPathValue.Literal(List.of("/a")));
        assertThat(JaxrsAnnotations.valueOf(annotation("@Path(path = \"/b\")")))
                .isEqualTo(new JaxrsPathValue.Literal(List.of("/b")));
    }

    @Test
    @DisplayName("valueOf on a MARKER annotation yields an empty literal, not a refusal")
    void valueOfOnAMarkerAnnotationYieldsAnEmptyLiteral() {
        // A bare `@GET` declares no template; that is derivable-and-empty, NOT "not derivable".
        // Treating it as a refusal would emit a jaxrs.path.unresolved for every marker designator and
        // inflate SC-006 — the figure that states what ROADMAP #189 is worth.
        JaxrsPathValue value = JaxrsAnnotations.valueOf(annotation("@GET"));
        assertThat(value).isEqualTo(new JaxrsPathValue.Literal(List.of()));
        assertThat(value.derivable()).isTrue();
    }

    @Test
    @DisplayName("valueOf ignores a member that is neither value nor path")
    void valueOfIgnoresAnUnrelatedMember() {
        assertThat(JaxrsAnnotations.valueOf(annotation("@Path(limit = \"10\")")))
                .isEqualTo(new JaxrsPathValue.Literal(List.of()));
    }

    @Test
    @DisplayName("find returns the annotation itself, and empty when absent")
    void findReturnsTheAnnotationAndEmptyWhenAbsent() {
        assertThat(JaxrsAnnotations.find(type("@Path(\"/x\") class A {}"), JaxrsAnnotations.PATH))
                .isPresent();
        assertThat(JaxrsAnnotations.find(type("class A {}"), JaxrsAnnotations.PATH)).isEmpty();
        assertThat(JaxrsAnnotations.find(type("@Deprecated class A {}"), JaxrsAnnotations.PATH))
                .isEmpty();
    }

    @Test
    @DisplayName("@RegisterRestClient is recognised by the same simple-name rule")
    void registerRestClientIsRecognisedByTheSameRule() {
        assertThat(JaxrsAnnotations.has(
                type("@org.eclipse.microprofile.rest.client.inject.RegisterRestClient interface A {}"),
                JaxrsAnnotations.REGISTER_REST_CLIENT)).isTrue();
        assertThat(JaxrsAnnotations.has(type("@RegisterRestClient interface A {}"),
                JaxrsAnnotations.REGISTER_REST_CLIENT)).isTrue();
    }
}
