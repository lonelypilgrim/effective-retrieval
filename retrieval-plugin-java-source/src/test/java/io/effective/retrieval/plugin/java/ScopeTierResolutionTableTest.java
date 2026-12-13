package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 468 (TQ-001, FR-001): one row per scope-tier interaction. Each row states the caller's
 * package, single-type imports, on-demand imports and enclosing type, the project types present, and
 * the simple name written; it asserts the exact FQN list {@link JavaCallResolver#resolveType} returns.
 *
 * <p>Rows whose expectation equals today's union (US1-5, US1-6, the qualified-name row) pin unchanged
 * behaviour; the mutant that kills each is named in the row label.
 */
class ScopeTierResolutionTableTest {

    private record Row(String label, String pkg, List<String> imports, List<String> wildcards,
            String enclosing, List<String> projectTypes, String name, List<String> expected) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static Row row(String label, String pkg, List<String> imports, List<String> wildcards,
            String enclosing, List<String> types, String name, List<String> expected) {
        return new Row(label, pkg, imports, wildcards, enclosing, types, name, expected);
    }

    static Stream<Arguments> rows() {
        List<String> ab = List.of("a.Cache", "b.Cache");
        return Stream.of(
                row("US1-1 single-type import beats a homonym (mutant 1)",
                        "c", List.of("a.Cache"), List.of(), "c.Caller", ab, "Cache", List.of("a.Cache")),
                row("US1-2 import of a non-project type is authoritative (mutant 2)",
                        "c", List.of("ext.Cache"), List.of(), "c.Caller", List.of("a.Cache"), "Cache", List.of()),
                row("US1-3 single-type import shadows the package (mutant 3)",
                        "a", List.of("b.Cache"), List.of(), "a.Caller", ab, "Cache", List.of("b.Cache")),
                row("US1-4 package shadows on-demand imports (mutant 4)",
                        "a", List.of(), List.of("b"), "a.Caller", ab, "Cache", List.of("a.Cache")),
                row("US1-5 two on-demand matches stay ambiguous (unchanged; mutant: later tier breaks tie)",
                        "c", List.of(), List.of("a", "b"), "c.Caller", ab, "Cache", List.of("a.Cache", "b.Cache")),
                row("US1-6 no scope match uses the project-wide fallback (unchanged; mutant: drop tier 5)",
                        "c", List.of(), List.of(), "c.Caller", List.of("a.Cache"), "Cache", List.of("a.Cache")),
                row("US1-7 an on-demand match outranks the fallback (mutant 4b)",
                        "c", List.of(), List.of("a"), "c.Caller", ab, "Cache", List.of("a.Cache")),
                row("US2-1 own member type beats a project import (mutant 5)",
                        "a", List.of("b.Cache"), List.of(), "a.Outer", List.of("a.Outer", "a.Outer.Cache", "b.Cache"),
                        "Cache", List.of("a.Outer.Cache")),
                row("US2-2 an enclosing type's member is in scope from a nested type (mutant 5)",
                        "a", List.of("b.Cache"), List.of(), "a.Outer.Inner",
                        List.of("a.Outer", "a.Outer.Inner", "a.Outer.Cache", "b.Cache"),
                        "Cache", List.of("a.Outer.Cache")),
                row("US2-3 the innermost member wins (mutant: outermost first)",
                        "a", List.of("b.Cache"), List.of(), "a.Outer.Inner",
                        List.of("a.Outer", "a.Outer.Inner", "a.Outer.Inner.Cache", "a.Outer.Cache", "b.Cache"),
                        "Cache", List.of("a.Outer.Inner.Cache")),
                row("US2-4 another class's member type is not in scope (mutant: package-wide member scan)",
                        "a", List.of("b.Cache"), List.of(), "a.Other",
                        List.of("a.Outer", "a.Outer.Cache", "a.Other", "b.Cache"), "Cache", List.of("b.Cache")),
                row("edge: single-type import of a nested project type",
                        "c", List.of("a.Outer.Cache"), List.of(), "c.Caller", List.of("a.Outer", "a.Outer.Cache", "b.Cache"),
                        "Cache", List.of("a.Outer.Cache")),
                row("edge: on-demand import of a type brings its members in",
                        "c", List.of(), List.of("a.Outer"), "c.Caller", List.of("a.Outer", "a.Outer.Cache", "b.Cache"),
                        "Cache", List.of("a.Outer.Cache")),
                row("edge: an import naming no known type still decides",
                        "c", List.of("a.caches.Cache"), List.of(), "c.Caller", List.of("a.cache.Cache"),
                        "Cache", List.of()),
                row("edge: an import of an unindexed type suppresses the fallback (pre-impl r1)",
                        "com.acme.app", List.of("com.external.Missing"), List.of(), "com.acme.app.Caller",
                        List.of("com.acme.Missing"), "Missing", List.of()),
                row("edge: generic arguments are erased before the tiers",
                        "c", List.of("a.Cache"), List.of(), "c.Caller", ab, "Cache<String, Integer>", List.of("a.Cache")),
                row("edge: a qualified name keeps the exact path (unchanged; mutant: tiers on qualified names)",
                        "c", List.of("a.Cache"), List.of(), "c.Caller", ab, "b.Cache", List.of("b.Cache")),
                row("edge: a nested type names itself against a rival import",
                        "a", List.of("x.Inner"), List.of(), "a.Outer.Inner",
                        List.of("a.Outer", "a.Outer.Inner", "x.Inner"), "Inner", List.of("a.Outer.Inner")),
                row("edge: a nested type names its top-level enclosing type",
                        "a", List.of(), List.of(), "a.Outer.Inner",
                        List.of("a.Outer", "a.Outer.Inner", "x.Outer"), "Outer", List.of("a.Outer")),
                row("edge: no enclosing type leaves tier 1 empty",
                        "a", List.of("b.Cache"), List.of(), "", List.of("a.Outer.Cache", "b.Cache"),
                        "Cache", List.of("b.Cache"))
        ).map(Arguments::of);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void resolvesByJavaScopeOrder(Row row) {
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(
                row.projectTypes().stream().map(ScopeTierResolutionTableTest::type).toList()));
        Map<String, String> imports = new LinkedHashMap<>();
        row.imports().forEach(fqn -> imports.put(JavaCallProjectIndex.simpleName(fqn), fqn));
        JavaCallResolver.FileContext context = new JavaCallResolver.FileContext(row.pkg(), imports, row.wildcards())
                .withEnclosingType(row.enclosing());

        List<String> keys = new ArrayList<>();
        assertThat(resolver.resolveType(row.name(), context, keys::add))
                .as(row.label())
                .containsExactlyElementsOf(row.expected());
        // FR-005: the legacy probes (package, import, on-demand, project-wide) are always recorded.
        assertThat(keys).as("legacy probes recorded for %s", row.label()).containsAll(legacyKeys(row));
    }

    private static List<String> legacyKeys(Row row) {
        String erased = JavaCallProjectIndex.eraseGenericArguments(row.name());
        if (erased.contains(".")) {
            return List.of(JavaResolutionKeys.type(erased));
        }
        List<String> keys = new ArrayList<>();
        keys.add(JavaResolutionKeys.type(row.pkg().isEmpty() ? erased : row.pkg() + "." + erased));
        row.imports().stream().filter(fqn -> JavaCallProjectIndex.simpleName(fqn).equals(erased))
                .forEach(fqn -> keys.add(JavaResolutionKeys.type(fqn)));
        row.wildcards().forEach(w -> keys.add(JavaResolutionKeys.type(w + "." + erased)));
        keys.add(JavaResolutionKeys.simpleName(erased));
        return keys;
    }

    private static Artifact type(String fqn) {
        String pkg = fqn.contains(".") ? fqn.substring(0, fqn.indexOf('.')) : "";
        return JavaCallLinkTestFixtures.artifact("java.class:" + fqn, "java.class",
                JavaCallProjectIndex.simpleName(fqn), fqn, Map.of(JavaArtifactFields.PACKAGE_NAME, pkg));
    }
}
