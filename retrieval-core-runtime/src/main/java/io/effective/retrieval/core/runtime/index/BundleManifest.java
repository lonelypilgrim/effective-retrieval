package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import java.util.List;

/**
 * Bundle-manifest record written as the last entry of a {@code graph-snapshot.v1} bundle archive.
 *
 * <p>Fields:
 * <ul>
 *   <li>{@code envelopeVersion} — always {@link #ENVELOPE_VERSION} (see {@link io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions#GRAPH_SNAPSHOT_V1}).</li>
 *   <li>{@code generationId} — the index generation the bundle was built from.</li>
 *   <li>{@code profileHash} — the exporting project's resolved profileHash at export time (FR-018).</li>
 *   <li>{@code sha256} — SHA-256 hex digest over the archive byte-stream in FR-015 member order
 *       (sorted Lucene paths → {@code graph-snapshot.json} → {@code index-manifest.json};
 *       {@code bundle-manifest.json} excluded from the digest).</li>
 *   <li>{@code members} — ordered list of non-bundle-manifest archive entry names included in
 *       the digest (lexicographically-sorted Lucene paths first).</li>
 * </ul>
 *
 * @since 094
 */
public record BundleManifest(
        String envelopeVersion,
        String generationId,
        String profileHash,
        String sha256,
        List<String> members
) {
    /** Supported envelope version. A bundle with any other value is rejected on import. */
    public static final String ENVELOPE_VERSION = GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1;

    /** Archive entry name of this manifest within the bundle. */
    public static final String ENTRY_NAME = "bundle-manifest.json";

    @JsonCreator
    public BundleManifest(
            @JsonProperty("envelopeVersion") String envelopeVersion,
            @JsonProperty("generationId") String generationId,
            @JsonProperty("profileHash") String profileHash,
            @JsonProperty("sha256") String sha256,
            @JsonProperty("members") List<String> members
    ) {
        this.envelopeVersion = envelopeVersion;
        this.generationId = generationId;
        this.profileHash = profileHash;
        this.sha256 = sha256;
        this.members = members == null ? List.of() : List.copyOf(members);
    }
}
