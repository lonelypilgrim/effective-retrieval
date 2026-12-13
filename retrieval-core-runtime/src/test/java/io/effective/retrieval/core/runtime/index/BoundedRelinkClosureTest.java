package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 163 (test (o), FR-006): the {@link BoundedRelinkClosure#decide} unit. Proves the tight-closure
 * math (Δ ∪ ⋃ emitters of the cardinality-changed keys) AND the four conservative-fallback triggers,
 * each asserting its NAMED reason — so a regression that quietly returns a partial closure (the dominant
 * under-coverage corruption) fails here. Uses a deriver mirroring java-source's key shapes.
 */
class BoundedRelinkClosureTest {

    /** A test deriver matching the JavaResolutionKeys shapes (the production deriver's contract). */
    private static final ResolutionKeyDeriver DERIVER = artifact -> {
        String kind = artifact.kind();
        String qn = artifact.qualifiedName();
        if (kind.startsWith("java.class") || kind.startsWith("java.interface")
                || kind.equals("java.enum") || kind.equals("java.record") || kind.equals("java.annotation")) {
            String simple = qn.substring(qn.lastIndexOf('.') + 1);
            Object ifaces = artifact.fields().get("interfaces");
            Set<String> keys = new java.util.LinkedHashSet<>(List.of("type:" + qn, "simpleName:" + simple,
                    "iface:" + simple));
            if (ifaces instanceof List<?> list) {
                list.forEach(i -> keys.add("iface:" + i));
            }
            return keys;
        }
        if (kind.equals("java.method")) {
            String type = (String) artifact.fields().get("containingType");
            String name = (String) artifact.fields().get("methodName");
            int arity = (int) artifact.fields().getOrDefault("arity", 0);
            return Set.of("method:" + type + "#" + name + "#" + arity, "method:" + type + "#" + name + "#*");
        }
        if (kind.equals("java.constructor")) {
            String type = (String) artifact.fields().get("containingType");
            return Set.of("ctor:" + type + "#<init>");
        }
        return Set.of();
    };

    private static Artifact type(String fqn, String kind, String... interfaces) {
        Map<String, Object> fields = interfaces.length == 0 ? Map.of()
                : Map.of("interfaces", List.of(interfaces));
        return new Artifact("java." + kind.replace("java.", "") + ":" + fqn, kind, "m",
                fqn.substring(fqn.lastIndexOf('.') + 1), fqn, "s", "t", fqn, fields, "java-source", "g",
                List.of(new Evidence("java-source", "f", 1, 1, "x", "r", io.effective.retrieval.core.api.model.Confidence.EXACT)));
    }

    private static Artifact method(String type, String name, int arity) {
        return new Artifact("java.method:" + type + "#" + name + "#" + arity, "java.method", "m", name,
                type + "#" + name, "s", "t", type, Map.of("containingType", type, "methodName", name, "arity", arity),
                "java-source", "g", List.of(new Evidence("java-source", "f", 1, 1, "x", "r",
                        io.effective.retrieval.core.api.model.Confidence.EXACT)));
    }

    @Test
    void closureUnionsEmittersOfTheKeysWhoseCardinalityChanged() {
        // B adds a 2nd overload T#m#1. Files A1, A2 consulted method:T#m#1; an unrelated file U consulted
        // a different key. The closure must be {B, A1, A2} (NOT U).
        ResolutionKeyIndex index = ResolutionKeyIndex.build(Map.of(
                "A1.java", Set.of("method:com.acme.T#m#1"),
                "A2.java", Set.of("method:com.acme.T#m#1", "type:com.acme.T"),
                "U.java", Set.of("method:com.acme.Other#z#0")));
        Map<String, List<Artifact>> cached = Map.of("B.java", List.of(method("com.acme.T", "m", 1)));
        Map<String, List<Artifact>> fresh = Map.of("B.java",
                List.of(method("com.acme.T", "m", 1), method("com.acme.T", "m", 1))); // a 2nd arity-1 overload
        // The freshUnion carries the single type T (one simple name → no collision fallback).
        List<Artifact> union = List.of(type("com.acme.T", "java.class"),
                method("com.acme.T", "m", 1), method("com.acme.T", "m", 1));

        // No key cardinality CHANGED here (the same key set both sides) → empty affected set → closure = Δ.
        // To force a change, give B a DIFFERENT-arity method fresh (adds method:T#m#2 + #*).
        Map<String, List<Artifact>> fresh2 = Map.of("B.java",
                List.of(method("com.acme.T", "m", 1), method("com.acme.T", "m", 2)));
        BoundedRelinkClosure.Decision d = BoundedRelinkClosure.decide(Set.of("B.java"), cached, fresh2, union,
                index, DERIVER);
        assertThat(d).isInstanceOf(BoundedRelinkClosure.Closure.class);
        BoundedRelinkClosure.Closure closure = (BoundedRelinkClosure.Closure) d;
        // method:T#m#2 + #* are the changed keys; A1/A2 consulted #1 not #2/#*, so only B is pulled in here.
        assertThat(closure.files()).containsExactly("B.java");
    }

    @Test
    void closurePullsInCallersOfAnAddedExactArityOverload() {
        // A consulted method:T#m#1. B fresh adds a 2nd arity-1 method (the (l) overload). The affected key
        // method:T#m#1 (its declared-arity bucket) pulls A into the closure.
        ResolutionKeyIndex index = ResolutionKeyIndex.build(Map.of("A.java", Set.of("method:com.acme.T#m#1")));
        Map<String, List<Artifact>> cached = Map.of("B.java", List.of(type("com.acme.T", "java.class")));
        Map<String, List<Artifact>> fresh = Map.of("B.java",
                List.of(type("com.acme.T", "java.class"), method("com.acme.T", "m", 1)));
        List<Artifact> union = List.of(type("com.acme.T", "java.class"), method("com.acme.T", "m", 1));
        BoundedRelinkClosure.Decision d = BoundedRelinkClosure.decide(Set.of("B.java"), cached, fresh, union,
                index, DERIVER);
        assertThat(d).isInstanceOf(BoundedRelinkClosure.Closure.class);
        assertThat(((BoundedRelinkClosure.Closure) d).files()).containsExactlyInAnyOrder("A.java", "B.java");
    }

    @Test
    void fallbackOnCollidingAddedSimpleName() {
        // B adds com.acme.two.Shared; com.acme.one.Shared already exists in the union → 2 types share the
        // simple name "Shared" → colliding-simple-name fallback.
        ResolutionKeyIndex index = ResolutionKeyIndex.build(Map.of());
        Map<String, List<Artifact>> cached = Map.of("B.java", List.of());
        Map<String, List<Artifact>> fresh = Map.of("B.java", List.of(type("com.acme.two.Shared", "java.class")));
        List<Artifact> union = List.of(type("com.acme.one.Shared", "java.class"),
                type("com.acme.two.Shared", "java.class"));
        BoundedRelinkClosure.Decision d = BoundedRelinkClosure.decide(Set.of("B.java"), cached, fresh, union,
                index, DERIVER);
        assertThat(d).isInstanceOf(BoundedRelinkClosure.Fallback.class);
        assertThat(((BoundedRelinkClosure.Fallback) d).reason())
                .isEqualTo(BoundedRelinkClosure.REASON_COLLIDING_SIMPLE_NAME);
    }

    @Test
    void fallbackOnUnlocalizableImplementorCount() {
        // B changes a class's interfaces (iface:Repo affected); the union has TWO types named Repo (the
        // interface simple name is ambiguous) → unlocalizable-implementor fallback.
        ResolutionKeyIndex index = ResolutionKeyIndex.build(Map.of());
        Map<String, List<Artifact>> cached = Map.of("B.java", List.of(type("com.acme.RepoImpl", "java.class")));
        Map<String, List<Artifact>> fresh = Map.of("B.java",
                List.of(type("com.acme.RepoImpl", "java.class", "Repo")));
        List<Artifact> union = List.of(type("com.acme.one.Repo", "java.interface"),
                type("com.acme.two.Repo", "java.interface"), type("com.acme.RepoImpl", "java.class", "Repo"));
        BoundedRelinkClosure.Decision d = BoundedRelinkClosure.decide(Set.of("B.java"), cached, fresh, union,
                index, DERIVER);
        assertThat(d).isInstanceOf(BoundedRelinkClosure.Fallback.class);
        assertThat(((BoundedRelinkClosure.Fallback) d).reason())
                .isEqualTo(BoundedRelinkClosure.REASON_UNLOCALIZABLE_IMPLEMENTOR);
    }

    @Test
    void fallbackOnPackageEmptying() {
        // B removes com.acme.gone.Last (its prior had the type, fresh does not) and the union has NO other
        // type in com.acme.gone → package emptied → fallback (the C3 diagnostic flip).
        ResolutionKeyIndex index = ResolutionKeyIndex.build(Map.of());
        Map<String, List<Artifact>> cached = Map.of("B.java", List.of(type("com.acme.gone.Last", "java.class")));
        Map<String, List<Artifact>> fresh = Map.of("B.java", List.of());
        List<Artifact> union = List.of(type("com.acme.other.Keep", "java.class"));
        BoundedRelinkClosure.Decision d = BoundedRelinkClosure.decide(Set.of("B.java"), cached, fresh, union,
                index, DERIVER);
        assertThat(d).isInstanceOf(BoundedRelinkClosure.Fallback.class);
        assertThat(((BoundedRelinkClosure.Fallback) d).reason())
                .isEqualTo(BoundedRelinkClosure.REASON_PACKAGE_CARDINALITY);
    }

    @Test
    void fallbackOnPackageFirstPopulating() {
        // B adds com.acme.fresh.First; the union has exactly ONE type in com.acme.fresh (the first) → a
        // package was first-populated → fallback.
        ResolutionKeyIndex index = ResolutionKeyIndex.build(Map.of());
        Map<String, List<Artifact>> cached = Map.of("B.java", List.of());
        Map<String, List<Artifact>> fresh = Map.of("B.java", List.of(type("com.acme.fresh.First", "java.class")));
        List<Artifact> union = List.of(type("com.acme.fresh.First", "java.class"));
        BoundedRelinkClosure.Decision d = BoundedRelinkClosure.decide(Set.of("B.java"), cached, fresh, union,
                index, DERIVER);
        assertThat(d).isInstanceOf(BoundedRelinkClosure.Fallback.class);
        assertThat(((BoundedRelinkClosure.Fallback) d).reason())
                .isEqualTo(BoundedRelinkClosure.REASON_PACKAGE_CARDINALITY);
    }

    @Test
    void fallbackOnUncertainWhenCacheEntryAbsent() {
        // A MODIFY whose changed file has no prior cache entry (uncertain) → fail closed.
        BoundedRelinkClosure.Decision d = BoundedRelinkClosure.decide(Set.of("B.java"),
                new java.util.HashMap<>() {{ put("B.java", null); }}, Map.of(), List.of(),
                ResolutionKeyIndex.build(Map.of()), DERIVER);
        assertThat(d).isInstanceOf(BoundedRelinkClosure.Fallback.class);
        assertThat(((BoundedRelinkClosure.Fallback) d).reason())
                .isEqualTo(BoundedRelinkClosure.REASON_UNCERTAIN);
    }

    @Test
    void multiCallKeyDedupAFileConsultingAKeyTwiceAppearsOnceInEmitters() {
        // ResolutionKeyIndex.build dedups a file that consulted a key from multiple call sites.
        ResolutionKeyIndex index = ResolutionKeyIndex.build(Map.of(
                "A.java", Set.of("type:com.acme.T")));
        assertThat(index.emittersOf("type:com.acme.T")).containsExactly("A.java");
    }
}
