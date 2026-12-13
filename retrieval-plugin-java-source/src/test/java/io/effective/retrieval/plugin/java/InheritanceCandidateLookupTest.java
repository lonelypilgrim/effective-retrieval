package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 494 (contract C3/C4, TQ-006): the WARN/INFO decision on {@code inheritance.supertype-unresolved}
 * equals the pre-494 linear scan over {@code context.artifacts()}, and one extractor instance gives each
 * context exactly its own answer whatever ran before it or beside it. Driven only through
 * {@link JavaInheritanceLinkExtractor#extract(LinkContext)}.
 */
class InheritanceCandidateLookupTest {

    private static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation");

    @TempDir
    Path root;

    private int projects;

    /** A project written to its own directory; its artifacts are extracted once and reused. */
    private List<Artifact> project(Map<String, String> files) throws IOException {
        Path dir = root.resolve("p" + projects++);
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path path = dir.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        return new JavaSourceArtifactExtractor().extract(dir);
    }

    private static LinkContext context(List<Artifact> artifacts) {
        return new LinkContext(
                new ProjectProfile("t", Path.of("."), List.of(), List.of(), Map.of(), List.of(), Map.of(), "g"),
                query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    private static List<Diagnostic> supertypeDiagnostics(JavaInheritanceLinkExtractor extractor,
            List<Artifact> artifacts) {
        LinkContext context = context(artifacts);
        extractor.extract(context);
        return context.diagnostics().stream()
                .filter(d -> JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED.equals(d.code()))
                .toList();
    }

    /** The pre-494 {@code hasProjectSimpleNameCandidate} scan, held verbatim by the test. */
    private static boolean scan(List<Artifact> artifacts, String writtenName) {
        String erased = JavaCallProjectIndex.eraseGenericArguments(JavaCallProjectIndex.normalizeType(writtenName));
        String simple = JavaCallProjectIndex.simpleName(erased);
        for (Artifact artifact : artifacts) {
            if (TYPE_KINDS.contains(artifact.kind())
                    && simple.equals(JavaCallProjectIndex.simpleName(artifact.qualifiedName()))) {
                return true;
            }
        }
        return false;
    }

    private static String file(String pkg, String body) {
        return "package " + pkg + ";\n" + body + "\n";
    }

    // ---- (a) fixtures --------------------------------------------------------------------------------

    private DiagnosticSeverity onlySeverity(List<Artifact> artifacts) {
        List<Diagnostic> d = supertypeDiagnostics(new JavaInheritanceLinkExtractor(), artifacts);
        assertThat(d).hasSize(1);
        return d.get(0).severity();
    }

    @Test
    void unresolvedSimpleNameWithAProjectTypeOfThatNameIsWarn() throws IOException {
        List<Artifact> artifacts = project(Map.of(
                "src/main/java/p/Foo.java", file("p", "public class Foo {}"),
                "src/main/java/r/Sub.java", file("r", "public class Sub extends Foo {}")));
        assertThat(onlySeverity(artifacts)).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void unresolvedQualifiedGenericNameWithAProjectTypeOfThatSimpleNameIsWarn() throws IOException {
        List<Artifact> artifacts = project(Map.of(
                "src/main/java/p/Foo.java", file("p", "public class Foo {}"),
                "src/main/java/r/Sub.java", file("r", "public class Sub extends q.Foo<\n    String> {}")));
        List<Diagnostic> d = supertypeDiagnostics(new JavaInheritanceLinkExtractor(), artifacts);
        assertThat(d).hasSize(1);
        assertThat(d.get(0).severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.get(0).details()).containsEntry("unresolvedName", "q.Foo");
    }

    @Test
    void unresolvedNameWithNoProjectTypeOfThatNameIsInfo() throws IOException {
        List<Artifact> artifacts = project(Map.of(
                "src/main/java/p/Bar.java", file("p", "public class Bar {}"),
                "src/main/java/r/Sub.java", file("r", "public class Sub extends Foo {}")));
        assertThat(onlySeverity(artifacts)).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void eachOfTheFiveTypeKindsCountsAsACandidate() throws IOException {
        Map<String, String> declarations = new LinkedHashMap<>();
        declarations.put("java.class", "public class Foo {}");
        declarations.put("java.interface", "public interface Foo {}");
        declarations.put("java.enum", "public enum Foo { A }");
        declarations.put("java.record", "public record Foo(int x) {}");
        declarations.put("java.annotation", "public @interface Foo {}");
        for (Map.Entry<String, String> declaration : declarations.entrySet()) {
            List<Artifact> artifacts = project(Map.of(
                    "src/main/java/p/Foo.java", file("p", declaration.getValue()),
                    "src/main/java/r/Sub.java", file("r", "public class Sub extends Foo {}")));
            assertThat(artifacts).anyMatch(a -> declaration.getKey().equals(a.kind())
                    && "p.Foo".equals(a.qualifiedName()));
            assertThat(onlySeverity(artifacts)).as(declaration.getKey()).isEqualTo(DiagnosticSeverity.WARN);
        }
    }

    @Test
    void aNestedProjectTypeCountsByItsOwnSimpleName() throws IOException {
        List<Artifact> artifacts = project(Map.of(
                "src/main/java/p/Outer.java", file("p", "public class Outer { public static class Inner {} }"),
                "src/main/java/r/Sub.java", file("r", "public class Sub extends Inner {}")));
        assertThat(onlySeverity(artifacts)).isEqualTo(DiagnosticSeverity.WARN);
    }

    @Test
    void aMethodNamedLikeTheSupertypeIsNotACandidate() throws IOException {
        List<Artifact> artifacts = project(Map.of(
                "src/main/java/p/Bar.java", file("p", "public class Bar { public void Foo() {} }"),
                "src/main/java/r/Sub.java", file("r", "public class Sub extends Foo {}")));
        assertThat(artifacts).anyMatch(a -> "java.method".equals(a.kind()));
        assertThat(onlySeverity(artifacts)).isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void anEmptyArtifactListEmitsNoDiagnostic() {
        assertThat(supertypeDiagnostics(new JavaInheritanceLinkExtractor(), List.of())).isEmpty();
    }

    // ---- T012: the lookup directly -------------------------------------------------------------------

    @Test
    void hasProjectTypeWithSimpleNameNormalisesErasesAndTakesTheSimpleName() throws IOException {
        List<Artifact> artifacts = project(Map.of(
                "src/main/java/p/Foo.java", file("p", "public class Foo { public void Bar() {} }"),
                "src/main/java/p/Outer.java", file("p", "public class Outer { public static class Inner {} }")));
        TypeResolver resolver = new TypeResolver(JavaCallProjectIndex.from(artifacts));

        assertThat(resolver.hasProjectTypeWithSimpleName(null)).isFalse();
        assertThat(resolver.hasProjectTypeWithSimpleName("")).isFalse();
        assertThat(resolver.hasProjectTypeWithSimpleName("Foo")).isTrue();
        assertThat(resolver.hasProjectTypeWithSimpleName("Foo ")).isTrue();
        assertThat(resolver.hasProjectTypeWithSimpleName("q.Foo<T>")).isTrue();
        assertThat(resolver.hasProjectTypeWithSimpleName("q.Foo<\n    java.util.List<T>>")).isTrue();
        assertThat(resolver.hasProjectTypeWithSimpleName("Inner")).isTrue();
        assertThat(resolver.hasProjectTypeWithSimpleName("Outer.Inner")).isTrue();
        // A method named Bar is not a type; no type is named Baz.
        assertThat(resolver.hasProjectTypeWithSimpleName("Bar")).isFalse();
        assertThat(resolver.hasProjectTypeWithSimpleName("Baz")).isFalse();
        for (String written : List.of("Foo", "Foo ", "q.Foo<T>", "Inner", "Outer.Inner", "Bar", "Baz", "")) {
            assertThat(resolver.hasProjectTypeWithSimpleName(written)).as(written).isEqualTo(scan(artifacts, written));
        }
    }

    // ---- (b) seeded contexts against the scan ----------------------------------------------------------

    private static final String[] NAMES = {"Foo", "Bar", "Baz", "Qux", "Node", "Item", "Holder", "Zed"};

    private record Generated(List<Artifact> artifacts, int unresolvedClauses) {
    }

    /**
     * Package {@code p} holds project types of mixed kinds, some with a nested type, some with a method
     * named from the same pool. Package {@code r} holds 1–10 classes, each with exactly one supertype
     * clause that cannot resolve from {@code r} (no imports, package {@code q} does not exist). So every
     * clause yields one diagnostic, and the count never exceeds the per-code sample budget of 10.
     */
    private Generated generate(Random random) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        List<String> nested = new ArrayList<>();
        int typeCount = 2 + random.nextInt(14);
        List<String> pool = new ArrayList<>(List.of(NAMES));
        java.util.Collections.shuffle(pool, random);
        for (int i = 0; i < typeCount; i++) {
            String name = i < pool.size() ? pool.get(i) : "T" + i;
            String member = random.nextInt(3) == 0 ? "public void " + NAMES[random.nextInt(NAMES.length)] + "() {}" : "";
            String body = switch (random.nextInt(5)) {
                case 0 -> {
                    String inner = random.nextBoolean() ? "public static class In" + i + "<T> {}" : "";
                    if (!inner.isEmpty()) {
                        nested.add("In" + i);
                    }
                    yield "public class " + name + "<T> { " + member + " " + inner + " }";
                }
                case 1 -> "public interface " + name + " { " + (member.isEmpty() ? "" : "void " + NAMES[random.nextInt(NAMES.length)] + "();") + " }";
                case 2 -> "public enum " + name + " { A; " + member + " }";
                case 3 -> "public record " + name + "(int x) { " + member + " }";
                default -> "public @interface " + name + " {}";
            };
            files.put("src/main/java/p/" + name + ".java", file("p", body));
        }
        int clauses = 1 + random.nextInt(10);
        for (int j = 0; j < clauses; j++) {
            String written = switch (random.nextInt(5)) {
                case 0 -> NAMES[random.nextInt(NAMES.length)];
                case 1 -> "q." + NAMES[random.nextInt(NAMES.length)] + "<String>";
                case 2 -> nested.isEmpty() ? "Ext" + j : nested.get(random.nextInt(nested.size()));
                case 3 -> "Ext" + j;
                default -> NAMES[random.nextInt(NAMES.length)] + "<\n  java.util.List<String>>";
            };
            String keyword = random.nextInt(4) == 0 ? "implements" : "extends";
            files.put("src/main/java/r/S" + j + ".java", file("r", "public class S" + j + " " + keyword + " " + written + " {}"));
        }
        return new Generated(project(files), clauses);
    }

    @Test
    void severityEqualsThePreChangeScanOverSeededContexts() throws IOException {
        Random random = new Random(494_0_2026L);
        JavaInheritanceLinkExtractor extractor = new JavaInheritanceLinkExtractor();
        int diagnostics = 0;
        int warn = 0;
        int minArtifacts = Integer.MAX_VALUE;
        int maxArtifacts = 0;
        for (int i = 0; i < 200; i++) {
            Generated g = generate(random);
            minArtifacts = Math.min(minArtifacts, g.artifacts().size());
            maxArtifacts = Math.max(maxArtifacts, g.artifacts().size());
            List<Diagnostic> d = supertypeDiagnostics(extractor, g.artifacts());
            assertThat(d).as("context %d: none omitted by the sample budget", i).hasSize(g.unresolvedClauses());
            for (Diagnostic diagnostic : d) {
                String unresolved = (String) diagnostic.details().get("unresolvedName");
                DiagnosticSeverity expected = scan(g.artifacts(), unresolved)
                        ? DiagnosticSeverity.WARN : DiagnosticSeverity.INFO;
                assertThat(diagnostic.severity()).as("context %d, %s", i, diagnostic.message()).isEqualTo(expected);
                diagnostics++;
                if (expected == DiagnosticSeverity.WARN) {
                    warn++;
                }
            }
        }
        // The corpus must exercise both arms and stay in the specified size band.
        assertThat(warn).isGreaterThan(100);
        assertThat(diagnostics - warn).isGreaterThan(100);
        assertThat(minArtifacts).isGreaterThanOrEqualTo(5);
        assertThat(maxArtifacts).isLessThanOrEqualTo(60);
    }

    // ---- (c) isolation on one instance ---------------------------------------------------------------

    private record Seen(String code, DiagnosticSeverity severity, Map<String, Object> details) {
    }

    private static List<Seen> seen(JavaInheritanceLinkExtractor extractor, List<Artifact> artifacts) {
        LinkContext context = context(artifacts);
        extractor.extract(context);
        return context.diagnostics().stream().map(d -> new Seen(d.code(), d.severity(), d.details())).toList();
    }

    @Test
    void oneInstanceGivesEachContextItsOwnAnswerInAnyOrderAndConcurrently() throws Exception {
        List<Artifact> a = project(Map.of(
                "src/main/java/p/Foo.java", file("p", "public class Foo {}"),
                "src/main/java/r/Sub.java", file("r", "public class Sub extends Foo {}")));
        List<Artifact> b = project(Map.of(
                "src/main/java/p/Bar.java", file("p", "public class Bar {}"),
                "src/main/java/r/Sub.java", file("r", "public class Sub extends Foo {}")));
        List<Seen> aloneA = seen(new JavaInheritanceLinkExtractor(), a);
        List<Seen> aloneB = seen(new JavaInheritanceLinkExtractor(), b);
        assertThat(aloneA).extracting(Seen::severity).containsExactly(DiagnosticSeverity.WARN);
        assertThat(aloneB).extracting(Seen::severity).containsExactly(DiagnosticSeverity.INFO);

        JavaInheritanceLinkExtractor shared = new JavaInheritanceLinkExtractor();
        assertThat(seen(shared, a)).isEqualTo(aloneA);
        assertThat(seen(shared, b)).isEqualTo(aloneB);
        assertThat(seen(shared, a)).isEqualTo(aloneA);

        ExecutorService pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int t = 0; t < 16; t++) {
                int thread = t;
                results.add(pool.submit(() -> {
                    for (int k = 0; k < 50; k++) {
                        boolean useA = (thread + k) % 2 == 0;
                        List<Seen> got = seen(shared, useA ? a : b);
                        if (!got.equals(useA ? aloneA : aloneB)) {
                            return false;
                        }
                    }
                    return true;
                }));
            }
            for (Future<Boolean> result : results) {
                assertThat(result.get(60, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
