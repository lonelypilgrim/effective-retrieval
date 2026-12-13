package io.effective.retrieval.plugin.spring;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpringJavaTypeResolverTest {
    @Test
    void treatsImplicitJavaLangAndImportedPlatformTypesAsExternal() {
        SpringJavaTypeResolver.FileContext context = context("""
                package com.acme.orders;

                import java.time.Clock;
                import java.util.Optional;
                import org.slf4j.Logger;
                import com.acme.orders.OrderRepository;

                class TypeUseFixture {
                }
                """);

        List<String> externalTypes = List.of(
                "String",
                "Object",
                "Integer",
                "Boolean",
                "RuntimeException",
                "Clock",
                "Optional<String>",
                "Logger",
                "java.math.BigDecimal");
        List<String> projectTypes = List.of(
                "OrderRepository",
                "OrderRepository[]",
                "OrderRepository...",
                "List<OrderRepository>",
                "com.acme.orders.OrderRepository");

        assertThat(externalTypes)
                .as("implicit java.lang and imported platform types should not emit Spring injection diagnostics")
                .allSatisfy(type -> assertThat(SpringJavaTypeResolver.isExternalType(type, context))
                        .as(type)
                        .isTrue());
        assertThat(projectTypes)
                .as("project-local types remain eligible for Spring bean resolution")
                .allSatisfy(type -> assertThat(SpringJavaTypeResolver.isExternalType(type, context))
                        .as(type)
                        .isFalse());
    }

    @Test
    void normalizesArraysVarargsGenericsAndQualifiedNamesBeforeQualification() {
        SpringJavaTypeResolver.FileContext context = context("""
                package com.acme.orders;

                import com.acme.shared.AuditClient;

                class TypeUseFixture {
                }
                """);

        assertThat(SpringJavaTypeResolver.qualifyLocalSourceType("OrderRepository[]", context))
                .isEqualTo("com.acme.orders.OrderRepository");
        assertThat(SpringJavaTypeResolver.qualifyLocalSourceType("OrderRepository...", context))
                .isEqualTo("com.acme.orders.OrderRepository");
        assertThat(SpringJavaTypeResolver.qualifyLocalSourceType("List<OrderRepository>", context))
                .isEqualTo("com.acme.orders.List");
        assertThat(SpringJavaTypeResolver.qualifyLocalSourceType("AuditClient", context))
                .isEqualTo("com.acme.shared.AuditClient");
        assertThat(SpringJavaTypeResolver.qualifyLocalSourceType("java.time.Clock", context))
                .isBlank();
    }

    private SpringJavaTypeResolver.FileContext context(String source) {
        ParserConfiguration configuration = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17);
        CompilationUnit unit = new JavaParser(configuration).parse(source).getResult().orElseThrow();
        return SpringJavaTypeResolver.from(unit);
    }
}
