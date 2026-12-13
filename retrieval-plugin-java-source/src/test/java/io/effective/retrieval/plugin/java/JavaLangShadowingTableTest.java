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
 * Feature 471 (TQ-001, FR-001, FR-002, FR-005): Java's implicit {@code import java.lang.*} (JLS §7.3) at
 * the unit level. The first table states the caller's scope, the project types present and the simple
 * name written, and asserts the exact FQN list {@link JavaCallResolver#resolveType} returns plus the
 * probes it records. The second table asserts {@link JavaCallResolver#classifyReceiver} for an untyped
 * receiver. The TQ-005 mutant that each row kills is named in its label.
 */
class JavaLangShadowingTableTest {

    private record Scope(String pkg, List<String> imports, List<String> wildcards, String enclosing) {
    }

    private record TypeRow(String label, Scope scope, List<String> projectTypes, String name,
            List<String> expected) {
        @Override
        public String toString() {
            return label;
        }
    }

    private record ClassifyRow(String label, Scope scope, List<String> projectTypes, String receiver,
            JavaCallResolver.ReceiverClassification expected) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static Scope scope(String pkg, List<String> imports, List<String> wildcards, String enclosing) {
        return new Scope(pkg, imports, wildcards, enclosing);
    }

    private static Scope unimported(String pkg) {
        return new Scope(pkg, List.of(), List.of(), pkg + ".Caller");
    }

    static Stream<Arguments> typeRows() {
        List<String> error = List.of("com.acme.a.Error");
        return Stream.of(
                new TypeRow("US1-1 an unimported java.lang name ignores a project homonym (mutant 1)",
                        unimported("com.acme.b"), error, "Error", List.of()),
                new TypeRow("US1-1 the rule holds for Enum (mutant 4)",
                        unimported("com.acme.b"), List.of("com.acme.a.Enum"), "Enum", List.of()),
                new TypeRow("US1-1 the rule holds for a JDK 16 name, Record",
                        unimported("com.acme.b"), List.of("com.acme.z.Record"), "Record", List.of()),
                new TypeRow("US1-1 generic arguments are erased before the rule",
                        unimported("com.acme.b"), List.of("com.acme.a.Class"), "Class<?>", List.of()),
                new TypeRow("US1-1 two homonyms are not an ambiguous link either",
                        unimported("com.acme.b"), List.of("com.acme.a.Error", "com.acme.c.Error"), "Error",
                        List.of()),
                new TypeRow("US1-2 the same package shadows java.lang (mutant 3)",
                        unimported("com.acme.a"), error, "Error", List.of("com.acme.a.Error")),
                new TypeRow("US1-3 a single-type import shadows java.lang",
                        scope("com.acme.b", List.of("com.acme.a.Error"), List.of(), "com.acme.b.Caller"), error,
                        "Error", List.of("com.acme.a.Error")),
                new TypeRow("US1-3 an explicit on-demand import outranks java.lang (mutant 2)",
                        scope("com.acme.b", List.of(), List.of("com.acme.a"), "com.acme.b.Caller"), error,
                        "Error", List.of("com.acme.a.Error")),
                new TypeRow("US1-4 an enclosing member type shadows java.lang",
                        scope("com.acme.b", List.of(), List.of(), "com.acme.b.Outer"),
                        List.of("com.acme.b.Outer", "com.acme.b.Outer.Error", "com.acme.a.Error"), "Error",
                        List.of("com.acme.b.Outer.Error")),
                new TypeRow("US1-5 a non-java.lang name keeps the project-wide fallback",
                        unimported("com.acme.b"), List.of("com.acme.a.Helper"), "Helper",
                        List.of("com.acme.a.Helper")),
                new TypeRow("edge: a lower-case homonym of a java.lang name keeps the fallback",
                        unimported("com.acme.b"), List.of("com.acme.a.string"), "string",
                        List.of("com.acme.a.string")),
                new TypeRow("edge: a qualified homonym keeps the exact path",
                        unimported("com.acme.b"), error, "com.acme.a.Error", List.of("com.acme.a.Error"))
        ).map(Arguments::of);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("typeRows")
    void resolvesJavaLangNamesAfterTheScopeTiers(TypeRow row) {
        JavaCallResolver resolver = resolver(row.projectTypes());
        List<String> keys = new ArrayList<>();
        assertThat(resolver.resolveType(row.name(), context(row.scope()), keys::add))
                .as(row.label())
                .containsExactlyElementsOf(row.expected());
        // FR-005 (mutant 8): every probe is still recorded, the project-wide one included.
        assertThat(keys).as("probes recorded for %s", row.label()).containsAll(probeKeys(row));
    }

    static Stream<Arguments> classifyRows() {
        JavaCallResolver.ReceiverClassification external = JavaCallResolver.ReceiverClassification.EXTERNAL;
        JavaCallResolver.ReceiverClassification local = JavaCallResolver.ReceiverClassification.PROJECT_LOCAL;
        return Stream.of(
                new ClassifyRow("US2-1 a bare java.lang receiver is external (mutant 5)",
                        unimported("com.acme.b"), List.of(), "Integer", external),
                new ClassifyRow("US2-1 a bare java.lang receiver with a homonym elsewhere is external (mutant 1)",
                        unimported("com.acme.b"), List.of("com.acme.z.Integer"), "Integer", external),
                new ClassifyRow("US2-2 a dotted receiver on a java.lang first segment is external (mutant 6)",
                        unimported("com.acme.b"), List.of(), "System.out", external),
                new ClassifyRow("US2-2 System.err is external",
                        unimported("com.acme.b"), List.of(), "System.err", external),
                new ClassifyRow("US2-2 a chained call on a java.lang type is external",
                        unimported("com.acme.b"), List.of(), "Thread.currentThread()", external),
                new ClassifyRow("edge: a java.lang chain that returns a project type is still external (documented)",
                        unimported("com.acme.b"), List.of("com.acme.b.Kind"), "Enum.valueOf(Kind.class, s)", external),
                new ClassifyRow("US2-3 a same-package homonym keeps the bare receiver project-local",
                        unimported("com.acme.b"), List.of("com.acme.b.Integer"), "Integer", local),
                new ClassifyRow("US2-3 a same-package homonym keeps the dotted receiver project-local (mutant 7)",
                        unimported("com.acme.b"), List.of("com.acme.b.System"), "System.out", local),
                new ClassifyRow("US2-3 an imported homonym keeps the dotted receiver project-local (mutant 7)",
                        scope("com.acme.b", List.of("com.acme.a.System"), List.of(), "com.acme.b.Caller"),
                        List.of("com.acme.a.System"), "System.out", local),
                new ClassifyRow("US2-3 an on-demand homonym keeps the dotted receiver project-local (pre-impl r1)",
                        scope("com.acme.b", List.of(), List.of("com.acme.a"), "com.acme.b.Caller"),
                        List.of("com.acme.a.System"), "System.out", local),
                new ClassifyRow("US2-4 an unknown name stays project-local",
                        unimported("com.acme.b"), List.of(), "Missing", local),
                new ClassifyRow("US2-4 an unknown dotted name stays project-local",
                        unimported("com.acme.b"), List.of(), "Missing.out", local),
                new ClassifyRow("FR-002 a lower-case local named like a java.lang type stays project-local",
                        unimported("com.acme.b"), List.of(), "system.out", local),
                new ClassifyRow("FR-002 a first segment that is not an identifier never matches",
                        unimported("com.acme.b"), List.of(), "(System.out)", local),
                new ClassifyRow("FR-002 an array access on a java.lang-named segment never matches",
                        unimported("com.acme.b"), List.of(), "String[0].x", local)
        ).map(Arguments::of);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("classifyRows")
    void classifiesUntypedJavaLangReceivers(ClassifyRow row) {
        List<String> keys = new ArrayList<>();
        assertThat(resolver(row.projectTypes()).classifyReceiver(row.receiver(), context(row.scope()), keys::add))
                .as(row.label())
                .isEqualTo(row.expected());
        // Plan D3 (mutant 10): the probes classification reads are recorded, so a type added later in the
        // caller's package re-links it. A dotted java.lang receiver probes its first segment.
        String first = row.receiver().contains(".")
                ? row.receiver().substring(0, row.receiver().indexOf('.')) : row.receiver();
        if (JavaLangNames.contains(first)) {
            assertThat(keys).as("probes recorded for %s", row.label())
                    .contains(JavaResolutionKeys.type(row.scope().pkg() + "." + first),
                            JavaResolutionKeys.simpleName(first));
        }
    }

    private static JavaCallResolver resolver(List<String> projectTypes) {
        return new JavaCallResolver(JavaCallProjectIndex.from(
                projectTypes.stream().map(JavaLangShadowingTableTest::type).toList()));
    }

    private static JavaCallResolver.FileContext context(Scope scope) {
        Map<String, String> imports = new LinkedHashMap<>();
        scope.imports().forEach(fqn -> imports.put(JavaCallProjectIndex.simpleName(fqn), fqn));
        return new JavaCallResolver.FileContext(scope.pkg(), imports, scope.wildcards())
                .withEnclosingType(scope.enclosing());
    }

    private static List<String> probeKeys(TypeRow row) {
        String erased = JavaCallProjectIndex.eraseGenericArguments(row.name());
        if (erased.contains(".")) {
            return List.of(JavaResolutionKeys.type(erased));
        }
        Scope scope = row.scope();
        List<String> keys = new ArrayList<>();
        keys.add(JavaResolutionKeys.type(scope.pkg() + "." + erased));
        scope.wildcards().forEach(w -> keys.add(JavaResolutionKeys.type(w + "." + erased)));
        keys.add(JavaResolutionKeys.simpleName(erased));
        return keys;
    }

    private static Artifact type(String fqn) {
        String simple = JavaCallProjectIndex.simpleName(fqn);
        String pkg = fqn.substring(0, fqn.indexOf('.', fqn.indexOf('.', fqn.indexOf('.') + 1) + 1));
        return JavaCallLinkTestFixtures.artifact("java.class:" + fqn, "java.class", simple, fqn,
                Map.of(JavaArtifactFields.PACKAGE_NAME, pkg));
    }
}
