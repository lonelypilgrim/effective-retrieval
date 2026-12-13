package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.AnnotationExpr;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JpaAnnotationAttributesTest {
    @Test
    void extractsStringBooleanIntegerAndSourceValuesFromNormalAnnotation() {
        AnnotationExpr annotation = firstAnnotation("""
                @Column(name = "ORDER_ID", nullable = false, length = 64, unique = true)
                class Holder {}
                """);

        assertThat(JpaAnnotationAttributes.stringValue(annotation, "name")).contains("ORDER_ID");
        assertThat(JpaAnnotationAttributes.booleanValue(annotation, "nullable")).contains(false);
        assertThat(JpaAnnotationAttributes.integerValue(annotation, "length")).contains(64);
        assertThat(JpaAnnotationAttributes.booleanValue(annotation, "unique")).contains(true);
        assertThat(JpaAnnotationAttributes.sourceValues(annotation)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "name", "\"ORDER_ID\"",
                "nullable", "false",
                "length", "64",
                "unique", "true"
        ));
    }

    @Test
    void extractsStringAndSourceValueFromSingleMemberAnnotation() {
        AnnotationExpr annotation = firstAnnotation("""
                @Entity("AuditRecord")
                class Holder {}
                """);

        assertThat(JpaAnnotationAttributes.stringValue(annotation, "value")).contains("AuditRecord");
        assertThat(JpaAnnotationAttributes.sourceValue(annotation, "value")).contains("\"AuditRecord\"");
        assertThat(JpaAnnotationAttributes.sourceValues(annotation)).containsExactly(Map.entry("value", "\"AuditRecord\""));
    }

    @Test
    void returnsEmptyForUnsupportedExpressionTypes() {
        AnnotationExpr annotation = firstAnnotation("""
                @Table(name = TABLE_NAME, schema = SomeSchema.NAME, catalog = 7)
                class Holder {
                    static final String TABLE_NAME = "ORDERS";
                }
                """);

        assertThat(JpaAnnotationAttributes.stringValue(annotation, "name")).isEmpty();
        assertThat(JpaAnnotationAttributes.stringValue(annotation, "schema")).isEmpty();
        assertThat(JpaAnnotationAttributes.stringValue(annotation, "catalog")).isEmpty();
        assertThat(JpaAnnotationAttributes.sourceValue(annotation, "name")).contains("TABLE_NAME");
        assertThat(JpaAnnotationAttributes.sourceValue(annotation, "schema")).contains("SomeSchema.NAME");
        assertThat(JpaAnnotationAttributes.sourceValue(annotation, "catalog")).contains("7");
    }

    @Test
    void returnsEmptyForMissingMembersAndWrongLiteralTypes() {
        AnnotationExpr annotation = firstAnnotation("""
                @Column(nullable = "false", length = "64", unique = 1)
                class Holder {}
                """);

        assertThat(JpaAnnotationAttributes.stringValue(annotation, "name")).isEmpty();
        assertThat(JpaAnnotationAttributes.booleanValue(annotation, "nullable")).isEmpty();
        assertThat(JpaAnnotationAttributes.integerValue(annotation, "length")).isEmpty();
        assertThat(JpaAnnotationAttributes.booleanValue(annotation, "unique")).isEmpty();
    }

    private AnnotationExpr firstAnnotation(String source) {
        CompilationUnit unit = StaticJavaParser.parse(source);
        return unit.findFirst(AnnotationExpr.class).orElseThrow();
    }
}
