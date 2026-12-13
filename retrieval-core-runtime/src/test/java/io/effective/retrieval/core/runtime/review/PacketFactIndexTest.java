package io.effective.retrieval.core.runtime.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.review.ArchitectureSection;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.InstabilityFact;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.ClaimVerdict;
import io.effective.retrieval.core.api.model.review.TargetReview;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 223 (F5-lite): the pure packet fact-key index + {@code normalize(...)} contract. Exact assertions
 * over hand-built reviews/claim checks — no graph, no LLM, no {@code size > 0}.
 */
class PacketFactIndexTest {

    private static TargetReview archTarget(ArchitectureSection arch) {
        return new TargetReview("java.class:Sub", null, null, null, null, null, arch);
    }

    private static ArchitectureSection arch(String module, InstabilityFact inst, boolean cyclic, String role) {
        return new ArchitectureSection(module, inst, cyclic, List.of(), false, null, role);
    }

    // ---- normalize(...) exactness (AC10) ----

    @Test
    void normalizeStripsExactlyOneArchitecturePrefix() {
        // "architecture:claim:x" → "claim:x" — only the leading architecture: prefix is removed.
        assertThat(PacketFactIndex.normalize("architecture:claim:x")).isEqualTo("claim:x");
        assertThat(PacketFactIndex.normalize("architecture:module:api")).isEqualTo("module:api");
    }

    @Test
    void normalizeReplacesClaimChecksPrefixPreservingInteriorColons() {
        // "claimChecks:no-cycle:java.class:Foo" → "claim:no-cycle:java.class:Foo" — interior colons survive.
        assertThat(PacketFactIndex.normalize("claimChecks:no-cycle:java.class:Foo"))
                .isEqualTo("claim:no-cycle:java.class:Foo");
    }

    @Test
    void normalizeReturnsTrimmedOnlyForUnknownPrefix() {
        // No recognized leading prefix → trimmed but otherwise untouched (no interior mutation).
        assertThat(PacketFactIndex.normalize("  module:api  ")).isEqualTo("module:api");
        assertThat(PacketFactIndex.normalize("claim:no-cycle:java.class:Foo"))
                .isEqualTo("claim:no-cycle:java.class:Foo");
        assertThat(PacketFactIndex.normalize("api")).isEqualTo("api");
    }

    @Test
    void normalizeDoesNotMutateInteriorOfAnArchitectureKey() {
        // Stripping the one architecture: prefix must leave a nested architecture: token intact.
        assertThat(PacketFactIndex.normalize("architecture:architecture:module:x"))
                .isEqualTo("architecture:module:x");
    }

    // ---- key construction + contains(...) ----

    @Test
    void buildsCanonicalKeysForAllFactKinds() {
        InstabilityFact inst = new InstabilityFact(0.16666666666666666, 1, 5);
        ClaimCheck claim = new ClaimCheck("no-cycle", "java.class:Foo", "", ClaimVerdict.CONFIRMED,
                List.of(), "");
        PacketFactIndex index = PacketFactIndex.of(
                List.of(archTarget(arch("api", inst, false, "role.service"))), List.of(claim));

        assertThat(index.contains("module:api")).isTrue();
        assertThat(index.contains("role:role.service")).isTrue();
        assertThat(index.contains("instability:0.16666666666666666")).isTrue();
        assertThat(index.contains("cyclic:false")).isTrue();
        assertThat(index.contains("claim:no-cycle:java.class:Foo")).isTrue();
    }

    @Test
    void instabilityKeyIsValueExact() { // AC2 (anti-fabrication)
        InstabilityFact inst = new InstabilityFact(0.16666666666666666, 1, 5);
        PacketFactIndex index = PacketFactIndex.of(
                List.of(archTarget(arch("api", inst, false, ""))), List.of());
        assertThat(index.contains("instability:0.16666666666666666")).isTrue();
        assertThat(index.contains("instability:0.17")).isFalse();   // rounded
        assertThat(index.contains("instability:0.1666")).isFalse(); // truncated
    }

    @Test
    void cyclicKeyIsExactBoolean() { // AC5
        PacketFactIndex cyclic = PacketFactIndex.of(
                List.of(archTarget(arch("api", null, true, ""))), List.of());
        assertThat(cyclic.contains("cyclic:true")).isTrue();
        assertThat(cyclic.contains("cyclic:false")).isFalse();
    }

    @Test
    void blankModuleRoleAndSubjectProduceNoDegenerateKeys() { // AC9 + blank claim subject
        ClaimCheck blankSubject = new ClaimCheck("no-cycle", "", "", ClaimVerdict.CONFIRMED, List.of(), "");
        PacketFactIndex index = PacketFactIndex.of(
                List.of(archTarget(arch("", null, false, ""))), List.of(blankSubject));
        assertThat(index.contains("module:")).isFalse();
        assertThat(index.contains("role:")).isFalse();
        assertThat(index.contains("claim:no-cycle:")).isFalse();
        // cyclic is still added even with everything else blank (an architecture section is present).
        assertThat(index.contains("cyclic:false")).isTrue();
    }

    @Test
    void instabilityKeyAbsentWhenInstabilityNull() {
        PacketFactIndex index = PacketFactIndex.of(
                List.of(archTarget(arch("api", null, false, ""))), List.of());
        assertThat(index.contains("module:api")).isTrue();
        assertThat(index.contains("instability:0.0")).isFalse(); // no null→0.0 key
    }

    @Test
    void bareTokenIsNotAKeySoItDoesNotResolve() { // AC6
        PacketFactIndex index = PacketFactIndex.of(
                List.of(archTarget(arch("api", null, false, ""))), List.of());
        // The normalized bare token "api" is not in the index — only the namespaced "module:api" is.
        assertThat(index.contains(PacketFactIndex.normalize("api"))).isFalse();
        assertThat(index.contains(PacketFactIndex.normalize("module:api"))).isTrue();
    }

    @Test
    void indexIsPacketWideAcrossTargets() { // D6
        PacketFactIndex index = PacketFactIndex.of(List.of(
                archTarget(arch("api", null, false, "role.service")),
                archTarget(arch("web", null, true, "role.controller"))), List.of());
        assertThat(index.contains("module:api")).isTrue();
        assertThat(index.contains("module:web")).isTrue();
        assertThat(index.contains("role:role.controller")).isTrue();
        assertThat(index.contains("cyclic:true")).isTrue();
    }

    @Test
    void nullPacketAndNullSectionsYieldEmptyIndex() {
        assertThat(PacketFactIndex.of((io.effective.retrieval.core.api.model.review.ReviewPacket) null)
                .contains("module:api")).isFalse();
        // null reviews + null claims → empty; a target with no architecture section contributes nothing.
        PacketFactIndex empty = PacketFactIndex.of(null, null);
        assertThat(empty.contains("cyclic:false")).isFalse();
        PacketFactIndex noArch = PacketFactIndex.of(
                List.of(new TargetReview("java.class:Sub", null, null, null, null, null)), List.of());
        assertThat(noArch.contains("cyclic:false")).isFalse();
    }
}
