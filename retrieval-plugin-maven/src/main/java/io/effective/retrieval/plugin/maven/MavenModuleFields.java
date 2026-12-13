package io.effective.retrieval.plugin.maven;

/**
 * Feature 155 — the {@code build.maven.module} artifact field-key constants + the link-id helper.
 *
 * <p>The field keys are the contract between the extractor (which mints them), the Lucene round-trip (which
 * persists them via explicit keys — gated on the {@link #MODULE_PATH} marker, the 154 pattern), and the
 * architecture spine (which reads them off the served artifact). {@link #MODULE_PATH} is the always-present
 * marker key; {@link #PARENT_GA} is null when the pom has no {@code <parent>}.
 */
final class MavenModuleFields {

    static final String GROUP_ID = "groupId";
    static final String ARTIFACT_ID = "artifactId";
    static final String VERSION = "version";
    static final String PACKAGING = "packaging";
    static final String MODULE_PATH = "modulePath";
    static final String PARENT_GA = "parentGa";
    static final String REACTOR_ROOT = "reactorRoot";
    static final String VERSION_LITERAL = "versionLiteral";

    /** The {@code "root"} sentinel the {@code Artifact} constructor coerces a blank module to (G5). */
    static final String ROOT_SENTINEL = "root";

    private MavenModuleFields() {
    }

    /**
     * The established {@code <sourceId>:<type>:<targetId>} link-id grammar (the {@code WebHandledByLinkExtractor}
     * precedent) — NO scope/classifier/version segment, exactly ONE id per unique reactor GA pair per type,
     * stable + walk-order-independent (G4).
     */
    static String linkId(String sourceId, String type, String targetId) {
        return sourceId + ":" + type + ":" + targetId;
    }
}
