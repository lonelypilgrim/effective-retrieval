package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 384 (T008): {@code queryMode} on {@link RetrievalControls}.
 *
 * <p>The last test here is the one that matters, and it exists because the diff review found the
 * bug it now prevents: every one of the twenty pre-existing {@code withXxx} methods constructed
 * through the back-compat overload, which forces {@code queryMode} to {@code null}. So
 * {@code withQueryMode("verbatim").withMaxResults(20)} silently re-enabled the guard on a caller who
 * had explicitly declined it. It was latent only because the shipped builder chains happen to set
 * the mode last.
 */
class RetrievalControlsQueryModeTest {

    @Test
    void theParseDefaultIsTheLiteralNullNeverTheStringAuto() {
        // A default read at the parse site would be a SECOND default, free to drift from the served
        // one the way graphExpand's did. QueryGuardBounds.resolveMode is the single resolution point.
        assertThat(RetrievalControls.defaults().queryMode()).isNull();
        assertThat(QueryGuardBounds.resolveMode(RetrievalControls.defaults().queryMode()))
                .isEqualTo(QueryGuardBounds.MODE_AUTO);
    }

    @Test
    void theBackCompatConstructorAtThePriorArityDefaultsItToNull() {
        RetrievalControls prior = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true,
                Set.of(), Set.of(), DetailLevel.STANDARD, QueryFilters.empty(), false, false, false,
                null, Set.of(), false, false, true, false, false, false, null, null, false, false,
                null, false);
        assertThat(prior.queryMode()).isNull();
    }

    @Test
    void withQueryModeRoundTrips() {
        assertThat(RetrievalControls.defaults().withQueryMode("verbatim").queryMode())
                .isEqualTo("verbatim");
        assertThat(RetrievalControls.defaults().withQueryMode("verbatim").withQueryMode(null).queryMode())
                .isNull();
    }

    @Test
    void everyOtherWitherPreservesTheQueryMode() throws Exception {
        RetrievalControls base = RetrievalControls.defaults().withQueryMode("verbatim");
        List<String> dropped = new ArrayList<>();

        for (Method m : RetrievalControls.class.getMethods()) {
            if (!m.getName().startsWith("with") || m.getParameterCount() != 1
                    || m.getReturnType() != RetrievalControls.class
                    || m.getName().equals("withQueryMode")) {
                continue;
            }
            Object arg = sampleFor(m.getParameterTypes()[0]);
            RetrievalControls after = (RetrievalControls) m.invoke(base, arg);
            if (!"verbatim".equals(after.queryMode())) {
                dropped.add(m.getName());
            }
        }

        assertThat(dropped)
                .as("a wither that resets queryMode silently re-enables a guard the caller declined")
                .isEmpty();
        // Non-vacuity: the loop must actually have exercised the twenty withers, not zero of them.
        assertThat(countWithers()).isGreaterThanOrEqualTo(20);
    }

    private static long countWithers() {
        return List.of(RetrievalControls.class.getMethods()).stream()
                .filter(m -> m.getName().startsWith("with") && m.getParameterCount() == 1
                        && m.getReturnType() == RetrievalControls.class
                        && !m.getName().equals("withQueryMode"))
                .count();
    }

    private static Object sampleFor(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.TRUE;
        }
        if (type == int.class) {
            return 7;
        }
        if (type == double.class) {
            return 0.5;
        }
        if (type == String.class) {
            return "sample";
        }
        if (type == Set.class) {
            return Set.of();
        }
        if (type == DetailLevel.class) {
            return DetailLevel.FULL;
        }
        if (type == QueryFilters.class) {
            return QueryFilters.empty();
        }
        if (type == Confidence.class) {
            return Confidence.EXACT;
        }
        return null;
    }
}
