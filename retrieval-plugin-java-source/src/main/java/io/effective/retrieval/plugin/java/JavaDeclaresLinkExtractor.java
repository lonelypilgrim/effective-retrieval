package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 075 — emits a {@code declares} link from each Java type artifact to every member it
 * declares ({@code java.method}/{@code java.constructor}/{@code java.field}/{@code java.enum_constant}/
 * {@code java.record_component}/{@code java.annotation_member}), so a class's methods and fields are
 * navigable from the class via {@code describe_artifact_structure} relationships, {@code traverse},
 * and {@code impact}.
 *
 * <p>The relationship is read from each member's {@code containingType} field (the enclosing type
 * FQN, populated by {@link JavaDeclarationArtifactFactory}) and matched against the type artifacts
 * indexed by their FQN ({@link Artifact#qualifiedName()}). A member whose {@code containingType} maps
 * to no extracted type artifact is skipped (FR-003). EXACT confidence — this is a syntactic
 * containment fact; evidence reuses the member's own source location + 1-based line.
 */
public final class JavaDeclaresLinkExtractor implements LinkExtractor {

    static final String LINK_TYPE = "declares";
    private static final String PRODUCER = "java-source";
    private static final String GENERATION_ID = "graph-1";
    /** The pre-338 placeholder emitted when no line was ever located. Kept so no served span moves. */
    private static final int PLACEHOLDER_LINE = 1;

    private static final Set<String> TYPE_KINDS = Set.of(
            "java.class", "java.interface", "java.enum", "java.record", "java.annotation");
    private static final Set<String> MEMBER_KINDS = Set.of(
            "java.method", "java.constructor", "java.field",
            "java.enum_constant", "java.record_component", "java.annotation_member");

    @Override
    public List<Link> extract(LinkContext context) {
        List<Artifact> artifacts = context.artifacts();
        if (artifacts == null || artifacts.isEmpty()) {
            return List.of();
        }
        Map<String, Artifact> typesByFqn = new HashMap<>();
        for (Artifact artifact : artifacts) {
            if (TYPE_KINDS.contains(artifact.kind()) && artifact.qualifiedName() != null) {
                // First-wins on duplicate FQN (mirrors upstream id-dedup determinism).
                typesByFqn.putIfAbsent(artifact.qualifiedName(), artifact);
            }
        }
        if (typesByFqn.isEmpty()) {
            return List.of();
        }
        List<Link> links = new ArrayList<>();
        for (Artifact member : artifacts) {
            if (!MEMBER_KINDS.contains(member.kind())) {
                continue;
            }
            Object containing = member.fields().get(JavaArtifactFields.CONTAINING_TYPE);
            if (!(containing instanceof String typeFqn) || typeFqn.isBlank()) {
                continue;
            }
            Artifact type = typesByFqn.get(typeFqn);
            if (type == null) {
                continue; // FR-003: member of a non-extracted type — skip silently.
            }
            links.add(buildLink(type, member));
        }
        return links;
    }

    private static Link buildLink(Artifact type, Artifact member) {
        // Feature 338: two constructions, selected by whether the member actually located a line.
        // When it did, that line starts the member declaration — a real position, but not a bound on
        // the declares fact, so PARTIAL_LINE. When it did not, the 1 below is the pre-338 placeholder
        // for a position nobody found; it is emitted unchanged (no served span moves), and
        // PARTIAL_LINE would still claim the file was localised to a line, which it was not.
        Integer line = locatedFirstLine(member);
        Evidence evidence;
        if (line != null) {
            evidence = new Evidence(PRODUCER, member.sourceLocation(), line, line, "",
                    "Type declares member", Confidence.EXACT, EvidencePrecision.PARTIAL_LINE);
        } else {
            evidence = new Evidence(PRODUCER, member.sourceLocation(), PLACEHOLDER_LINE,
                    PLACEHOLDER_LINE, "", "Type declares member", Confidence.EXACT,
                    EvidencePrecision.FILE_LEVEL);
        }
        String linkId = type.id() + ":" + LINK_TYPE + ":" + member.id();
        String reason = type.id() + " declares " + member.id();
        return new Link(linkId, type.id(), member.id(), LINK_TYPE, Confidence.EXACT, reason,
                Map.of(), PRODUCER, GENERATION_ID, List.of(evidence));
    }

    /**
     * The member's first located evidence line, or {@code null} when nothing was ever located.
     *
     * <p>Feature 338: this used to collapse both cases into {@code 1}, which is why the caller could
     * not tell them apart. The two are different facts and now get different declarations.
     */
    private static Integer locatedFirstLine(Artifact member) {
        if (member.evidence() == null || member.evidence().isEmpty()) {
            return null;
        }
        return member.evidence().get(0).lineStart();
    }
}
