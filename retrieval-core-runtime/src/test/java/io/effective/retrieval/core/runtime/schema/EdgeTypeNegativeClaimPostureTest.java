package io.effective.retrieval.core.runtime.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 321 (T008 / FR-018, FR-019): {@link EdgeTypeDescriptor} surfaces
 * {@code negativeClaimPosture} from the declaring plugin's {@link EdgeTypeDeclaration} through the
 * {@link EdgeTypeRegistry}, defaulting to {@link NegativeClaimPosture#OPEN} for an undeclared type.
 *
 * <p><strong>The merge rule is the INVERSE of feature 268's</strong>, and that is the point of
 * {@link #postureIsOpenMergedAcrossCoDeclarers()}. {@code reportWhenDropped} OR-merges — any owner
 * marking a type reportable makes it reportable — because "report it" is the safe direction there.
 * Posture goes the other way: {@code CLOSED} asserts that the producer enumerates the relation
 * completely, so one co-declarer declining to make that assertion must win. Copying 268's OR by
 * analogy would let one plugin's completeness claim silently speak for another's extractor.
 */
class EdgeTypeNegativeClaimPostureTest {

    @Test
    void registrySurfacesTheDeclaredPosture() {
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(
                descriptor("java-source", List.of(
                        new EdgeTypeDeclaration("declares", "type declares member", "EXACT", 1, false,
                                NegativeClaimPosture.CLOSED),
                        new EdgeTypeDeclaration("calls", "A invokes B", "EXACT", 1, false,
                                NegativeClaimPosture.OPEN)))), null);

        assertThat(registry.lookup("declares").orElseThrow().negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.CLOSED);
        assertThat(registry.lookup("calls").orElseThrow().negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void undeclaredPostureDefaultsToOpen() {
        // The pre-321 5-arg declaration must keep compiling AND must receive the safe default: a type
        // that never declared a posture cannot be read as asserting closed-world completeness.
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(
                descriptor("alpha", List.of(new EdgeTypeDeclaration("reads", "", "varies", 1)))), null);
        assertThat(registry.lookup("reads").orElseThrow().negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void postureIsOpenMergedAcrossCoDeclarers() {
        // Same type, identical conflict-checked metadata, DIFFERENT posture: OPEN wins, unlike 268.
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(
                descriptor("alpha", List.of(new EdgeTypeDeclaration("shared", "x", "EXACT", 1, false,
                        NegativeClaimPosture.CLOSED))),
                descriptor("beta", List.of(new EdgeTypeDeclaration("shared", "x", "EXACT", 1, false,
                        NegativeClaimPosture.OPEN)))), null);

        assertThat(registry.lookup("shared").orElseThrow().negativeClaimPosture())
                .describedAs("CLOSED is the stronger claim; a co-declarer that declines it must win")
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    @Test
    void bothClosedMergesToClosed() {
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(
                descriptor("alpha", List.of(new EdgeTypeDeclaration("shared", "x", "EXACT", 1, false,
                        NegativeClaimPosture.CLOSED))),
                descriptor("beta", List.of(new EdgeTypeDeclaration("shared", "x", "EXACT", 1, false,
                        NegativeClaimPosture.CLOSED)))), null);

        assertThat(registry.lookup("shared").orElseThrow().negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.CLOSED);
    }

    @Test
    void theSyntheticReservedManualEntryIsOpen() {
        // The core-owned manual.* entry asserts nothing about completeness of anything.
        EdgeTypeRegistry registry = EdgeTypeRegistry.build(List.of(), null);
        assertThat(registry.lookup("manual.*").orElseThrow().negativeClaimPosture())
                .isEqualTo(NegativeClaimPosture.OPEN);
    }

    private static PluginDescriptor descriptor(String id, List<EdgeTypeDeclaration> declarations) {
        List<String> linkTypes = declarations.stream().map(EdgeTypeDeclaration::name).toList();
        return new PluginDescriptor(id, "1", List.of(), List.of(), List.of(), linkTypes, List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                declarations);
    }
}
