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
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 468 (FR-001 tier 1, final-review r1): a member type inherited from a project supertype is in
 * scope in the subclass body (JLS §8.5, §6.4.1) and shadows single-type imports, the package and
 * on-demand imports. Before 468 the union made such a name ambiguous against a homonym; tiers 2–4 alone
 * would pick the homonym, a wrong link.
 */
class InheritedMemberTypeCallLinkTest {

    @TempDir
    Path project;

    private Map<String, Artifact> artifacts;

    private void source(String rel, String body) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + rel, body);
    }

    private List<Link> run() {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        artifacts = new LinkedHashMap<>();
        extraction.artifacts().forEach(a -> artifacts.put(a.id(), a));
        return new ArrayList<>(new JavaCallLinkExtractor().extract(
                JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts())));
    }

    private static TreeSet<String> callTargets(List<Link> links, String sourceId) {
        TreeSet<String> out = new TreeSet<>();
        links.stream().filter(l -> "calls".equals(l.type()) && l.sourceId().equals(sourceId))
                .forEach(l -> out.add(l.targetId()));
        return out;
    }

    private void base() throws IOException {
        source("a/Base.java", """
                package a;
                public class Base {
                    public static class Entry { public void x() { } }
                }
                """);
    }

    private static final String BASE_X = "java.method:a.Base.Entry#x()";

    @Test
    void anInheritedMemberTypeShadowsASamePackageHomonym() throws IOException {
        base();
        source("a/Entry.java", "package a;\npublic class Entry { public void x() { } }\n");
        source("a/Sub.java", """
                package a;
                public class Sub extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:a.Sub#r(Entry)")).containsExactly(BASE_X);
    }

    @Test
    void anInheritedMemberTypeShadowsAnOnDemandHomonym() throws IOException {
        base();
        source("d/Entry.java", "package d;\npublic class Entry { public void x() { } }\n");
        source("c/Sub.java", """
                package c;
                import a.Base;
                import d.*;
                public class Sub extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:c.Sub#r(Entry)")).containsExactly(BASE_X);
    }

    @Test
    void anInheritedMemberTypeShadowsASingleTypeImportOfAnExternalType() throws IOException {
        base();
        source("c/Sub.java", """
                package c;
                import a.Base;
                import ext.Entry;
                public class Sub extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:c.Sub#r(Entry)")).containsExactly(BASE_X);
    }

    @Test
    void aMemberTypeInheritedThroughAnIntermediateSupertypeIsInScope() throws IOException {
        base();
        source("a/Entry.java", "package a;\npublic class Entry { public void x() { } }\n");
        source("m/Mid.java", "package m;\nimport a.Base;\npublic class Mid extends Base { }\n");
        source("a/Sub.java", """
                package a;
                import m.Mid;
                public class Sub extends Mid {
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:a.Sub#r(Entry)")).containsExactly(BASE_X);
    }

    @Test
    void anOwnMemberTypeHidesTheInheritedOne() throws IOException {
        base();
        source("a/Sub.java", """
                package a;
                public class Sub extends Base {
                    public static class Entry { public void x() { } }
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:a.Sub#r(Entry)")).containsExactly("java.method:a.Sub.Entry#x()");
    }

    @Test
    void theSameNameInheritedFromTwoInterfacesIsAmbiguous() throws IOException {
        source("a/Left.java", "package a;\npublic interface Left { class Entry { public void x() { } } }\n");
        source("a/Right.java", "package a;\npublic interface Right { class Entry { public void x() { } } }\n");
        source("a/Entry.java", "package a;\npublic class Entry { public void x() { } }\n");
        source("a/Both.java", """
                package a;
                public class Both implements Left, Right {
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:a.Both#r(Entry)")).isEmpty();
    }

    @Test
    void anInnerTypesInheritedMemberBeatsAnOuterTypesOwnMember() throws IOException {
        base();
        source("a/Outer.java", """
                package a;
                public class Outer {
                    public static class Entry { public void x() { } }
                    public static class Inner extends Base {
                        public void r(Entry e) { e.x(); }
                    }
                }
                """);

        assertThat(callTargets(run(), "java.method:a.Outer.Inner#r(Entry)")).containsExactly(BASE_X);
    }

    @Test
    void aMemberInheritedByAnOuterTypeIsInScopeInItsNestedType() throws IOException {
        base();
        source("a/Entry.java", "package a;\npublic class Entry { public void x() { } }\n");
        source("a/Outer.java", """
                package a;
                public class Outer extends Base {
                    public static class Inner {
                        public void r(Entry e) { e.x(); }
                    }
                }
                """);

        assertThat(callTargets(run(), "java.method:a.Outer.Inner#r(Entry)")).containsExactly(BASE_X);
    }

    @Test
    void aMemoizedWalkReplaysItsKeysOnEveryRead() throws IOException {
        base();
        source("a/Sub.java", """
                package a;
                public class Sub extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);
        run();
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.copyOf(artifacts.values())));
        JavaCallResolver.FileContext scope = new JavaCallResolver.FileContext("a", Map.of(), List.of())
                .withEnclosingType("a.Sub");
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();

        assertThat(resolver.resolveType("Entry", scope, first::add)).containsExactly("a.Base.Entry");
        assertThat(resolver.resolveType("Entry", scope, second::add)).containsExactly("a.Base.Entry");

        assertThat(second).containsExactlyInAnyOrderElementsOf(first)
                .contains(JavaResolutionKeys.supertypes(artifacts.get("java.class:a.Sub")),
                        JavaResolutionKeys.visibility(artifacts.get("java.class:a.Base.Entry")),
                        JavaResolutionKeys.kind(artifacts.get("java.class:a.Base")));
    }

    @Test
    void theWalkRecordsTheDeclaringTypesKindTheDeriveSideMints() throws IOException {
        base();
        source("a/Sub.java", """
                package a;
                public class Sub extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);
        run();
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.copyOf(artifacts.values())));
        JavaCallResolver.FileContext scope = new JavaCallResolver.FileContext("a", Map.of(), List.of())
                .withEnclosingType("a.Sub");
        List<String> keys = new ArrayList<>();
        resolver.resolveType("Entry", scope, keys::add);

        Artifact base = artifacts.get("java.class:a.Base");
        assertThat(JavaResolutionKeys.kind(base)).isEqualTo("tkind:a.Base=java.class");
        assertThat(keys).contains(JavaResolutionKeys.kind(base));
        assertThat(JavaResolutionKeys.keysAffectedBy(base)).contains(JavaResolutionKeys.kind(base));
    }

    @Test
    void aPrivateMemberTypeIsNotInherited() throws IOException {
        source("a/Base.java", """
                package a;
                public class Base {
                    private static class Entry { public void x() { } }
                }
                """);
        source("a/Entry.java", "package a;\npublic class Entry { public void x() { } }\n");
        source("a/Sub.java", """
                package a;
                public class Sub extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:a.Sub#r(Entry)")).containsExactly("java.method:a.Entry#x()");
    }

    @Test
    void aPackagePrivateMemberTypeIsInheritedOnlyInsideItsPackage() throws IOException {
        source("a/Base.java", """
                package a;
                public class Base {
                    static class Entry { public void x() { } }
                }
                """);
        source("a/Entry.java", "package a;\npublic class Entry { public void x() { } }\n");
        source("c/Entry.java", "package c;\npublic class Entry { public void x() { } }\n");
        source("a/Near.java", """
                package a;
                public class Near extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);
        source("c/Far.java", """
                package c;
                import a.Base;
                public class Far extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);

        List<Link> links = run();
        assertThat(callTargets(links, "java.method:a.Near#r(Entry)")).containsExactly(BASE_X);
        assertThat(callTargets(links, "java.method:c.Far#r(Entry)")).containsExactly("java.method:c.Entry#x()");
    }

    @Test
    void anInterfaceMemberTypeIsInheritedAcrossPackages() throws IOException {
        source("a/Api.java", "package a;\npublic interface Api { class Entry { public void x() { } } }\n");
        source("c/Entry.java", "package c;\npublic class Entry { public void x() { } }\n");
        source("c/Impl.java", """
                package c;
                import a.Api;
                public class Impl implements Api {
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:c.Impl#r(Entry)")).containsExactly("java.method:a.Api.Entry#x()");
    }

    @Test
    void aSupertypeDeclaringTheNameHidesDeeperOnesEvenWhenItsOwnIsPrivate() throws IOException {
        base();
        source("a/Mid.java", """
                package a;
                public class Mid extends Base {
                    private static class Entry { public void x() { } }
                }
                """);
        source("a/Entry.java", "package a;\npublic class Entry { public void x() { } }\n");
        source("a/Sub.java", """
                package a;
                public class Sub extends Mid {
                    public void r(Entry e) { e.x(); }
                }
                """);

        assertThat(callTargets(run(), "java.method:a.Sub#r(Entry)")).containsExactly("java.method:a.Entry#x()");
    }

    @Test
    void theWalkRecordsTheMemberTypeVisibilityKeyTheDeriveSideMints() throws IOException {
        base();
        source("a/Sub.java", """
                package a;
                public class Sub extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);
        run();
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.copyOf(artifacts.values())));
        JavaCallResolver.FileContext scope = new JavaCallResolver.FileContext("a", Map.of(), List.of())
                .withEnclosingType("a.Sub");
        List<String> keys = new ArrayList<>();

        assertThat(resolver.resolveType("Entry", scope, keys::add)).containsExactly("a.Base.Entry");

        Artifact entry = artifacts.get("java.class:a.Base.Entry");
        assertThat(JavaResolutionKeys.visibility(entry)).isEqualTo("tvis:a.Base.Entry=public");
        assertThat(keys).contains(JavaResolutionKeys.visibility(entry));
        assertThat(JavaResolutionKeys.keysAffectedBy(entry)).contains(JavaResolutionKeys.visibility(entry));
    }

    @Test
    void theWalkRecordsTheSupertypeKeysTheDeriveSideMints() throws IOException {
        base();
        source("a/Entry.java", "package a;\npublic class Entry { public void x() { } }\n");
        source("a/Sub.java", """
                package a;
                public class Sub extends Base {
                    public void r(Entry e) { e.x(); }
                }
                """);
        run();
        JavaCallResolver resolver = new JavaCallResolver(JavaCallProjectIndex.from(List.copyOf(artifacts.values())));
        JavaCallResolver.FileContext scope = new JavaCallResolver.FileContext("a", Map.of(), List.of())
                .withEnclosingType("a.Sub");
        List<String> keys = new ArrayList<>();

        assertThat(resolver.resolveType("Entry", scope, keys::add)).containsExactly("a.Base.Entry");

        Artifact sub = artifacts.get("java.class:a.Sub");
        assertThat(keys).contains(JavaResolutionKeys.supertypes(sub), JavaResolutionKeys.type("a.Base.Entry"),
                JavaResolutionKeys.type("Base"), JavaResolutionKeys.simpleName("Base"));
        assertThat(JavaResolutionKeys.keysAffectedBy(sub)).contains(JavaResolutionKeys.supertypes(sub));
        assertThat(JavaResolutionKeys.supertypes(sub))
                .isNotEqualTo(JavaResolutionKeys.supertypes(artifacts.get("java.class:a.Entry")));
    }
}
