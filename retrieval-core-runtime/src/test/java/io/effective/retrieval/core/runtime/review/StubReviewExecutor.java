package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.AdvisoryComment;
import io.effective.retrieval.core.api.model.review.AdvisoryZone;
import io.effective.retrieval.core.api.model.review.ReviewExecutor;
import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import java.util.List;
import java.util.function.Function;

/**
 * Feature 216 (RC3) test double: an in-process {@link ReviewExecutor} returning a canned advisory zone (or
 * null, or throwing) so the advisory/verifier wiring is tested with NO network. Mirrors the
 * {@link ReviewTargetSearchStub} idiom.
 */
final class StubReviewExecutor implements ReviewExecutor {

    private final Function<ReviewPacket, AdvisoryZone> behavior;
    private final List<ReviewExecutorConfig> configSink;
    private final List<List<ReviewFragment>> fragmentsSink;

    private StubReviewExecutor(Function<ReviewPacket, AdvisoryZone> behavior) {
        this(behavior, null, null);
    }

    private StubReviewExecutor(Function<ReviewPacket, AdvisoryZone> behavior,
                               List<ReviewExecutorConfig> configSink) {
        this(behavior, configSink, null);
    }

    private StubReviewExecutor(Function<ReviewPacket, AdvisoryZone> behavior,
                               List<ReviewExecutorConfig> configSink,
                               List<List<ReviewFragment>> fragmentsSink) {
        this.behavior = behavior;
        this.configSink = configSink;
        this.fragmentsSink = fragmentsSink;
    }

    /**
     * Feature 218: returns an empty advisory zone and records the {@code fragments} list it is invoked with
     * into {@code sink}, so a test can assert the list surfaced in the packet equals the list fed to the
     * executor (FR-010).
     */
    static StubReviewExecutor capturingFragments(List<List<ReviewFragment>> sink) {
        return new StubReviewExecutor(p -> new AdvisoryZone(AdvisoryZone.PROVENANCE,
                "model=stub;deterministic=false", List.of(), null, AdvisoryZone.DISCLAIMER, false, 0),
                null, sink);
    }

    /** Returns the given un-stamped comments (producedBy = "stub"). */
    static StubReviewExecutor returning(AdvisoryComment... comments) {
        return new StubReviewExecutor(p -> new AdvisoryZone(AdvisoryZone.PROVENANCE, "model=stub;deterministic=false",
                List.of(comments), null, AdvisoryZone.DISCLAIMER, false, 0));
    }

    /**
     * Feature 217 (F3): returns an empty advisory zone and records each {@link ReviewExecutorConfig} it is
     * invoked with into {@code sink}, so a test can assert that {@code execution.dimensions} reached the
     * executor (and that an empty per-call list leaves the profile config untouched).
     */
    static StubReviewExecutor capturing(List<ReviewExecutorConfig> sink) {
        return new StubReviewExecutor(p -> new AdvisoryZone(AdvisoryZone.PROVENANCE,
                "model=stub;deterministic=false", List.of(), null, AdvisoryZone.DISCLAIMER, false, 0), sink);
    }

    /** Returns null (recoverable "produced nothing"). */
    static StubReviewExecutor returningNull() {
        return new StubReviewExecutor(p -> null);
    }

    /** Throws (executor failure). */
    static StubReviewExecutor throwing() {
        return new StubReviewExecutor(p -> {
            throw new RuntimeException("boom");
        });
    }

    @Override
    public String id() {
        return "stub";
    }

    @Override
    public AdvisoryZone execute(ReviewPacket packet, List<ReviewFragment> fragments,
                                ReviewExecutorConfig config) {
        if (configSink != null) {
            configSink.add(config);
        }
        if (fragmentsSink != null) {
            fragmentsSink.add(fragments);
        }
        return behavior.apply(packet);
    }
}
