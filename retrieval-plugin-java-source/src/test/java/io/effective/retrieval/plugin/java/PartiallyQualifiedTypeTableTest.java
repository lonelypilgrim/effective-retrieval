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
 * Feature 476 (TQ-001, FR-001..FR-004): {@link JavaCallResolver#resolveType} for a dotted name that misses
 * the exact lookup. The leading segment resolves through the scope tiers; if exactly one project type
 * holds it and the assembled member type is indexed, that type is the answer. Otherwise the pre-476
 * answer stands. Each row states the caller's scope, the project types, the written name and the exact
 * result, and the probes that must be recorded. The TQ-005 mutant a row kills is named in its label.
 */
class PartiallyQualifiedTypeTableTest {

    private record Scope(String pkg, List<String> imports, List<String> wildcards, String enclosing) {
    }

    private record Row(String label, Scope scope, List<String> projectTypes, String name, List<String> expected,
            List<String> probes) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static final List<String> OUTER = List.of("com.acme.a.Outer", "com.acme.a.Outer.Inner",
            "com.acme.a.Outer.Mid", "com.acme.a.Outer.Mid.Deep");

    private static Scope scope(String pkg, List<String> imports, List<String> wildcards) {
        return new Scope(pkg, imports, wildcards, pkg + ".Caller");
    }

    private static Scope plain(String pkg) {
        return scope(pkg, List.of(), List.of());
    }

    private static List<String> with(List<String> base, String... more) {
        List<String> all = new ArrayList<>(base);
        all.addAll(List.of(more));
        return all;
    }

    static Stream<Arguments> rows() {
        Scope imported = scope("com.acme.b", List.of("com.acme.a.Outer"), List.of());
        return Stream.of(
                new Row("US1-1 a single-type import names the holder (mutant 1)", imported, OUTER, "Outer.Inner",
                        List.of("com.acme.a.Outer.Inner"),
                        List.of(key("Outer.Inner"), key("com.acme.a.Outer"), key("com.acme.a.Outer.Inner"))),
                new Row("US1-4 the same package names the holder", plain("com.acme.a"), OUTER, "Outer.Inner",
                        List.of("com.acme.a.Outer.Inner"),
                        List.of(key("com.acme.a.Outer"), key("com.acme.a.Outer.Inner"))),
                new Row("US1-4 an on-demand import names the holder", scope("com.acme.b", List.of(),
                        List.of("com.acme.a")), OUTER, "Outer.Inner", List.of("com.acme.a.Outer.Inner"),
                        List.of(key("com.acme.a.Outer"), key("com.acme.a.Outer.Inner"))),
                new Row("US1-4 an enclosing type's member names the holder",
                        new Scope("com.acme.a", List.of(), List.of(), "com.acme.a.Outer"), OUTER, "Mid.Deep",
                        List.of("com.acme.a.Outer.Mid.Deep"),
                        List.of(key("com.acme.a.Outer.Mid"), key("com.acme.a.Outer.Mid.Deep"))),
                new Row("US2-1 three segments assemble in one probe", imported, OUTER, "Outer.Mid.Deep",
                        List.of("com.acme.a.Outer.Mid.Deep"), List.of(key("com.acme.a.Outer.Mid.Deep"))),
                new Row("US2-3 generic arguments are erased first", imported, OUTER, "Outer.Inner<String>",
                        List.of("com.acme.a.Outer.Inner"), List.of(key("com.acme.a.Outer.Inner"))),
                new Row("FR-002 the project-wide fallback names a unique holder, as for a simple name",
                        plain("com.acme.b"), OUTER, "Outer.Inner", List.of("com.acme.a.Outer.Inner"),
                        List.of(simple("Outer"), key("com.acme.a.Outer.Inner"))),
                new Row("FR-002 two fallback holders are ambiguous: the pre-476 answer stands (mutant 2)",
                        plain("com.acme.b"), with(OUTER, "com.acme.z.Outer", "com.acme.z.Outer.Inner"),
                        "Outer.Inner", List.of("Outer.Inner"), List.of(simple("Outer"))),
                new Row("FR-002 a holder without that member: the pre-476 answer stands (mutant 3)", imported,
                        List.of("com.acme.a.Outer"), "Outer.Inner", List.of("Outer.Inner"),
                        List.of(key("com.acme.a.Outer.Inner"))),
                new Row("FR-003 an imported external holder never reaches a project homonym",
                        scope("com.acme.b", List.of("java.util.Map"), List.of()),
                        List.of("com.acme.z.Map", "com.acme.z.Map.Entry"), "Map.Entry", List.of("Map.Entry"),
                        List.of(key("java.util.Map"))),
                new Row("FR-003 an unshadowed java.lang holder never reaches a project homonym",
                        plain("com.acme.b"), List.of("com.acme.z.Thread", "com.acme.z.Thread.State"),
                        "Thread.State", List.of("Thread.State"), List.of(simple("Thread"))),
                new Row("FR-004 an exact FQN keeps the exact path", imported, OUTER, "com.acme.a.Outer.Inner",
                        List.of("com.acme.a.Outer.Inner"), List.of(key("com.acme.a.Outer.Inner"))),
                new Row("FR-004 an external-looking FQN stays external with no holder probe", imported, OUTER,
                        "java.util.Map.Entry", List.of(), List.of(key("java.util.Map.Entry"))),
                new Row("edge: an unknown holder keeps the pre-476 answer", imported, OUTER, "Missing.Inner",
                        List.of("Missing.Inner"), List.of(simple("Missing")))
        ).map(Arguments::of);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void resolvesAPartiallyQualifiedName(Row row) {
        JavaCallResolver resolver = resolver(row.projectTypes());
        List<String> keys = new ArrayList<>();
        assertThat(resolver.resolveType(row.name(), context(row.scope()), keys::add))
                .as(row.label())
                .containsExactlyElementsOf(row.expected());
        // FR-005 (mutant 4): the holder's tier probes and the assembled probe are recorded, hit or miss.
        assertThat(keys).as("probes recorded for %s", row.label()).containsAll(row.probes());
        if (row.name().startsWith("java.")) {
            assertThat(keys).as("no holder probes for an external FQN").containsExactly(key(row.name()));
        }
    }

    private static String key(String fqn) {
        return JavaResolutionKeys.type(fqn);
    }

    private static String simple(String name) {
        return JavaResolutionKeys.simpleName(name);
    }

    private static JavaCallResolver resolver(List<String> projectTypes) {
        return new JavaCallResolver(JavaCallProjectIndex.from(
                projectTypes.stream().map(PartiallyQualifiedTypeTableTest::type).toList()));
    }

    private static JavaCallResolver.FileContext context(Scope scope) {
        Map<String, String> imports = new LinkedHashMap<>();
        scope.imports().forEach(fqn -> imports.put(JavaCallProjectIndex.simpleName(fqn), fqn));
        return new JavaCallResolver.FileContext(scope.pkg(), imports, scope.wildcards())
                .withEnclosingType(scope.enclosing());
    }

    private static Artifact type(String fqn) {
        String pkg = fqn.substring(0, fqn.indexOf('.', fqn.indexOf('.', fqn.indexOf('.') + 1) + 1));
        return JavaCallLinkTestFixtures.artifact("java.class:" + fqn, "java.class",
                JavaCallProjectIndex.simpleName(fqn), fqn, Map.of(JavaArtifactFields.PACKAGE_NAME, pkg));
    }
}
