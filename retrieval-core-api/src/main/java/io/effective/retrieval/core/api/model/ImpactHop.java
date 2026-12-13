package io.effective.retrieval.core.api.model;

/**
 * One {@code impact} dependent. Feature 411 (FR-007): {@code viaMember} is the declared member of a
 * rolled-up type origin through which this hop was reached, or {@code null} when it was reached
 * through the origin itself (blank normalizes to {@code null}).
 */
public record ImpactHop(
        String artifactId,
        String artifactKind,
        String name,
        int hopDistance,
        String linkType,
        String sourceLocation,
        Confidence confidence,
        String viaMember,
        java.util.List<String> linkSites,
        java.util.List<String> linkMembers,
        // Feature 529: the crossed link's served fields (LinkFieldProjection), or null when it has none.
        java.util.Map<String, Object> linkFields,
        // Feature 531 (FR-006): the origins reaching this row at its smallest distance, ascending; null in single-
        // origin mode, so every single-origin row keeps its bytes.
        java.util.List<String> reachedFrom
) {
    public ImpactHop {
        artifactId = defaultString(artifactId);
        artifactKind = defaultString(artifactKind);
        name = defaultString(name);
        if (hopDistance < 1) {
            throw new IllegalArgumentException("hopDistance must be positive");
        }
        linkType = linkType == null || linkType.isBlank() ? "unknown" : linkType.trim();
        sourceLocation = sourceLocation == null || sourceLocation.isBlank() ? null : sourceLocation.trim();
        confidence = confidence == null ? Confidence.HEURISTIC : confidence;
        viaMember = viaMember == null || viaMember.isBlank() ? null : viaMember.trim();
        // Feature 490 (research R6): the crossed link's site kinds, when it carried any. Null otherwise, so the
        // renderers write the key only for such rows and every other row keeps its bytes.
        linkSites = linkSites == null || linkSites.isEmpty() ? null : java.util.List.copyOf(linkSites);
        // Feature 492 (research R5): the dependent's members holding the crossed link's sites; null otherwise.
        linkMembers = linkMembers == null || linkMembers.isEmpty() ? null : java.util.List.copyOf(linkMembers);
        // Feature 529: insertion order is the declared order, so the copy keeps it; empty normalizes to null.
        linkFields = linkFields == null || linkFields.isEmpty() ? null
                : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(linkFields));
        reachedFrom = reachedFrom == null || reachedFrom.isEmpty() ? null : java.util.List.copyOf(reachedFrom);
    }

    /** Feature 531: back-compat 11-arg constructor (the prior canonical signature); no {@code reachedFrom}. */
    public ImpactHop(
            String artifactId,
            String artifactKind,
            String name,
            int hopDistance,
            String linkType,
            String sourceLocation,
            Confidence confidence,
            String viaMember,
            java.util.List<String> linkSites,
            java.util.List<String> linkMembers,
            java.util.Map<String, Object> linkFields
    ) {
        this(artifactId, artifactKind, name, hopDistance, linkType, sourceLocation, confidence, viaMember, linkSites,
                linkMembers, linkFields, null);
    }

    /** Feature 531: a copy of this row carrying the origins that reach it at its distance. */
    public ImpactHop withReachedFrom(java.util.List<String> reachedFrom) {
        return new ImpactHop(artifactId, artifactKind, name, hopDistance, linkType, sourceLocation, confidence,
                viaMember, linkSites, linkMembers, linkFields, reachedFrom);
    }

    /** Feature 529: back-compat 10-arg constructor (the prior canonical signature); no served link fields. */
    public ImpactHop(
            String artifactId,
            String artifactKind,
            String name,
            int hopDistance,
            String linkType,
            String sourceLocation,
            Confidence confidence,
            String viaMember,
            java.util.List<String> linkSites,
            java.util.List<String> linkMembers
    ) {
        this(artifactId, artifactKind, name, hopDistance, linkType, sourceLocation, confidence, viaMember, linkSites,
                linkMembers, null);
    }

    public ImpactHop(
            String artifactId,
            String artifactKind,
            String name,
            int hopDistance,
            String linkType,
            String sourceLocation,
            Confidence confidence,
            String viaMember,
            java.util.List<String> linkSites
    ) {
        this(artifactId, artifactKind, name, hopDistance, linkType, sourceLocation, confidence, viaMember, linkSites,
                null);
    }

    public ImpactHop(
            String artifactId,
            String artifactKind,
            String name,
            int hopDistance,
            String linkType,
            String sourceLocation,
            Confidence confidence,
            String viaMember
    ) {
        this(artifactId, artifactKind, name, hopDistance, linkType, sourceLocation, confidence, viaMember, null,
                null);
    }

    public ImpactHop(
            String artifactId,
            String artifactKind,
            String name,
            int hopDistance,
            String linkType,
            String sourceLocation,
            Confidence confidence
    ) {
        this(artifactId, artifactKind, name, hopDistance, linkType, sourceLocation, confidence, null);
    }

    public ImpactHop(
            String artifactId,
            String artifactKind,
            String name,
            int hopDistance,
            String linkType,
            String sourceLocation
    ) {
        this(artifactId, artifactKind, name, hopDistance, linkType, sourceLocation, Confidence.HEURISTIC);
    }

    private static String defaultString(String value) {
        return value == null ? "" : value.trim();
    }
}
