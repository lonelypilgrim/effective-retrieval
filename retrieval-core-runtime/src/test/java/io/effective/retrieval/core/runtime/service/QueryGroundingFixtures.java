package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;

/**
 * Feature 369 — the hand-built, index-free vocabulary shared by the evaluator's unit cells and by
 * the NON-DECIDING smoke oracle.
 *
 * <p>Index-free on purpose: a unit cell that needs a Lucene index is an integration test wearing a
 * unit test's name. The enumerator and the deciding oracle keep their index; these do not.
 */
final class QueryGroundingFixtures {

    private QueryGroundingFixtures() {
    }

    static Artifact type(String simpleName, String packageName) {
        String qualified = packageName + "." + simpleName;
        Evidence evidence = new Evidence("java-source", simpleName + ".java", 1, 2, simpleName,
                "t", Confidence.EXACT);
        return new Artifact("java.class:" + qualified, "java.class", "root", simpleName, qualified,
                "summary", "text", simpleName + ".java:L1", Map.of(), "java-source", "gen-fixture",
                List.of(evidence));
    }

    /**
     * A vocabulary chosen so that every cell of the predicate is reachable:
     *
     * <ul>
     *   <li>{@code PatientService} — resolves by {@code name}
     *   <li>{@code java.class:org.openmrs.api.orderserviceimpl} — an artifact whose {@code id} is
     *       already lowercase, so a token equal to it resolves by {@code id} (the EXACT branch).
     *       Artifact ids must carry a kind prefix ({@code Artifact.java:29}), so the lowercase id is
     *       built as a whole rather than as a bare package path.
     *   <li>{@code OrderFrequency} — makes {@code order} resolvable ONLY by containment, which the
     *       pinned predicate excludes (US4 cell 9's falsifier)
     * </ul>
     */
    static List<Artifact> vocabulary() {
        Evidence evidence = new Evidence("java-source", "Lowercase.java", 1, 2, "x", "t",
                Confidence.EXACT);
        Artifact lowercaseId = new Artifact("java.class:org.openmrs.api.orderserviceimpl",
                "java.class", "root",
                "OrderServiceImpl", "org.openmrs.api.OrderServiceImpl", "summary", "text",
                "OrderServiceImpl.java:L1", Map.of(), "java-source", "gen-fixture",
                List.of(evidence));
        return List.of(
                type("PatientService", "org.openmrs.api"),
                type("OrderFrequency", "org.openmrs"),
                lowercaseId);
    }
}
