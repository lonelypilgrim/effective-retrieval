package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.AdvisoryZone;
import io.effective.retrieval.core.api.model.review.ReviewExecutor;
import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import java.util.List;

/**
 * Feature 216 (RC3): the default null-object {@link ReviewExecutor} used when no SPI impl is on the classpath.
 * It NEVER runs a model and returns {@code null} (degrade to packet-only) — so default builds link no HTTP
 * client and responses are byte-identical packet-only. Mirrors the {@code EmptyReviewTargetSearch} idiom.
 */
public final class NoopReviewExecutor implements ReviewExecutor {

    public static final NoopReviewExecutor INSTANCE = new NoopReviewExecutor();

    @Override
    public String id() {
        return "noop";
    }

    @Override
    public AdvisoryZone execute(ReviewPacket packet, List<ReviewFragment> fragments,
                                ReviewExecutorConfig config) {
        return null;
    }
}
