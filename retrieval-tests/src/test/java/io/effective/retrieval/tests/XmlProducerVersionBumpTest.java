package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.plugin.entrypointxml.EntrypointXmlRetrievalPlugin;
import io.effective.retrieval.plugin.jpa.JpaHibernateRetrievalPlugin;
import io.effective.retrieval.plugin.mybatis.MyBatisRetrievalPlugin;
import io.effective.retrieval.plugin.ofbiz.OfbizRetrievalPlugin;
import io.effective.retrieval.plugin.ofbiz.testdef.OfbizTestdefRetrievalPlugin;
import io.effective.retrieval.plugin.security.SpringSecurityRetrievalPlugin;
import io.effective.retrieval.plugin.spring.SpringBeansRetrievalPlugin;
import io.effective.retrieval.plugin.struts.StrutsXmlRetrievalPlugin;
import io.effective.retrieval.plugin.webxml.WebXmlRetrievalPlugin;
import io.effective.retrieval.plugin.xmlfallback.XmlFallbackRetrievalPlugin;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 504 (plan D9, T024 fold): every XML producer whose cited lines changed bumped its descriptor
 * version, so an upgraded install's incremental plan re-extracts instead of serving the old lines.
 *
 * <p>The table holds each plugin's version at the merge base {@code db7f2a7f6}. The assertion is
 * "semantically greater", not "equal to the 504 value": a later feature may bump again without
 * touching this file, but a reverted or downgraded bump fails here.
 */
class XmlProducerVersionBumpTest {

    static Stream<Arguments> producers() {
        return Stream.of(
                Arguments.of(new EntrypointXmlRetrievalPlugin(), "0.1.0"),
                Arguments.of(new SpringSecurityRetrievalPlugin(), "0.1.0"),
                Arguments.of(new StrutsXmlRetrievalPlugin(), "0.1.0"),
                Arguments.of(new WebXmlRetrievalPlugin(), "0.2.0"),
                Arguments.of(new MyBatisRetrievalPlugin(), "0.2.8"),
                Arguments.of(new OfbizRetrievalPlugin(), "0.1.0"),
                Arguments.of(new OfbizTestdefRetrievalPlugin(), "0.1.0"),
                Arguments.of(new SpringBeansRetrievalPlugin(), "0.1.0"),
                Arguments.of(new JpaHibernateRetrievalPlugin(), "0.1.0"),
                Arguments.of(new XmlFallbackRetrievalPlugin(), "0.1.0"));
    }

    @ParameterizedTest(name = "{1} < {0}")
    @MethodSource("producers")
    void versionIsGreaterThanTheMergeBase(RetrievalPlugin plugin, String mergeBase) {
        String version = plugin.descriptor().version();
        assertThat(compare(version, mergeBase))
                .as("%s version %s must be greater than the merge base's %s", plugin.descriptor().id(),
                        version, mergeBase)
                .isPositive();
    }

    @Test
    void theComparatorOrdersNumericallyNotLexically() {
        assertThat(compare("0.2.10", "0.2.9")).isPositive();
        assertThat(compare("0.1.0", "0.1.0")).isZero();
        assertThat(compare("0.0.9", "0.1.0")).isNegative();
    }

    /** Dotted numeric versions, compared component by component. A non-numeric part fails the test. */
    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length ? Integer.parseInt(y[i]) : 0;
            if (p != q) {
                return Integer.compare(p, q);
            }
        }
        return 0;
    }
}
