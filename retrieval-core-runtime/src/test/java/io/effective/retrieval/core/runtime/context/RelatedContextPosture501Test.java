package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.RankingScopeBaseline;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 501 (T008): the packet's negative-claim posture is folded over every type the walk follows, declared
 * types included. A packet that walked an OPEN relation must not claim the CLOSED posture of the baseline alone.
 */
class RelatedContextPosture501Test {

    private static final String MAX_LINKS = "{\"name\":\"maxLinks\",\"limit\":1,\"relaxable\":true}";

    /** Every baseline type CLOSED, {@code references_type} OPEN, the two hierarchy types CLOSED. */
    private static EdgeTypeRegistry registry() {
        RankingScopeBaseline baseline = RankingScopeBaseline.frozen();
        Set<String> closed = new LinkedHashSet<>(baseline.packetUnderstand().keySet());
        closed.addAll(baseline.packetModify().keySet());
        closed.addAll(List.of("extends", "implements"));
        List<EdgeTypeDeclaration> declarations = new ArrayList<>();
        for (String name : closed) {
            declarations.add(new EdgeTypeDeclaration(name, "fixture " + name, "EXACT", 1, false,
                    NegativeClaimPosture.CLOSED));
        }
        declarations.add(new EdgeTypeDeclaration("references_type", "fixture references_type", "EXACT", 1, false,
                NegativeClaimPosture.OPEN));
        List<String> names = declarations.stream().map(EdgeTypeDeclaration::name).toList();
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(), List.of(),
                names, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), declarations)), null);
    }

    /** The block is emitted only when a bound fired, so the request cuts its links at one. */
    private static String completeness(RelatedExpansionPolicy policy, RelatedIntent intent) {
        return completeness(policy, intent, Packet501Fixture.MODE);
    }

    private static String completeness(RelatedExpansionPolicy policy, RelatedIntent intent, String seed) {
        RelatedContextResponse response = new RelatedContextAssembler(null, Packet501Fixture.snapshot(), null, policy,
                "g", "index:g:g", "FRESH", registry())
                .assemble(RelatedContextRequest.builder("safely change Mode").intent(intent)
                        .seedArtifactIds(List.of(seed)).maxLinks(1).build());
        return ResponseJson.toJson(response.completeness());
    }

    private static String block(String posture) {
        return "{\"state\":\"truncated\",\"bounds\":[BOUND],\"posture\":\"" + posture + "\"}";
    }

    @Test
    void aModifyPacketThatFollowsAnOpenDeclaredTypeIsOpen() {
        assertThat(completeness(RelatedExpansionPolicy501Test.declaredPolicy(), RelatedIntent.MODIFY))
                .isEqualTo(block("open").replace("BOUND", MAX_LINKS));
    }

    @Test
    void withoutDeclarationsTheModifyPacketKeepsTheBaselinePosture() {
        assertThat(completeness(new RelatedExpansionPolicy(), RelatedIntent.MODIFY))
                .isEqualTo(block("closed").replace("BOUND", MAX_LINKS));
    }

    @Test
    void anUnderstandPacketFollowsNoDeclaredTypeAndKeepsItsPosture() {
        // r.Client#go()'s understand packet has three paths, so one link cuts it.
        assertThat(completeness(RelatedExpansionPolicy501Test.declaredPolicy(), RelatedIntent.UNDERSTAND,
                Packet501Fixture.CLIENT_GO))
                .isEqualTo(completeness(new RelatedExpansionPolicy(), RelatedIntent.UNDERSTAND, Packet501Fixture.CLIENT_GO))
                .isEqualTo(block("closed").replace("BOUND", MAX_LINKS));
    }
}
