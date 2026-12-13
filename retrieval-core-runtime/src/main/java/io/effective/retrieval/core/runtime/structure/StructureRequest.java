package io.effective.retrieval.core.runtime.structure;

/**
 * Bounded request for {@code describe_artifact_structure} (Feature 058). All
 * limits default to the contract values (contracts/surface-and-spi.md §1); a
 * non-positive limit is treated as "unset" and replaced with the default so the
 * MCP/CLI surfaces can pass {@code 0} for an omitted optional.
 */
public record StructureRequest(
        String artifactId,
        int maxSections,
        int maxItemsPerSection,
        int maxOutgoingLinks,
        int maxIncomingLinks,
        int maxResponseSize,
        boolean includeRelationships
) {
    public static final int DEFAULT_MAX_SECTIONS = 20;
    public static final int DEFAULT_MAX_ITEMS_PER_SECTION = 50;
    public static final int DEFAULT_MAX_OUTGOING_LINKS = 50;
    public static final int DEFAULT_MAX_INCOMING_LINKS = 50;
    public static final int DEFAULT_MAX_RESPONSE_SIZE = 32 * 1024;

    public StructureRequest {
        maxSections = positiveOrDefault(maxSections, DEFAULT_MAX_SECTIONS);
        maxItemsPerSection = positiveOrDefault(maxItemsPerSection, DEFAULT_MAX_ITEMS_PER_SECTION);
        maxOutgoingLinks = positiveOrDefault(maxOutgoingLinks, DEFAULT_MAX_OUTGOING_LINKS);
        maxIncomingLinks = positiveOrDefault(maxIncomingLinks, DEFAULT_MAX_INCOMING_LINKS);
        maxResponseSize = positiveOrDefault(maxResponseSize, DEFAULT_MAX_RESPONSE_SIZE);
    }

    /** Request for {@code artifactId} with all contract defaults. */
    public static StructureRequest of(String artifactId) {
        return new StructureRequest(artifactId, DEFAULT_MAX_SECTIONS, DEFAULT_MAX_ITEMS_PER_SECTION,
                DEFAULT_MAX_OUTGOING_LINKS, DEFAULT_MAX_INCOMING_LINKS, DEFAULT_MAX_RESPONSE_SIZE, true);
    }

    public StructureRequest withMaxSections(int value) {
        return new StructureRequest(artifactId, value, maxItemsPerSection, maxOutgoingLinks, maxIncomingLinks,
                maxResponseSize, includeRelationships);
    }

    public StructureRequest withMaxItemsPerSection(int value) {
        return new StructureRequest(artifactId, maxSections, value, maxOutgoingLinks, maxIncomingLinks,
                maxResponseSize, includeRelationships);
    }

    public StructureRequest withMaxOutgoingLinks(int value) {
        return new StructureRequest(artifactId, maxSections, maxItemsPerSection, value, maxIncomingLinks,
                maxResponseSize, includeRelationships);
    }

    public StructureRequest withMaxIncomingLinks(int value) {
        return new StructureRequest(artifactId, maxSections, maxItemsPerSection, maxOutgoingLinks, value,
                maxResponseSize, includeRelationships);
    }

    public StructureRequest withMaxResponseSize(int value) {
        return new StructureRequest(artifactId, maxSections, maxItemsPerSection, maxOutgoingLinks, maxIncomingLinks,
                value, includeRelationships);
    }

    public StructureRequest withIncludeRelationships(boolean value) {
        return new StructureRequest(artifactId, maxSections, maxItemsPerSection, maxOutgoingLinks, maxIncomingLinks,
                maxResponseSize, value);
    }

    private static int positiveOrDefault(int value, int fallback) {
        return value > 0 ? value : fallback;
    }
}
