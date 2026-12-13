package io.effective.retrieval.plugin.spring;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.AnnotationExpr;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpringAnnotationNameResolverTest {
    @Test
    void resolvesFullyQualifiedExplicitImportAndWildcardSpringAnnotations() {
        CompilationUnit unit = StaticJavaParser.parse("""
                package com.acme;
                import org.springframework.stereotype.Service;
                import org.springframework.context.annotation.*;
                @Service
                @org.springframework.stereotype.Repository
                class OrderService {
                    @Bean Object orderClient() { return null; }
                }
                """);
        SpringAnnotationNameResolver resolver = SpringAnnotationNameResolver.from(unit);

        assertThat(resolved(resolver, unit, "Service")).isEqualTo("org.springframework.stereotype.Service");
        assertThat(resolved(resolver, unit, "Repository")).isEqualTo("org.springframework.stereotype.Repository");
        assertThat(resolved(resolver, unit, "Bean")).isEqualTo("org.springframework.context.annotation.Bean");
    }

    @Test
    void refusesSimpleNamesWithoutSpringImportEvidence() {
        CompilationUnit unit = StaticJavaParser.parse("""
                package com.acme;
                @Service
                class OrderService {
                }
                """);
        SpringAnnotationNameResolver resolver = SpringAnnotationNameResolver.from(unit);

        assertThat(resolver.resolve(unit.findFirst(AnnotationExpr.class).orElseThrow())).isEmpty();
    }

    private String resolved(SpringAnnotationNameResolver resolver, CompilationUnit unit, String simpleName) {
        return unit.findAll(AnnotationExpr.class).stream()
                .filter(annotation -> annotation.getName().getIdentifier().equals(simpleName))
                .findFirst()
                .flatMap(resolver::resolve)
                .orElseThrow();
    }
}
