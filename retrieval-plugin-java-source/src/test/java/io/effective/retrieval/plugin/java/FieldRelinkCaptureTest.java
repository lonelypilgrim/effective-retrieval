package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 469 (FR-001…FR-004, FR-009, TQ-003): the resolution keys a caller file records when its calls
 * are typed through a field another type declares. Each test runs the real artifact and link extractors
 * and reads the per-file key set the bounded re-link stores.
 */
class FieldRelinkCaptureTest {

    @TempDir
    Path project;

    private Map<String, Artifact> artifacts;

    private void source(String rel, String body) throws IOException {
        JavaCallLinkTestFixtures.write(project, "src/main/java/" + rel, body);
    }

    /** The resolution keys recorded for {@code rel}, after one full link extraction. */
    private Set<String> keysOf(String rel) {
        ProjectProfile profile = JavaCallLinkTestFixtures.profile(project, Map.of("java", List.of("src/main/java")));
        JavaSourceExtractionResult extraction = JavaCallLinkTestFixtures.artifacts(project, profile);
        artifacts = new LinkedHashMap<>();
        extraction.artifacts().forEach(a -> artifacts.put(a.id(), a));
        LinkContext context = JavaCallLinkTestFixtures.linkContext(profile, extraction.artifacts());
        new JavaCallLinkExtractor().extract(context);
        return context.consultedResolutionKeysByFile().getOrDefault("src/main/java/" + rel, Set.of());
    }

    /** Only the 469 key families, so assertions can be exact. */
    private static TreeSet<String> fieldKeys(Set<String> keys) {
        TreeSet<String> out = new TreeSet<>();
        keys.stream().filter(k -> k.startsWith("field:") || k.startsWith("fvis:")).forEach(out::add);
        return out;
    }

    private void hierarchy() throws IOException {
        source("a/Alpha.java", "package a;\npublic class Alpha { public void ping() { } }\n");
        source("a/Base.java", """
                package a;
                public class Base {
                    protected Alpha target;
                    private Alpha hidden;
                }
                """);
        source("a/Mid.java", "package a;\npublic class Mid extends Base { }\n");
    }

    @Test
    void anInheritedNameRecordsPresenceOnEveryWalkedTypeAndVisibilityAndKindWhereDeclared() throws IOException {
        hierarchy();
        source("b/Sub.java", """
                package b;
                public class Sub extends a.Mid {
                    public void run() { target.ping(); }
                }
                """);

        Set<String> keys = keysOf("b/Sub.java");

        assertThat(fieldKeys(keys)).containsExactly(
                "field:a.Base#target", "field:a.Mid#target", "fvis:a.Base#target=protected");
        assertThat(keys).contains(
                JavaResolutionKeys.kind(artifacts.get("java.class:a.Base")),
                JavaResolutionKeys.supertypes(artifacts.get("java.class:b.Sub")),
                JavaResolutionKeys.supertypes(artifacts.get("java.class:a.Mid")),
                JavaResolutionKeys.supertypes(artifacts.get("java.class:a.Base")));
        assertThat(keys).containsAll(JavaResolutionKeys.supertypeNameProbes(artifacts.get("java.class:a.Mid")));
    }

    /** A name no walked type declares is a miss on each of them; an invisible field still records its key. */
    @Test
    void aMissAndAnInvisibleFieldAreRecordedLikeAHit() throws IOException {
        hierarchy();
        source("b/Sub.java", """
                package b;
                public class Sub extends a.Mid {
                    public void run() { missing.ping(); hidden.ping(); }
                }
                """);

        assertThat(fieldKeys(keysOf("b/Sub.java"))).containsExactly(
                "field:a.Base#hidden", "field:a.Base#missing", "field:a.Mid#hidden", "field:a.Mid#missing",
                "fvis:a.Base#hidden=private");
    }

    /**
     * Own fields, parameters and locals (an untyped {@code var} included) shadow every inherited field, and
     * they live in the caller's own file, so a lookup of them records no field key (plan R3).
     */
    @Test
    void aDeclaredNameRecordsNoFieldKey() throws IOException {
        hierarchy();
        source("b/Sub.java", """
                package b;
                import a.Alpha;
                public class Sub extends a.Mid {
                    private Alpha target;
                    public void run(Alpha param) {
                        target.ping();
                        param.ping();
                        Alpha local = new Alpha();
                        local.ping();
                        var untyped = make();
                        untyped.ping();
                    }
                }
                """);

        assertThat(fieldKeys(keysOf("b/Sub.java"))).isEmpty();
    }

    /**
     * Plan R3/R4 on the class itself: a declared name records nothing; the first inherited or absent lookup
     * records the walk keys once, and every lookup records its own probes. (End to end, feature 468's
     * member-type walk also records {@code supers:} whenever a type name resolves in the subclass, so the
     * walk-key deferral can only be observed here.)
     */
    @Test
    void walkKeysAreRecordedOnceOnTheFirstInheritedLookupAndNeverForADeclaredName() throws IOException {
        hierarchy();
        keysOf("a/Mid.java");
        JavaCallProjectIndex index = JavaCallProjectIndex.from(List.copyOf(artifacts.values()));
        JavaVisibleVariables variables = new JavaVisibleVariables(index);
        Artifact mid = artifacts.get("java.class:a.Mid");
        variables.walkedSupertypesOf(mid);
        variables.walked("a.Base");
        variables.seedInherited("target", "a.Alpha");
        variables.putDeclared("local", "a.Alpha");
        variables.removeDeclared("untyped");

        List<String> declaredKeys = new java.util.ArrayList<>();
        assertThat(variables.lookup("local", declaredKeys::add)).contains("a.Alpha");
        assertThat(variables.lookup("untyped", declaredKeys::add)).isEmpty();
        assertThat(declaredKeys).isEmpty();

        List<String> first = new java.util.ArrayList<>();
        assertThat(variables.lookup("target", first::add)).contains("a.Alpha");
        List<String> expectedFirst = new java.util.ArrayList<>();
        expectedFirst.add(JavaResolutionKeys.supertypes(mid));
        expectedFirst.addAll(JavaResolutionKeys.supertypeNameProbes(mid));
        expectedFirst.addAll(List.of("field:a.Base#target", "fvis:a.Base#target=protected",
                JavaResolutionKeys.kind(artifacts.get("java.class:a.Base"))));
        assertThat(first).containsExactlyElementsOf(expectedFirst);

        List<String> second = new java.util.ArrayList<>();
        assertThat(variables.lookup("missing", second::add)).isEmpty();
        assertThat(second).containsExactly("field:a.Base#missing");
    }

    /** The field-access walk records the scope type itself, then each supertype it reaches. */
    @Test
    void anAccessedFieldRecordsTheScopeTypeAndTheSupertypesUpToTheHit() throws IOException {
        hierarchy();
        source("c/Caller.java", """
                package c;
                import a.Mid;
                public class Caller {
                    private final Mid mid = new Mid();
                    public void run() { mid.target.ping(); }
                }
                """);

        Set<String> keys = keysOf("c/Caller.java");

        assertThat(fieldKeys(keys)).containsExactly(
                "field:a.Base#target", "field:a.Mid#target", "fvis:a.Base#target=protected");
        assertThat(keys).contains(
                JavaResolutionKeys.supertypes(artifacts.get("java.class:a.Mid")),
                JavaResolutionKeys.kind(artifacts.get("java.class:a.Base")));
        assertThat(keys).containsAll(JavaResolutionKeys.supertypeNameProbes(artifacts.get("java.class:a.Mid")));
    }

    @Test
    void anInterfaceFieldRecordsTheInterfaceKind() throws IOException {
        source("a/Alpha.java", "package a;\npublic class Alpha { public void ping() { } }\n");
        source("a/Consts.java", "package a;\npublic interface Consts { Alpha target = new Alpha(); }\n");
        source("b/Sub.java", """
                package b;
                public class Sub implements a.Consts {
                    public void run() { target.ping(); }
                }
                """);

        Set<String> keys = keysOf("b/Sub.java");

        assertThat(keys).contains(JavaResolutionKeys.kind(artifacts.get("java.interface:a.Consts")));
        assertThat(fieldKeys(keys)).containsExactly("field:a.Consts#target",
                JavaResolutionKeys.fieldVisibility(artifacts.get("java.field:a.Consts#target")));
    }

    @Test
    void twoRunsOfTheSameTreeRecordTheSameKeys() throws IOException {
        hierarchy();
        source("b/Sub.java", """
                package b;
                public class Sub extends a.Mid {
                    public void run() { target.ping(); missing.ping(); this.hidden.ping(); }
                }
                """);

        assertThat(keysOf("b/Sub.java")).isEqualTo(keysOf("b/Sub.java"));
    }
}
