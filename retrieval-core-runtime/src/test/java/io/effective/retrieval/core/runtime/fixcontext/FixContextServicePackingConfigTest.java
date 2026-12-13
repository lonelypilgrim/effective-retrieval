package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingCodes;
import io.effective.retrieval.core.runtime.fixcontext.packing.PackingEvidence;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 156 (Gate-3 remediation, FR-005/Q2) — the malformed {@code pluginSettings.packing} config END-TO-END
 * through {@link FixContextService}: the CLOSED {@code packing.*} diagnostic codes must reach the SERVED
 * packet's {@code packingEvidence.configWarnings} block, not just the {@code PackingWeights.fromProfile} unit.
 * The subject TRUNCATES callers so a {@code packingEvidence} block is present to carry the warning; a valid
 * override surfaces NO packing warning (and DOES re-rank, proving the override was applied, not silently
 * dropped).
 */
class FixContextServicePackingConfigTest {

    private final FixContextService service = new FixContextService();
    private static final String SUBJECT = "java.method:com.example.Hub#busy()";

    /** Index a subject with 60 single-site INFERRED callers (truncates at cap 50) plus a role-tagged caller. */
    private void indexTruncatingSubject(Path root) throws Exception {
        FixContextFixtures.Builder b = FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "busy", "a/Hub.java");
        // A role.service caller that sorts LAST (zS) — a valid roleWeights override would retain it.
        b.addWithRole("java.method:com.example.zS#x()", "java.method", "x", "s/S.java",
                Confidence.INFERRED, "role.service").calls("java.method:com.example.zS#x()", SUBJECT,
                Confidence.INFERRED, "exact-member", 1);
        for (int i = 0; i < 59; i++) {
            String c = String.format("java.method:com.example.C%03d#x()", i);
            b.add(c, "java.method", "x", "c/C" + i + ".java", Confidence.INFERRED)
                    .calls(c, SUBJECT, Confidence.INFERRED, "exact-member", 1);
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(snapshotPath.getParent());
        new GraphSnapshotStore().save(snapshotPath, b.build());
    }

    @Test
    void malformedPackingOverrideSurfacesWarningInServedPackingEvidence(@TempDir Path root) throws Exception {
        indexTruncatingSubject(root);
        // A negative role weight is malformed → DEFAULT-for-value + a CLOSED packing.malformed_settings code.
        Files.writeString(root.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  packing:\n    roleWeights:\n      role.service: -5\n");
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        PackingEvidence ev = packet.packingEvidence().get("callers");
        assertThat(ev).isNotNull();
        // The CLOSED packing warning reached the SERVED packet (not just the unit loader).
        assertThat(ev.configWarnings()).containsExactly(PackingCodes.MALFORMED_SETTINGS);
        // Malformed → DEFAULT (neutral) weights → the override did NOT take effect: no role-attributable retain.
        assertThat(ev.scoreBasis()).doesNotContain("role");
    }

    @Test
    void unknownPackingKeySurfacesUnknownKeyWarningInServedPackingEvidence(@TempDir Path root)
            throws Exception {
        indexTruncatingSubject(root);
        Files.writeString(root.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  packing:\n    bogusKey: 5\n");
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        assertThat(packet.packingEvidence().get("callers").configWarnings())
                .containsExactly(PackingCodes.UNKNOWN_KEY);
    }

    @Test
    void validPackingOverrideHasNoWarningAndIsApplied(@TempDir Path root) throws Exception {
        indexTruncatingSubject(root);
        // A valid roleWeights override bumps role.service so the last-sorting zS caller is RETAINED.
        Files.writeString(root.resolve("retrieval-profile.yml"),
                "pluginSettings:\n  packing:\n    roleWeights:\n      role.service: 20000\n");
        FixContextPacket packet = service.assemble(root, SUBJECT, new GraphSnapshotStore());
        PackingEvidence ev = packet.packingEvidence().get("callers");
        assertThat(ev.configWarnings()).isEmpty();
        // The override was APPLIED (not silently dropped): role contributed to the basis + zS is retained.
        assertThat(ev.scoreBasis()).contains("role");
        assertThat(packet.callers().neighbors().stream().map(FixContextPacket.Neighbor::targetId))
                .contains("java.method:com.example.zS#x()");
    }
}
