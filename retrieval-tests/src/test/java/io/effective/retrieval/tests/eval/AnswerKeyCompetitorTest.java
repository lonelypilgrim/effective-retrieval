package io.effective.retrieval.tests.eval;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.Category;
import io.effective.retrieval.tests.eval.CallsiteAnswerKey.GroundTruthCallsite;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 304 (ROADMAP #65), T021 — the WRONG-BUT-PLAUSIBLE COMPETITOR constraint (research.md D1).
 *
 * <p>Two of the six new categories are <i>discriminating</i>: resolving them correctly requires type
 * information the receiver expression does not carry on its face. Each therefore ships a decoy — a
 * method with the identical simple name, reachable and indexed, that is the WRONG answer.
 *
 * <p><b>Why this is a test and not a comment.</b> Without a competitor, a resolver that ignores types
 * entirely still lands on the ideal target — because it is the only candidate with that name. The
 * category would score 1.0, Axis A would rise, and the study would false-green toward KILL on
 * precisely the shapes a binder exists to fix. The decoys look unused, which is exactly what makes
 * them liable to be deleted as dead fixture code by someone tidying up later; this test fails loudly
 * if that happens.
 *
 * <p>The assertions are made against the INDEXED graph rather than the source text on purpose: a
 * competitor the indexer never sees is not a competitor, however plausible it looks in a file.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AnswerKeyCompetitorTest {

    private List<String> artifactIds;

    @BeforeAll
    void index() throws IOException {
        Path root = Files.createTempDirectory("304-callsite-competitors-");
        GraphSnapshot snapshot = CallsiteFixtureLoader.loadInto(root).snapshot();
        List<String> ids = new ArrayList<>();
        for (Artifact artifact : snapshot.artifacts()) {
            ids.add(artifact.id());
        }
        this.artifactIds = List.copyOf(ids);
    }

    @Test
    void genericTypeArgumentReceiverHasAnIndexedDecoyWithTheIdenticalSimpleName() {
        // Only `Holder<RedLabel>`'s type argument separates these. A name-only resolver must have
        // somewhere wrong to land, or the category cannot measure type-argument resolution at all.
        assertThat(idsEndingWith("com.example.gt.RedLabel#label()"))
                .as("the ideal target").hasSize(1);
        assertThat(idsEndingWith("com.example.gt.BlueLabel#label()"))
                .as("the wrong-but-plausible competitor — do not delete BlueLabel as unused")
                .hasSize(1);
    }

    @Test
    void overloadSameArityDiscriminatingHasAnIndexedSameAritySibling() {
        // Same name, same arity, both project-local reference types: only the ARGUMENT's type selects.
        assertThat(idsEndingWith("com.example.gt.Router#route(Engine)"))
                .as("the ideal target").hasSize(1);
        assertThat(idsEndingWith("com.example.gt.Router#route(Battery)"))
                .as("the wrong-but-plausible competitor — do not delete Router#route(Battery)")
                .hasSize(1);
    }

    @Test
    void noCompetitorIsItselfTheExpectedTargetOfAnyAnswerKeyEntry() {
        // The constraint is only meaningful if the decoy is WRONG. If a later edit ever re-pointed an
        // answer-key entry at a competitor, the two roles would collapse and this suite would be
        // asserting that the fixture contains its own answer.
        List<String> competitors = List.of("com.example.gt.BlueLabel#label()",
                                           "com.example.gt.Router#route(Battery)");
        for (GroundTruthCallsite site : CallsiteAnswerKey.entries()) {
            assertThat(site.expectedTargetIdSuffix())
                    .as("answer-key entry " + site.label() + " must not expect a decoy")
                    .isNotIn(competitors);
        }
    }

    @Test
    void bothDiscriminatingCategoriesAreStillInTheAnswerKey() {
        // Guards the other direction: deleting the CATEGORY would leave the decoys orphaned and the
        // tests above passing while measuring nothing.
        List<Category> categories = CallsiteAnswerKey.entries().stream()
                .map(GroundTruthCallsite::category).toList();
        assertThat(categories).contains(Category.GENERIC_TYPE_ARGUMENT_RECEIVER,
                                        Category.OVERLOAD_SAME_ARITY_DISCRIMINATING);
    }

    private List<String> idsEndingWith(String suffix) {
        return artifactIds.stream().filter(id -> id.endsWith(suffix)).toList();
    }
}
