package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.AnnotationExpr;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JpaAnnotationNameResolverTest {
    @Test
    void resolvesExplicitWildcardAndFullyQualifiedJavaxAndJakartaAnnotations() {
        CompilationUnit unit = StaticJavaParser.parse("""
                package com.acme;

                import javax.persistence.Entity;
                import jakarta.persistence.*;

                @Entity
                @jakarta.persistence.Table(name = "ORDERS")
                class OrderEntity {
                    @Id
                    @Column(name = "ORDER_ID")
                    String id;
                }
                """);
        JpaAnnotationNameResolver resolver = JpaAnnotationNameResolver.from(unit);

        assertThat(resolved(resolver, unit, "Entity")).isEqualTo("javax.persistence.Entity");
        assertThat(resolved(resolver, unit, "Table")).isEqualTo("jakarta.persistence.Table");
        assertThat(resolved(resolver, unit, "Id")).isEqualTo("jakarta.persistence.Id");
        assertThat(resolved(resolver, unit, "Column")).isEqualTo("jakarta.persistence.Column");
    }

    @Test
    void refusesSimpleNamesWithoutJpaImportEvidenceAndNonJpaWildcardImports() {
        CompilationUnit unit = StaticJavaParser.parse("""
                package com.acme;

                import com.acme.persistence.*;

                @Entity
                @Table(name = "ORDERS")
                class OrderEntity {
                }
                """);
        JpaAnnotationNameResolver resolver = JpaAnnotationNameResolver.from(unit);

        assertThat(unit.findAll(AnnotationExpr.class))
                .extracting(annotation -> resolver.resolve(annotation))
                .containsExactly(java.util.Optional.empty(), java.util.Optional.empty());
    }

    @Test
    void localAnnotationDeclarationShadowsWildcardJpaImportForSimpleNames() {
        CompilationUnit unit = StaticJavaParser.parse("""
                package com.acme;

                import jakarta.persistence.*;

                @interface Entity {}

                @Entity
                class OrderEntity {
                }
                """);
        JpaAnnotationNameResolver resolver = JpaAnnotationNameResolver.from(unit);

        assertThat(unit.findAll(AnnotationExpr.class).stream()
                .filter(annotation -> annotation.getNameAsString().equals("Entity"))
                .findFirst()
                .flatMap(resolver::resolve))
                .isEmpty();
    }

    private String resolved(JpaAnnotationNameResolver resolver, CompilationUnit unit, String simpleName) {
        return unit.findAll(AnnotationExpr.class).stream()
                .filter(annotation -> annotation.getName().getIdentifier().equals(simpleName))
                .findFirst()
                .flatMap(resolver::resolve)
                .orElseThrow();
    }
}
