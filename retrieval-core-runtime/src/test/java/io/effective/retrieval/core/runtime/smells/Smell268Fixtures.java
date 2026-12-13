package io.effective.retrieval.core.runtime.smells;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;

/**
 * Feature 268 (T001): shared graph-fixture builders for the increment-3 detector + roll-up tests. Hand-built
 * with exact, counted degrees so every assertion pins an exact value (no {@code size > 0}). Nodes carry
 * deterministic declaration evidence so subject-declaration evidence goldens are exact.
 */
final class Smell268Fixtures {

    static final String GEN = "gen-268";

    private Smell268Fixtures() {
    }

    // ===== artifacts =====

    static Artifact javaClass(String id, String name, String module) {
        return javaClass(id, name, module, Confidence.EXACT);
    }

    static Artifact javaClass(String id, String name, String module, Confidence evidenceConfidence) {
        Evidence ev = new Evidence("test", name + ".java", 10, 20, "class", "fixture", evidenceConfidence);
        return new Artifact(id, "java.class", module, name, "com.example." + name, name, name, name + ".java:10",
                Map.of(), "test", GEN, List.of(ev));
    }

    static Artifact javaMethod(String id, String name, String module) {
        Evidence ev = new Evidence("test", name + ".java", 12, 14, "method", "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", module, name, "com.example." + name, name, name, name + ".java:12",
                Map.of(), "test", GEN, List.of(ev));
    }

    static Artifact testMethod(String id, String name) {
        Evidence ev = new Evidence("test", name + "Test.java", 8, 9, "test", "fixture", Confidence.EXACT);
        return new Artifact(id, "test.junit.method", "root", name, "com.example." + name, name, name,
                name + "Test.java:8", Map.of(), "test", GEN, List.of(ev));
    }

    static Link tests(String testMethodId, String subjectMethodId) {
        Evidence ev = new Evidence("test", "T.java", 1, 1, "tests", "fixture", Confidence.EXACT);
        return new Link("tests:" + testMethodId + "->" + subjectMethodId, testMethodId, subjectMethodId,
                "tests", Confidence.EXACT, "fixture", Map.of(), "test", GEN, List.of(ev));
    }

    /** A node with an additional kind (e.g. {@code config.bean}) for orphan/coverage-domain controls. */
    static Artifact node(String id, String kind, String name, String module) {
        Evidence ev = new Evidence("test", name + ".x", 1, 1, "n", "fixture", Confidence.EXACT);
        return new Artifact(id, kind, module, name, "com.example." + name, name, name, name + ".x:1",
                Map.of(), "test", GEN, List.of(ev));
    }

    /** A node carrying a confidence-bearing role classification provenance (architecturalRole + roleConfidence). */
    static Artifact roleClassified(String id, String kind, String name, String role, Confidence roleConfidence) {
        Evidence ev = new Evidence("test", name + ".java", 5, 6, "n", "fixture", Confidence.EXACT);
        Map<String, Object> fields = Map.of("architecturalRole", role, "roleConfidence", roleConfidence.name());
        return new Artifact(id, kind, "root", name, "com.example." + name, name, name, name + ".java:5",
                fields, "test", GEN, List.of(ev));
    }

    /** A node classified role.entry (the orphan entrypoint-role negative control). */
    static Artifact roleEntry(String id, String kind, String name) {
        Evidence ev = new Evidence("test", name + ".java", 1, 1, "n", "fixture", Confidence.EXACT);
        Map<String, Object> fields = Map.of("architecturalRole", "role.entry");
        return new Artifact(id, kind, "root", name, "com.example." + name, name, name, name + ".java:1",
                fields, "test", GEN, List.of(ev));
    }

    // ===== links =====

    static Link calls(String from, String to) {
        return calls(from, to, Confidence.EXACT);
    }

    static Link calls(String from, String to, Confidence confidence) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "calls", "fixture", confidence);
        return new Link("calls:" + from + "->" + to, from, to, "calls", confidence, "fixture", Map.of(),
                "test", GEN, List.of(ev));
    }

    static Link declares(String classId, String methodId) {
        Evidence ev = new Evidence("test", "C.java", 1, 1, "declares", "fixture", Confidence.EXACT);
        return new Link("declares:" + classId + "->" + methodId, classId, methodId, "declares",
                Confidence.EXACT, "fixture", Map.of(), "test", GEN, List.of(ev));
    }

    /** A link to an ABSENT target id of a chosen type/confidence/evidence (captured as a dropped link). */
    static Link danglingLink(String from, String absentTargetId, String type, Confidence confidence,
                             String path, int line) {
        Evidence ev = new Evidence("test", path, line, line, "drop", "fixture", confidence);
        return new Link(type + ":" + from + "->" + absentTargetId, from, absentTargetId, type, confidence,
                "fixture", Map.of(), "test", GEN, List.of(ev));
    }
}
