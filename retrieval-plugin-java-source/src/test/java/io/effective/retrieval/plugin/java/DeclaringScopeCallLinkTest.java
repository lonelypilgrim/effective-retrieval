package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 468 (TQ-002, US3, FR-003): a type written in another file — a method's declared return type
 * or a field's declared type — resolves in the scope of the file that declares it, not the caller's.
 * Every fixture has two project {@code Cache} types, so the caller's scope alone is ambiguous or wrong.
 */
class DeclaringScopeCallLinkTest {

    @TempDir
    Path project;

    private static final String A_REMOVE = "java.method:a.cache.Cache#remove(String)";
    private static final String B_REMOVE = "java.method:b.Cache#remove(String)";

    private void caches() throws IOException {
        source("a/cache/Cache.java", "package a.cache;\npublic class Cache { public void remove(String key) { } }\n");
        source("b/Cache.java", "package b;\npublic class Cache { public void remove(String key) { } }\n");
    }

    private void source(String relativePath, String body) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + relativePath, body);
    }

    private List<Link> run() {
        return run(UnaryOperator.identity());
    }

    /** Extract, letting the caller rewrite the artifact list first (US3-5: an unreadable declaring scope). */
    private List<Link> run(UnaryOperator<List<Artifact>> rewrite) {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        List<Artifact> artifacts = rewrite.apply(JavaCallLinkTestFixtures.artifacts(project, profile).artifacts());
        return new ArrayList<>(new JavaCallLinkExtractor().extract(JavaCallLinkTestFixtures.linkContext(profile, artifacts)));
    }

    /** source method id → sorted `calls` target ids. */
    private static Map<String, TreeSet<String>> callTargets(List<Link> links) {
        Map<String, TreeSet<String>> out = new TreeMap<>();
        links.stream().filter(link -> "calls".equals(link.type())).forEach(link ->
                out.computeIfAbsent(link.sourceId(), ignored -> new TreeSet<>()).add(link.targetId()));
        return out;
    }

    private static TreeSet<String> set(String... values) {
        return new TreeSet<>(List.of(values));
    }

    private void delegator() throws IOException {
        source("a/Delegator.java", """
                package a;
                import a.cache.Cache;
                public class Delegator { public Cache getCache() { return null; } }
                """);
    }

    @Test
    void us3_1and2_aChainedReturnTypeResolvesInTheDeclaringFileWhateverTheCallerImports() throws IOException {
        caches();
        delegator();
        source("c/NoImport.java", """
                package c;
                import a.Delegator;
                public class NoImport {
                    private Delegator delegator;
                    public void m() { delegator.getCache().remove("k"); }
                }
                """);
        source("c/RivalImport.java", """
                package c;
                import a.Delegator;
                import b.Cache;
                public class RivalImport {
                    private Delegator delegator;
                    public void m() { delegator.getCache().remove("k"); }
                    public void own(Cache mine) { mine.remove("k"); }
                }
                """);

        Map<String, TreeSet<String>> calls = callTargets(run());

        assertThat(calls).containsEntry("java.method:c.NoImport#m()",
                set("java.method:a.Delegator#getCache()", A_REMOVE));
        assertThat(calls).containsEntry("java.method:c.RivalImport#m()",
                set("java.method:a.Delegator#getCache()", A_REMOVE));
        // The caller's own `Cache` still means its own import.
        assertThat(calls).containsEntry("java.method:c.RivalImport#own(Cache)", set(B_REMOVE));
    }

    @Test
    void us3_aNestedDeclaringTypeUsesItsFilesImportsAndItsOwnMemberTypes() throws IOException {
        caches();
        source("a/Outer.java", """
                package a;
                import a.cache.Cache;
                public class Outer {
                    public static class Registry {
                        public Cache getCache() { return null; }
                        public Local local() { return null; }
                        public static class Local { public void remove(String key) { } }
                    }
                }
                """);
        source("c/User.java", """
                package c;
                import a.Outer.Registry;
                import b.Cache;
                public class User {
                    private Registry registry;
                    public void m() { registry.getCache().remove("k"); }
                    public void n() { registry.local().remove("k"); }
                }
                """);

        Map<String, TreeSet<String>> calls = callTargets(run());

        assertThat(calls.get("java.method:c.User#m()")).contains(A_REMOVE).doesNotContain(B_REMOVE);
        assertThat(calls.get("java.method:c.User#n()")).contains("java.method:a.Outer.Registry.Local#remove(String)");
    }

    @Test
    void us3_3_anInheritedFieldResolvesInTheSuperclassFile() throws IOException {
        caches();
        source("a/Base.java", """
                package a;
                import a.cache.Cache;
                public class Base { protected Cache cache; }
                """);
        source("c/Sub.java", """
                package c;
                public class Sub extends a.Base {
                    public void m() { cache.remove("k"); }
                    public void viaThis() { this.cache.remove("k"); }
                }
                """);

        Map<String, TreeSet<String>> calls = callTargets(run());

        assertThat(calls).containsEntry("java.method:c.Sub#m()", set(A_REMOVE));
        assertThat(calls).containsEntry("java.method:c.Sub#viaThis()", set(A_REMOVE));
    }

    @Test
    void us3_4_anAccessedFieldResolvesInTheHoldersFile() throws IOException {
        caches();
        source("a/Holder.java", """
                package a;
                import a.cache.Cache;
                public class Holder { public Cache cache; }
                """);
        source("c/User.java", """
                package c;
                import a.Holder;
                import b.Cache;
                public class User {
                    private Holder holder;
                    public void m() { holder.cache.remove("k"); }
                }
                """);

        assertThat(callTargets(run())).containsEntry("java.method:c.User#m()", set(A_REMOVE));
    }

    @Test
    void us3_5_anUnreadableDeclaringScopeFallsBackToTheCallersScope() throws IOException {
        caches();
        delegator();
        source("c/RivalImport.java", """
                package c;
                import a.Delegator;
                import b.Cache;
                public class RivalImport {
                    private Delegator delegator;
                    public void m() { delegator.getCache().remove("k"); }
                }
                """);

        // Strip Delegator's recorded package and imports: its scope cannot be read, so the caller's
        // import of b.Cache decides `Cache`, exactly as before feature 468.
        List<Link> links = run(artifacts -> artifacts.stream()
                .map(a -> "java.class:a.Delegator".equals(a.id()) ? withoutScope(a) : a).toList());

        assertThat(callTargets(links)).containsEntry("java.method:c.RivalImport#m()",
                set("java.method:a.Delegator#getCache()", B_REMOVE));
    }

    private static Artifact withoutScope(Artifact type) {
        Map<String, Object> fields = new LinkedHashMap<>(type.fields());
        fields.remove(JavaArtifactFields.PACKAGE_NAME);
        fields.remove(JavaArtifactFields.IMPORTS);
        return JavaCallLinkTestFixtures.artifact(type.id(), type.kind(), type.name(), type.qualifiedName(), fields);
    }
}
