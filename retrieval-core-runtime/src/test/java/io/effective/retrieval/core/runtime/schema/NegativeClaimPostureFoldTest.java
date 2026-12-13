package io.effective.retrieval.core.runtime.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 339 (FR-006, FR-015) — the fold from a query's resolved TYPE SCOPE to one merged
 * negative-claim posture.
 *
 * <p>This fold has to exist as new code because {@code EdgeTypeRegistry}'s entire public surface is
 * {@code build}/{@code all}/{@code lookup}/{@code knownTypes}/{@code isKnownType} — there is no accessor
 * that merges a posture over a SET of type names, and its own OPEN-wins accumulator is private and
 * build-time only. That is a good thing here: it puts the merge in directly testable code instead of
 * behind an existing API.
 *
 * <p>Why these cells and not "assert it returns OPEN": at this HEAD every registered edge type is OPEN
 * (CLOSED = 0, OPEN = 48 — one plugin declares six explicitly and the other 42 take the default). So a
 * test that feeds production declarations and asserts {@code open} passes against a hardcoded string
 * literal and proves nothing. Every cell below therefore constructs its own declarations.
 */
class NegativeClaimPostureFoldTest {

    @Test
    void allClosedScopeMergesToClosed() {
        EdgeTypeRegistry registry = registry(
                declaration("declares", NegativeClaimPosture.CLOSED),
                declaration("extends", NegativeClaimPosture.CLOSED));

        assertThat(NegativeClaimPostureFold.merge(registry, Set.of("declares", "extends")))
                .as("a scope in which every declarer claims completeness is the one case where an "
                        + "empty result may be read as an absence")
                .isEqualTo(NegativeClaimPosture.CLOSED);
    }

    @Test
    void oneOpenTypeDragsTheWholeScopeOpen() {
        EdgeTypeRegistry registry = registry(
                declaration("declares", NegativeClaimPosture.CLOSED),
                declaration("calls", NegativeClaimPosture.OPEN));

        assertThat(NegativeClaimPostureFold.merge(registry, Set.of("declares", "calls")))
                .as("OPEN-wins: a scope is only complete if EVERY relation in it claims completeness, "
                        + "so one relation that does not know it enumerated everything decides")
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void emptyScopeYieldsNoPostureRatherThanClosed() {
        EdgeTypeRegistry registry = registry(declaration("declares", NegativeClaimPosture.CLOSED));

        assertThat(NegativeClaimPostureFold.merge(registry, Set.of()))
                .as("CLOSED is the identity of the OPEN-wins merge, so folding an EMPTY set through it "
                        + "returns CLOSED — which would state that a query constraining itself to no "
                        + "relation at all had proven an absence. Null here means the posture key is "
                        + "omitted; 'I have not said' and 'this claims completeness' are different "
                        + "statements and only one of them is true")
                .isNull();
    }

    @Test
    void anUnknownTypeNameIsTreatedAsOpenRatherThanIgnored() {
        EdgeTypeRegistry registry = registry(declaration("declares", NegativeClaimPosture.CLOSED));

        assertThat(NegativeClaimPostureFold.merge(registry, Set.of("declares", "no.such.type")))
                .as("a name the registry cannot resolve is a relation whose completeness nobody has "
                        + "asserted; silently dropping it would let an unknown type upgrade the scope "
                        + "to CLOSED and manufacture an absence claim out of a typo")
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void aSingleClosedTypeIsClosed() {
        EdgeTypeRegistry registry = registry(declaration("declares", NegativeClaimPosture.CLOSED));

        assertThat(NegativeClaimPostureFold.merge(registry, Set.of("declares")))
                .isEqualTo(NegativeClaimPosture.CLOSED);
    }

    private static EdgeTypeDeclaration declaration(String name, NegativeClaimPosture posture) {
        return new EdgeTypeDeclaration(name, name, "EXACT", 1, false, posture);
    }

    private static EdgeTypeRegistry registry(EdgeTypeDeclaration... declarations) {
        List<EdgeTypeDeclaration> list = List.of(declarations);
        List<String> linkTypes = list.stream().map(EdgeTypeDeclaration::name).toList();
        return EdgeTypeRegistry.build(List.of(new PluginDescriptor("fixture", "1", List.of(), List.of(),
                List.of(), linkTypes, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), list)), null);
    }
}
