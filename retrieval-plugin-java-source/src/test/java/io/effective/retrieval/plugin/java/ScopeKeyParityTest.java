package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 468 (FR-006, plan D3, data-model E1/E3): the declaring-scope context a type artifact yields,
 * and the {@code scope:}/{@code rtype:}/{@code ftype:} keys minted from it. Every key is minted from a
 * real extracted artifact, so the test pins the format the build actually stores.
 */
class ScopeKeyParityTest {

    @TempDir
    Path project;

    private Map<String, Artifact> extract(String relativePath, String source) throws IOException {
        JavaCallLinkTestFixtures.write(project, relativePath, source);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        Map<String, Artifact> byId = new LinkedHashMap<>();
        JavaCallLinkTestFixtures.artifacts(project, profile).artifacts().forEach(a -> byId.put(a.id(), a));
        return byId;
    }

    private static final String HOLDER = """
            package a.holder;
            import a.cache.Cache;
            import java.util.Map;
            import static java.util.Objects.requireNonNull;
            import a.util.*;
            import static a.consts.Names.*;
            public class Holder {
                private Map<String, Cache> byName;
                public Cache get() { return null; }
                public Map<String, Cache> all(int limit) { return byName; }
                static class Nested { }
            }
            """;

    @Test
    void declaringTypeContextKeepsNormalAndNonStaticWildcardImportsOnly() throws IOException {
        Map<String, Artifact> artifacts = extract("src/main/java/a/holder/Holder.java", HOLDER);

        JavaCallResolver.FileContext holder = JavaCallResolver.FileContext
                .ofDeclaringType(artifacts.get("java.class:a.holder.Holder")).orElseThrow();

        assertThat(holder.packageName()).isEqualTo("a.holder");
        assertThat(holder.importsBySimpleName())
                .containsExactlyInAnyOrderEntriesOf(Map.of("Cache", "a.cache.Cache", "Map", "java.util.Map"));
        assertThat(holder.wildcardImports()).containsExactly("a.util");
        assertThat(holder.enclosingType()).isEqualTo("a.holder.Holder");
    }

    @Test
    void aNestedTypeCarriesItsFilesImportsAndItsOwnName() throws IOException {
        Map<String, Artifact> artifacts = extract("src/main/java/a/holder/Holder.java", HOLDER);

        JavaCallResolver.FileContext nested = JavaCallResolver.FileContext
                .ofDeclaringType(artifacts.get("java.class:a.holder.Holder.Nested")).orElseThrow();

        assertThat(nested.enclosingType()).isEqualTo("a.holder.Holder.Nested");
        assertThat(nested.importsBySimpleName()).containsEntry("Cache", "a.cache.Cache");
    }

    /**
     * SC-006: the declaring scope is built once per type per run (the inherited-field seed asks for it per
     * caller file), but every read still records its key, or a second caller of the same type would miss
     * the {@code scope:} key and a bounded re-link would skip it.
     */
    @Test
    void declaringScopeIsBuiltOnceButRecordedOnEveryRead() throws IOException {
        Map<String, Artifact> artifacts = extract("src/main/java/a/holder/Holder.java", HOLDER);
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.copyOf(artifacts.values())));
        JavaCallResolver.FileContext caller = new JavaCallResolver.FileContext("c", Map.of(), List.of());
        List<String> first = new java.util.ArrayList<>();
        List<String> second = new java.util.ArrayList<>();

        JavaCallResolver.FileContext once = resolver.declaringScope("a.holder.Holder", caller, first::add);
        JavaCallResolver.FileContext again = resolver.declaringScope("a.holder.Holder", caller, second::add);

        String key = JavaResolutionKeys.scope(artifacts.get("java.class:a.holder.Holder")).orElseThrow();
        assertThat(again).isSameAs(once);
        assertThat(once.packageName()).isEqualTo("a.holder");
        assertThat(first).containsExactly(key);
        assertThat(second).containsExactly(key);
        List<String> missing = new java.util.ArrayList<>();
        assertThat(resolver.declaringScope("x.Missing", caller, missing::add)).isSameAs(caller);
        JavaCallResolver.FileContext other = new JavaCallResolver.FileContext("d", Map.of(), List.of());
        assertThat(resolver.declaringScope("x.Missing", other, missing::add)).isSameAs(other);
        assertThat(missing).isEmpty();
    }

    @Test
    void aTypeWithNeitherPackageNorImportsYieldsNoContext() {
        Artifact bare = JavaCallLinkTestFixtures.artifact("java.class:Bare", "java.class", "Bare", "Bare", Map.of());

        assertThat(JavaCallResolver.FileContext.ofDeclaringType(bare)).isEmpty();
        assertThat(JavaCallResolver.FileContext.ofDeclaringType(null)).isEmpty();
        assertThat(JavaResolutionKeys.scope(bare)).isEmpty();
    }

    @Test
    void scopeDigestIgnoresImportOrderAndTracksEveryScopeChange() {
        JavaCallResolver.FileContext base = context("a.holder", List.of("a.cache.Cache", "java.util.Map"),
                List.of("a.util", "b.util"));
        String key = JavaResolutionKeys.scope(base);

        assertThat(key).matches("scope:a\\.holder\\.Holder=[0-9a-f]{16}");
        assertThat(JavaResolutionKeys.scope(context("a.holder", List.of("java.util.Map", "a.cache.Cache"),
                List.of("b.util", "a.util")))).isEqualTo(key);
        assertThat(JavaResolutionKeys.scope(context("a.other", List.of("a.cache.Cache", "java.util.Map"),
                List.of("a.util", "b.util")))).as("package").isNotEqualTo(key);
        assertThat(JavaResolutionKeys.scope(context("a.holder", List.of("b.cache.Cache", "java.util.Map"),
                List.of("a.util", "b.util")))).as("single-type import").isNotEqualTo(key);
        assertThat(JavaResolutionKeys.scope(context("a.holder", List.of("a.cache.Cache", "java.util.Map"),
                List.of("a.util")))).as("on-demand import").isNotEqualTo(key);
        // `import z.X;` and `import z.X.*;` are different scopes even though both lists, sorted and
        // joined, read the same text.
        assertThat(JavaResolutionKeys.scope(context("a.holder", List.of("a.Cache", "z.X"), List.of("zz"))))
                .as("list boundary").isNotEqualTo(JavaResolutionKeys.scope(
                        context("a.holder", List.of("a.Cache"), List.of("z.X", "zz"))));
    }

    @Test
    void aStaticImportEditDoesNotChangeTheScopeKey() throws IOException {
        String before = JavaResolutionKeys.scope(
                extract("src/main/java/a/holder/Holder.java", HOLDER).get("java.class:a.holder.Holder")).orElseThrow();
        String after = JavaResolutionKeys.scope(extract("src/main/java/a/holder/Holder.java",
                HOLDER.replace("import static a.consts.Names.*;\n", "")
                        .replace("import static java.util.Objects.requireNonNull;\n", ""))
                .get("java.class:a.holder.Holder")).orElseThrow();

        assertThat(after).isEqualTo(before);
    }

    @Test
    void returnAndFieldTypeKeysEraseGenericArguments() throws IOException {
        Map<String, Artifact> artifacts = extract("src/main/java/a/holder/Holder.java", HOLDER);

        assertThat(JavaResolutionKeys.returnType(artifacts.get("java.method:a.holder.Holder#get()")))
                .contains("rtype:a.holder.Holder#get#0=Cache");
        assertThat(JavaResolutionKeys.returnType(artifacts.get("java.method:a.holder.Holder#all(int)")))
                .contains("rtype:a.holder.Holder#all#1=Map");
        assertThat(JavaResolutionKeys.fieldType(artifacts.get("java.field:a.holder.Holder#byName")))
                .contains("ftype:a.holder.Holder#byName=Map");
        assertThat(JavaResolutionKeys.returnType(artifacts.get("java.class:a.holder.Holder"))).isEmpty();
        assertThat(JavaResolutionKeys.fieldType(artifacts.get("java.class:a.holder.Holder"))).isEmpty();
    }

    /**
     * FR-006 parity: the keys a caller records for a declaring-scope resolution byte-match the keys the
     * deriver mints for the artifacts it read, through the real extractor. Covers all three families on
     * the US3 shapes (chained return type, inherited field, accessed field) and the legacy-key superset
     * for the US1 fixture.
     */
    @Test
    void capturedDeclaringScopeKeysEqualTheDerivedKeysOfTheArtifactsRead() throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/cache/Cache.java",
                "package a.cache;\npublic class Cache { public void remove(String k) { } }\n");
        JavaCallLinkTestFixtures.write(project, "src/main/java/b/Cache.java",
                "package b;\npublic class Cache { public void remove(String k) { } }\n");
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Delegator.java", """
                package a;
                import a.cache.Cache;
                public class Delegator {
                    public Cache getCache() { return null; }
                    public java.util.Map<String, Cache> byName;
                }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Base.java", """
                package a;
                import a.cache.*;
                public class Base { protected Cache inherited; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/a/Holder.java", """
                package a;
                import a.cache.Cache;
                public class Holder { public Cache<String> cache; }
                """);
        JavaCallLinkTestFixtures.write(project, "src/main/java/c/User.java", """
                package c;
                import a.Delegator;
                import a.Holder;
                import b.Cache;
                public class User extends a.Base {
                    private Delegator delegator;
                    private Holder holder;
                    public void chain() { delegator.getCache().remove("k"); }
                    public void field() { inherited.remove("k"); }
                    public void access() { holder.cache.remove("k"); }
                    public void own(Cache mine) { mine.remove("k"); }
                }
                """);
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        List<Artifact> artifacts = JavaCallLinkTestFixtures.artifacts(project, profile).artifacts();
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, artifacts);
        new JavaCallLinkExtractor().extract(context);
        Map<String, Artifact> byId = new LinkedHashMap<>();
        artifacts.forEach(a -> byId.put(a.id(), a));

        Set<String> captured = context.consultedResolutionKeysByFile().entrySet().stream()
                .filter(e -> e.getKey().endsWith("c/User.java")).findFirst().orElseThrow().getValue();
        Set<String> derived = new TreeSet<>();
        for (String id : List.of("java.class:a.Delegator", "java.method:a.Delegator#getCache()",
                "java.class:a.Base", "java.field:a.Base#inherited", "java.class:a.Holder", "java.field:a.Holder#cache")) {
            derived.addAll(JavaResolutionKeys.keysAffectedBy(byId.get(id)));
        }
        List<String> familyKeys = derived.stream()
                .filter(k -> k.startsWith("scope:") || k.startsWith("rtype:") || k.startsWith("ftype:")).toList();

        assertThat(familyKeys).as("one key per family per artifact read").hasSize(6)
                .contains("rtype:a.Delegator#getCache#0=Cache", "ftype:a.Base#inherited=Cache",
                        "ftype:a.Holder#cache=Cache");
        assertThat(captured).as("captured ⊇ derived for scope/rtype/ftype").containsAll(familyKeys);
        // The declaring types' files are read; the caller's own `Cache` parameter is resolved in its own
        // scope, so b.Cache contributes no scope key (it declares no member the caller typed through).
        assertThat(captured).noneMatch(k -> k.startsWith("scope:b.Cache="));
        // FR-005: the legacy probes for the caller's own simple name are still recorded.
        assertThat(captured).contains("type:b.Cache", "type:c.Cache", "simpleName:Cache");
    }

    private static JavaCallResolver.FileContext context(String pkg, List<String> imports, List<String> wildcards) {
        Map<String, String> bySimpleName = new LinkedHashMap<>();
        imports.forEach(fqn -> bySimpleName.put(JavaCallProjectIndex.simpleName(fqn), fqn));
        return new JavaCallResolver.FileContext(pkg, bySimpleName, wildcards).withEnclosingType("a.holder.Holder");
    }
}
