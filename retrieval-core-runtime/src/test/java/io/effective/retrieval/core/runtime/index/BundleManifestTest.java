package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T005: verifies BundleManifest record structure, constants, and JSON round-trip.
 */
class BundleManifestTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void envelopeVersionConstantIsCorrect() {
        assertThat(BundleManifest.ENVELOPE_VERSION).isEqualTo("graph-snapshot.v1");
    }

    @Test
    void recordCarriesAllFields() {
        BundleManifest manifest = new BundleManifest(
                "graph-snapshot.v1",
                "gen-abc",
                "profile-hash-xyz",
                "sha256hex",
                List.of("lucene/artifacts/_0.cfe", "lucene/artifacts/_0.cfs", "lucene/artifacts/_0.si",
                        "lucene/artifacts/segments_1")
        );
        assertThat(manifest.envelopeVersion()).isEqualTo("graph-snapshot.v1");
        assertThat(manifest.generationId()).isEqualTo("gen-abc");
        assertThat(manifest.profileHash()).isEqualTo("profile-hash-xyz");
        assertThat(manifest.sha256()).isEqualTo("sha256hex");
        assertThat(manifest.members()).containsExactly(
                "lucene/artifacts/_0.cfe", "lucene/artifacts/_0.cfs", "lucene/artifacts/_0.si",
                "lucene/artifacts/segments_1"
        );
    }

    @Test
    void membersIsOrdered() {
        List<String> members = List.of("b", "a", "c");
        BundleManifest manifest = new BundleManifest("graph-snapshot.v1", "gen-1", "ph", "sha", members);
        // Order is preserved as given — the caller controls order
        assertThat(manifest.members()).containsExactly("b", "a", "c");
    }

    @Test
    void jsonRoundTripFieldExact() throws Exception {
        BundleManifest original = new BundleManifest(
                "graph-snapshot.v1",
                "gen-roundtrip",
                "profile-hash-roundtrip",
                "abcdef1234567890",
                List.of("graph-snapshot.json", "index-manifest.json")
        );
        String json = MAPPER.writeValueAsString(original);
        BundleManifest deserialized = MAPPER.readValue(json, BundleManifest.class);

        assertThat(deserialized.envelopeVersion()).isEqualTo(original.envelopeVersion());
        assertThat(deserialized.generationId()).isEqualTo(original.generationId());
        assertThat(deserialized.profileHash()).isEqualTo(original.profileHash());
        assertThat(deserialized.sha256()).isEqualTo(original.sha256());
        assertThat(deserialized.members()).isEqualTo(original.members());
    }

    @Test
    void jsonRoundTripPreservesFieldNames() throws Exception {
        BundleManifest manifest = new BundleManifest(
                "graph-snapshot.v1", "gen-1", "ph-1", "sha-1", List.of("member1")
        );
        String json = MAPPER.writeValueAsString(manifest);

        assertThat(json).contains("\"envelopeVersion\"");
        assertThat(json).contains("\"generationId\"");
        assertThat(json).contains("\"profileHash\"");
        assertThat(json).contains("\"sha256\"");
        assertThat(json).contains("\"members\"");
    }

    @Test
    void emptyMembersListRoundTrips() throws Exception {
        BundleManifest manifest = new BundleManifest("graph-snapshot.v1", "gen-empty", "ph", "sha", List.of());
        String json = MAPPER.writeValueAsString(manifest);
        BundleManifest deserialized = MAPPER.readValue(json, BundleManifest.class);
        assertThat(deserialized.members()).isEmpty();
    }
}
