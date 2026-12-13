package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.AnnotationExpr;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 (FR-014, FR-014a) — the derivability decision.
 *
 * <p>The non-derivable shapes below are not invented: they are the exact expressions measured in
 * {@code killbill}, where 244 of 275 {@code @Path} sites are constant expressions.
 */
class JaxrsPathValueTest {

    /**
     * Parses the value in a REAL annotation context. A bare array initializer is not a Java
     * expression — {@code StaticJavaParser.parseExpression("{\"/a\"}")} throws — and it is exactly
     * the shape {@code @Path({"/a","/b"})} produces, so the fixture must be an annotation or the
     * array cases would be untestable through the wrong door.
     */
    private static JaxrsPathValue classify(String source) {
        CompilationUnit unit = StaticJavaParser.parse("@Path(" + source + ") class Fixture {}");
        AnnotationExpr annotation = unit.findAll(AnnotationExpr.class).getFirst();
        return JaxrsAnnotations.valueOf(annotation);
    }

    @Test
    @DisplayName("a string literal is derivable")
    void aStringLiteralIsDerivable() {
        assertThat(classify("\"/accounts\""))
                .isEqualTo(new JaxrsPathValue.Literal(List.of("/accounts")));
    }

    @Test
    @DisplayName("an array of literals is derivable and keeps EVERY element")
    void anArrayOfLiteralsKeepsEveryElement() {
        assertThat(classify("{\"/a\", \"/b\", \"/c\"}"))
                .isEqualTo(new JaxrsPathValue.Literal(List.of("/a", "/b", "/c")));
    }

    @Test
    @DisplayName("a MIXED array is NOT derivable — publishing half its templates would be silent loss")
    void aMixedArrayIsNotDerivable() {
        JaxrsPathValue value = classify("{\"/a\", CONST}");

        // The alternative — keep "/a", drop CONST — publishes a real route and hides a real one,
        // with nothing to tell them apart afterwards.
        assertThat(value).isInstanceOf(JaxrsPathValue.NotDerivable.class);
        assertThat(((JaxrsPathValue.NotDerivable) value).asWritten()).contains("CONST");
    }

    @Test
    @DisplayName("Killbill's measured concat shape is NOT derivable and quotes itself verbatim")
    void killbillsConcatShapeIsNotDerivableAndQuotesItselfVerbatim() {
        JaxrsPathValue value = classify("\"/{paymentId:\" + UUID_PATTERN + \"}/\"");

        assertThat(value).isInstanceOf(JaxrsPathValue.NotDerivable.class);
        // FR-014 requires the diagnostic to quote the expression AS WRITTEN, so #189 gets a
        // work-list it can act on rather than a count.
        assertThat(((JaxrsPathValue.NotDerivable) value).asWritten())
                .isEqualTo("\"/{paymentId:\" + UUID_PATTERN + \"}/\"");
    }

    @Test
    @DisplayName("Killbill's measured bare-constant shape is NOT derivable")
    void killbillsBareConstantShapeIsNotDerivable() {
        JaxrsPathValue value = classify("JaxrsResource.ACCOUNTS_PATH");

        // Feature 517: the refusal also names the first operand, the reason and the site line.
        assertThat(value).isEqualTo(new JaxrsPathValue.NotDerivable("JaxrsResource.ACCOUNTS_PATH",
                "JaxrsResource.ACCOUNTS_PATH", "unbound", 1));
        assertThat(value.derivable()).isFalse();
    }

    @Test
    @DisplayName("an explicitly empty array is derivable and yields no template")
    void anExplicitlyEmptyArrayIsDerivableAndYieldsNoTemplate() {
        assertThat(classify("{}")).isEqualTo(new JaxrsPathValue.Literal(List.of()));
    }

    @Test
    @DisplayName("derivable() agrees with the type in both directions")
    void derivableAgreesWithTheTypeInBothDirections() {
        assertThat(classify("\"/x\"").derivable()).isTrue();
        assertThat(classify("SOME_CONSTANT").derivable()).isFalse();
    }
}
