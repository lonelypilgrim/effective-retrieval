package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 468 (TQ-002, US1 + US2, FR-001/FR-002/FR-004/FR-008): end-to-end through the real extractor.
 * Every receiver form the extractor types (field, local, {@code var}, cast, constructor) resolves its
 * simple name by Java's scope order. Assertions are exact: each caller method's full set of {@code calls}
 * targets with confidence and {@code targetPrecision}.
 */
class ImportAwareCallLinkTest {

    @TempDir
    Path project;

    private LinkContext context;

    private static final String CACHE_BODY = """
            {
                public Cache() { }
                public void put(String key) { }
            }
            """;

    private void cache(String pkg) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + pkg + "/Cache.java",
                "package " + pkg + ";\npublic class Cache " + CACHE_BODY);
    }

    private void source(String pkg, String name, String body) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + pkg + "/" + name + ".java", body);
    }

    private List<Link> run() {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        this.context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        return new ArrayList<>(new JavaCallLinkExtractor().extract(context));
    }

    /** source method id → sorted "target|confidence|targetPrecision" for every `calls` link it emits. */
    private static Map<String, TreeSet<String>> callsBySource(List<Link> links) {
        Map<String, TreeSet<String>> out = new TreeMap<>();
        for (Link link : links) {
            if (!"calls".equals(link.type())) {
                continue;
            }
            out.computeIfAbsent(link.sourceId(), ignored -> new TreeSet<>())
                    .add(link.targetId() + "|" + link.confidence() + "|" + link.fields().get("targetPrecision"));
        }
        return out;
    }

    private static TreeSet<String> set(String... values) {
        return new TreeSet<>(List.of(values));
    }

    private List<String> diagnosticCodesFor(String sourcePathSuffix) {
        return context.diagnostics().stream()
                .filter(d -> d.sourceLocation() != null && d.sourceLocation().endsWith(sourcePathSuffix))
                .map(Diagnostic::code)
                .sorted()
                .toList();
    }

    private static final String A_PUT = "java.method:a.Cache#put(String)|INFERRED|exact-member";
    private static final String A_NEW = "java.constructor:a.Cache#<init>()|INFERRED|exact-member";
    private static final String B_NEW = "java.constructor:b.Cache#<init>()|INFERRED|exact-member";

    @Test
    void us1_singleTypeImportDecidesEveryReceiverForm() throws IOException {
        cache("a");
        cache("b");
        source("c", "ImportsA", """
                package c;
                import a.Cache;
                public class ImportsA {
                    private Cache field = null;
                    public void viaCtor() { new Cache(); }
                    public void viaField() { field.put("k"); }
                    public void viaLocal() { Cache local = null; local.put("k"); }
                    public void viaVar() { var v = new Cache(); v.put("k"); }
                    public void viaCast(Object o) { ((Cache) o).put("k"); }
                }
                """);

        Map<String, TreeSet<String>> calls = callsBySource(run());

        assertThat(calls).containsEntry("java.method:c.ImportsA#viaCtor()", set(A_NEW));
        assertThat(calls).containsEntry("java.method:c.ImportsA#viaField()", set(A_PUT));
        assertThat(calls).containsEntry("java.method:c.ImportsA#viaLocal()", set(A_PUT));
        assertThat(calls).containsEntry("java.method:c.ImportsA#viaVar()", set(A_NEW, A_PUT));
        assertThat(calls).containsEntry("java.method:c.ImportsA#viaCast(Object)", set(A_PUT));
        assertThat(diagnosticCodesFor("c/ImportsA.java"))
                .doesNotContain(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE);
    }

    @Test
    void us1_importOfANonProjectTypeNeverLinksToTheProjectHomonym() throws IOException {
        cache("a");
        source("c", "ImportsExt", """
                package c;
                import ext.Cache;
                public class ImportsExt {
                    private Cache field;
                    public void viaField() { field.put("k"); }
                    public void viaCtor() { new Cache(); }
                }
                """);

        Map<String, TreeSet<String>> calls = callsBySource(run());

        assertThat(calls).doesNotContainKeys("java.method:c.ImportsExt#viaField()", "java.method:c.ImportsExt#viaCtor()");
    }

    @Test
    void us1_aReceiverTypedByAnUnindexedImportIsReportedExternal() throws IOException {
        // Pre-impl r1 / plan R5: the import decides the name, so the receiver is an external dependency,
        // not a project-local gap, and the project homonym a.Cache never takes the call.
        cache("a");
        source("c", "ImportsExtReceivers", """
                package c;
                import ext.Cache;
                public class ImportsExtReceivers {
                    private Cache field;
                    public void viaField() { field.put("k"); }
                    public void viaCast(Object o) { ((Cache) o).put("k"); }
                    public void viaStatic() { Cache.flush(); }
                }
                """);

        Map<String, TreeSet<String>> calls = callsBySource(run());

        assertThat(calls).doesNotContainKeys("java.method:c.ImportsExtReceivers#viaField()",
                "java.method:c.ImportsExtReceivers#viaCast(Object)", "java.method:c.ImportsExtReceivers#viaStatic()");
        assertThat(diagnosticCodesFor("c/ImportsExtReceivers.java"))
                .doesNotContain(JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED)
                .contains(JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET);
    }

    @Test
    void us1_importShadowsPackageWhichShadowsOnDemandImports() throws IOException {
        cache("a");
        cache("b");
        source("a", "SamePkgImportsB", """
                package a;
                import b.Cache;
                public class SamePkgImportsB { public void m() { new Cache(); } }
                """);
        source("a", "SamePkgWildcardB", """
                package a;
                import b.*;
                public class SamePkgWildcardB { public void m() { new Cache(); } }
                """);
        source("c", "OneWildcard", """
                package c;
                import a.*;
                public class OneWildcard { public void m() { new Cache(); } }
                """);
        source("c", "TwoWildcards", """
                package c;
                import a.*;
                import b.*;
                public class TwoWildcards { public void m() { new Cache(); } }
                """);

        Map<String, TreeSet<String>> calls = callsBySource(run());

        assertThat(calls).containsEntry("java.method:a.SamePkgImportsB#m()", set(B_NEW));
        assertThat(calls).containsEntry("java.method:a.SamePkgWildcardB#m()", set(A_NEW));
        assertThat(calls).containsEntry("java.method:c.OneWildcard#m()", set(A_NEW));
        // US1-5, unchanged: two on-demand matches stay ambiguous (killed by "a later tier breaks the tie").
        assertThat(calls).doesNotContainKey("java.method:c.TwoWildcards#m()");
        assertThat(diagnosticCodesFor("c/TwoWildcards.java"))
                .contains(JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE);
    }

    @Test
    void us1_noScopeMatchStillUsesTheUniqueProjectType() throws IOException {
        // US1-6, unchanged (killed by dropping tier 5).
        cache("a");
        source("c", "NoImport", """
                package c;
                public class NoImport { public void m() { new Cache(); } }
                """);

        assertThat(callsBySource(run())).containsEntry("java.method:c.NoImport#m()", set(A_NEW));
    }

    @Test
    void us2_memberTypesOfEnclosingTypesOutrankImports() throws IOException {
        cache("b");
        source("a", "Outer", """
                package a;
                import b.Cache;
                public class Outer {
                    static class Cache {
                        public Cache() { }
                        public void put(String key) { }
                    }
                    public void m() { new Cache(); }
                    static class Inner {
                        public void n() { new Cache(); }
                    }
                    static class Deep {
                        static class Cache {
                            public Cache() { }
                        }
                        public void d() { new Cache(); }
                    }
                }
                """);
        source("a", "Other", """
                package a;
                import b.Cache;
                public class Other { public void o() { new Cache(); } }
                """);

        Map<String, TreeSet<String>> calls = callsBySource(run());

        String outerNew = "java.constructor:a.Outer.Cache#<init>()|INFERRED|exact-member";
        assertThat(calls).containsEntry("java.method:a.Outer#m()", set(outerNew));
        assertThat(calls).containsEntry("java.method:a.Outer.Inner#n()", set(outerNew));
        assertThat(calls).containsEntry("java.method:a.Outer.Deep#d()",
                set("java.constructor:a.Outer.Deep.Cache#<init>()|INFERRED|exact-member"));
        assertThat(calls).containsEntry("java.method:a.Other#o()", set(B_NEW));
    }

    @Test
    void fr008_twoExtractionsOfTheSameTreeAreIdentical() throws IOException {
        cache("a");
        cache("b");
        source("c", "TwoWildcards", """
                package c;
                import a.*;
                import b.*;
                public class TwoWildcards { public void m() { new Cache(); } }
                """);
        source("c", "ImportsA", """
                package c;
                import a.Cache;
                public class ImportsA { public void m() { new Cache().put("k"); } }
                """);

        List<Link> first = run();
        List<String> firstDiagnostics = context.diagnostics().stream().map(Diagnostic::toString).toList();
        List<Link> second = run();
        List<String> secondDiagnostics = context.diagnostics().stream().map(Diagnostic::toString).toList();

        assertThat(second).isEqualTo(first);
        assertThat(secondDiagnostics).isEqualTo(firstDiagnostics);
    }
}
