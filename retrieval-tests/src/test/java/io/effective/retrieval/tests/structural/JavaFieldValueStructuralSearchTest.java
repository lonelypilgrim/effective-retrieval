package io.effective.retrieval.tests.structural;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.And;
import io.effective.retrieval.core.api.model.structural.StructuralPredicate.Leaf;
import io.effective.retrieval.core.api.model.structural.StructuralSearchRequest;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.plugin.java.JavaSourceRetrievalPlugin;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 298 (FR-005/FR-013/SC-004) — {@code java.field} {@code attr.value} structural search uses
 * substring globs because initializer values are stored in raw source form (leading quote).
 */
class JavaFieldValueStructuralSearchTest {

    @TempDir
    Path projectRoot;

    @Test
    void valueSubstringGlobResolvesInitializedFieldAndPrefixGlobDoesNot() throws IOException {
        StructuralSearchFixture.write(projectRoot, "src/main/java/com/example/Config.java", """
                package com.example;
                class Config {
                    private static final String KEY_JDBC_DRIVER = "db.driver";
                }
                """);
        assertThat(new JavaSourceRetrievalPlugin().descriptor().structuralAttributes())
                .anyMatch(attribute -> "java.field".equals(attribute.kind())
                        && "value".equals(attribute.attribute()));
        RetrievalService service = RetrievalRuntimeFactory.withPlugins(List.of(new JavaSourceRetrievalPlugin()))
                .create(projectRoot);
        service.indexProject(projectRoot);

        AgentNavigationResponse<RankedResult> substringSearch = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(
                        new Leaf("kind", "java.field"),
                        new Leaf("value", "*db.driver*")))));
        assertThat(substringSearch.data()).extracting(RankedResult::artifactId)
                .contains("java.field:com.example.Config#KEY_JDBC_DRIVER");

        AgentNavigationResponse<RankedResult> prefixSearch = service.structuralSearch(new StructuralSearchRequest(
                new And(List.of(
                        new Leaf("kind", "java.field"),
                        new Leaf("value", "db.driver*")))));
        assertThat(prefixSearch.data()).extracting(RankedResult::artifactId)
                .doesNotContain("java.field:com.example.Config#KEY_JDBC_DRIVER");
    }
}
