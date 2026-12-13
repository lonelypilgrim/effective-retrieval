package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;

/**
 * Feature 369 (FR-006c) — the differential oracle body, shared by the NON-DECIDING fixture smoke
 * ({@link QueryGroundingOracleSmokeTest}) and the DECIDING run
 * ({@code QueryGroundingDifferentialOracleTest}). One body, two callers with different standing:
 * the smoke proves the wiring before an index exists and decides nothing; only the deciding run
 * against the served vocabulary at {@code G} satisfies FR-006(c).
 *
 * <p><strong>The equivalence:</strong>
 * {@code evaluator.resolves(t) == ∃ a ∈ V : match(a, t) ∈ {EXACT, PROBE@1.0}}, evaluated through the
 * production method <em>itself</em>. This is what stops the instrument from quietly becoming a
 * second implementation of the predicate it measures. <strong>Any divergence on any input is a
 * feature failure, not a tolerance</strong> (FR-006), and each divergence names the token
 * <em>and</em> the artifact — US4 cell 9's containment falsifier is unreadable without the artifact.
 *
 * <p><strong>Reflection, and the bare instance is verified rather than assumed.</strong>
 * {@code match} is private in {@code RetrievalService}; it reads only its two parameters
 * and delegates to {@code result}, which reads only the artifact. Neither
 * touches instance state, and {@code RetrievalService} has a no-arg constructor, so
 * an unwired facade instance cannot throw here. There is no {@code module-info.java} anywhere in the
 * reactor, so project classes load into the unnamed module where {@code setAccessible} on a
 * same-classloader class is unrestricted — no Surefire {@code --add-opens} is added, and if a
 * {@code module-info.java} ever lands this is the thing that breaks loudly, which is correct.
 */
final class QueryGroundingOracle {

    /** One disagreement, naming the token AND the artifact production matched (null if none). */
    record Divergence(String token, boolean evaluatorSaid, boolean productionSaid,
            String artifactId) {
        @Override
        public String toString() {
            return "token=" + token + " evaluator=" + evaluatorSaid + " production=" + productionSaid
                    + " artifact=" + artifactId;
        }
    }

    private final Method match;
    private final RetrievalService service;

    QueryGroundingOracle() {
        try {
            this.match = RetrievalService.class
                    .getDeclaredMethod("match", Artifact.class, String.class);
            this.match.setAccessible(true);
            this.service = new RetrievalService();
        } catch (NoSuchMethodException ex) {
            throw new IllegalStateException(
                    "oracle-anchor-drift: RetrievalService.match(Artifact, String) no longer exists, "
                            + "so the predicate this feature priced cannot be compared to the one "
                            + "production applies", ex);
        }
    }

    /** The production verdict for one token, and the artifact behind it. */
    String productionMatchArtifact(List<Artifact> vocabulary, String token) {
        for (Artifact artifact : vocabulary) {
            RankedResult result = invoke(artifact, token);
            if (result == null) {
                continue;
            }
            if (result.matchPhase() == MatchPhase.EXACT
                    || (result.matchPhase() == MatchPhase.PROBE && result.score() == 1.0)) {
                return artifact.id();
            }
        }
        return null;
    }

    /** The artifact production matched at ANY phase — used only to NAME a containment divergence. */
    String anyPhaseMatchArtifact(List<Artifact> vocabulary, String token) {
        for (Artifact artifact : vocabulary) {
            if (invoke(artifact, token) != null) {
                return artifact.id();
            }
        }
        return null;
    }

    private RankedResult invoke(Artifact artifact, String token) {
        try {
            return (RankedResult) match.invoke(service, artifact, token);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("oracle-invocation-failed for token " + token, ex);
        }
    }

    /** Empty on total agreement. Never a tolerance: one divergence is one failure. */
    List<Divergence> compare(List<Artifact> vocabulary, Collection<String> tokens,
            Predicate<String> evaluatorVerdict) {
        List<Divergence> divergences = new ArrayList<>();
        for (String token : tokens) {
            String matched = productionMatchArtifact(vocabulary, token);
            boolean production = matched != null;
            boolean evaluator = evaluatorVerdict.test(token);
            if (evaluator != production) {
                String named = matched != null ? matched : anyPhaseMatchArtifact(vocabulary, token);
                divergences.add(new Divergence(token, evaluator, production, named));
            }
        }
        return divergences;
    }
}
