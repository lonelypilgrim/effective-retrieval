package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 512 (T002, FR-001): {@link SourceLocationDeriver#served(Artifact)} is the one rule both
 * {@code get_artifact} and {@code impact}'s {@code originLocation} use: primary evidence first, then the
 * flat sourceLocation string, then UNKNOWN/NONE. ({@link Artifact} requires evidence, so the empty-evidence
 * branch is defensive only.)
 */
class SourceLocationDeriverServedTest {

    @Test
    void artifactWithEvidence_isDerivedFromPrimaryEvidence() {
        Evidence ev = new Evidence("p", "src/main/java/com/acme/inventory/InventoryService.java", 12, 40,
                "s", "r", Confidence.EXACT);
        Artifact a = artifact("com/acme/inventory/InventoryService.java:L1-L2", List.of(ev));

        SourceLocation served = SourceLocationDeriver.served(a);

        assertThat(served).isEqualTo(SourceLocationDeriver.derive(a));
        assertThat(served).isEqualTo(new SourceLocation("src/main/java/com/acme/inventory/InventoryService.java",
                12, 40, RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE));
    }

    @Test
    void evidenceWithoutUsablePath_isDerivedFromTheSourceLocationString() {
        Evidence ev = new Evidence("p", null, 3, 9, "s", "r", Confidence.EXACT);
        Artifact a = artifact("src/main/java/com/acme/inventory/InventoryDao.java:L7-L19", List.of(ev));

        SourceLocation served = SourceLocationDeriver.served(a);

        assertThat(served).isEqualTo(new SourceLocation("src/main/java/com/acme/inventory/InventoryDao.java",
                7, 19, RangePrecision.DERIVED_FROM_SOURCE_LOCATION, CoordinateSource.SOURCE_LOCATION_STRING));
    }

    @Test
    void noUsablePathAnywhere_isUnknownNone() {
        Evidence ev = new Evidence("p", "unknown", null, null, "s", "r", Confidence.EXACT);
        Artifact a = artifact("", List.of(ev));

        assertThat(SourceLocationDeriver.served(a)).isEqualTo(
                new SourceLocation(null, null, null, RangePrecision.UNKNOWN, CoordinateSource.NONE));
    }

    @Test
    void evidenceWithUnknownSentinelPath_fallsThroughToTheString() {
        Evidence ev = new Evidence("p", "unknown", 3, 9, "s", "r", Confidence.EXACT);
        Artifact a = artifact("src/main/java/com/acme/inventory/Inventory.java", List.of(ev));

        assertThat(SourceLocationDeriver.served(a)).isEqualTo(new SourceLocation(
                "src/main/java/com/acme/inventory/Inventory.java", null, null, RangePrecision.FILE_ONLY,
                CoordinateSource.SOURCE_LOCATION_STRING));
    }

    private static Artifact artifact(String sourceLocation, List<Evidence> evidence) {
        return new Artifact("java.class:com.acme.inventory.InventoryService", "java.class", "root",
                "InventoryService", "com.acme.inventory.InventoryService", "summary", "searchable",
                sourceLocation, Map.of(), "p", "gen-1", evidence);
    }
}
