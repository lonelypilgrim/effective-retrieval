package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.ReviewExecutor;
import java.util.Comparator;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Feature 216 (RC3): discovers the optional {@link ReviewExecutor} via {@code ServiceLoader} (mirroring
 * {@code StructureProviderRegistry.fromServiceLoader}). When no impl is registered, returns
 * {@link NoopReviewExecutor} so default builds link no executor / no network client. If multiple impls are
 * present, the lowest {@code id()} (deterministic) wins.
 */
public final class ReviewExecutorRegistry {

    private ReviewExecutorRegistry() {
    }

    public static ReviewExecutor fromServiceLoader() {
        return fromServiceLoader(ServiceLoader.load(ReviewExecutor.class));
    }

    static ReviewExecutor fromServiceLoader(ServiceLoader<ReviewExecutor> loader) {
        List<ReviewExecutor> impls = loader.stream()
                .map(ServiceLoader.Provider::get)
                .filter(e -> !(e instanceof NoopReviewExecutor))
                .sorted(Comparator.comparing(ReviewExecutor::id))
                .toList();
        return impls.isEmpty() ? NoopReviewExecutor.INSTANCE : impls.get(0);
    }
}
