package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.RelatedContextGraph501IdentityTest;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import org.junit.jupiter.api.Test;

/**
 * Feature 501 (R8, T012): the population pin. On the real plugin classpath the factory's packet policy carries
 * exactly java-source's three declarations, nothing is refused, and every packet a declaration must not move still
 * equals master's bytes under that policy.
 */
class PacketExpansionRealClasspathTest {

    @Test
    void theFactoryPolicyIsExactlyJavaSourcesThreeRules() {
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.localDefault();
        RelatedExpansionPolicy policy = factory.packetExpansionPolicy();

        assertThat(policy.declared()).extracting(a -> a.declaration().linkType() + " " + a.declaration().intent()
                        + " " + a.declaration().direction() + " " + a.declaration().weightBp() + " " + a.pluginId())
                .containsExactly(
                        "extends MODIFY INCOMING 8000 java-source",
                        "implements MODIFY INCOMING 8000 java-source",
                        "references_type MODIFY INCOMING 7000 java-source");
        assertThat(factory.packetExpansionDiagnostics()).isEmpty();
        assertThat(policy.diagnostics()).isEmpty();
    }

    @Test
    void theFactoryPolicyLeavesEveryInvariantPacketAtMastersBytes() throws Exception {
        RelatedContextGraph501IdentityTest.assertInvariantPacketsEqualMaster("factory",
                RetrievalRuntimeFactory.localDefault().packetExpansionPolicy());
    }
}
