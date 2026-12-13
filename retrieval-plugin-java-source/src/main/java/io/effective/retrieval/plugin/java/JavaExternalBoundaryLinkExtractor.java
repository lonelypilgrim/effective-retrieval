package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Feature 348 (ROADMAP #185) - the usage channel: one {@code exits_repository} edge per (in-tree
 * type, external FQN), minted from the declared-type fields the extractor already stores.
 *
 * <h2>Why the edge runs from the declaring TYPE</h2>
 *
 * The row framed this as a call leaving the repository, and a call's receiver type is only known
 * during link extraction, after the boundary record it would point at has to exist. Node and edge
 * would then derive from different information and could disagree about what exists.
 *
 * <p>A member's declared type is different: it is written in the source, stored on the artifact, and
 * needs no receiver-typing inference at all. Attributing it to the member's declaring type says the
 * true thing, that this type's <b>surface</b> reaches outside the repository, and it puts the
 * boundary exactly one {@code declares} hop from any of that type's methods. That is what makes the
 * recovered chain three hops rather than four: a method reaches its declaring type through the
 * {@code declares} edge the graph already carries, the type reaches the boundary record through this
 * edge, and the boundary record reaches the in-tree implementor through that implementor's own
 * {@code implements} edge.
 *
 * <h2>What it deliberately does not do</h2>
 *
 * No edge is minted toward an in-tree implementor at any arity. Feature 274 retired the
 * extraction-time single-implementor redirect, and that holds at the boundary exactly as it holds in
 * the interior. Arity is read off the graph with a walk filtered to {@code extends}/{@code
 * implements}; an unfiltered walk also returns these edges' sources, which are not subtypes.
 *
 * <p>No diagnostic either. A member's declared type is reported by nothing today - {@code
 * java.external_dependency_target} is a CALL-SITE code and this extractor never looks at a call - so
 * attaching a refusal here would state a false provenance, and a fresh code would emit one
 * diagnostic per unqualifiable member type across a whole corpus. Usage-channel outcomes are
 * recorded in the census only.
 */
public final class JavaExternalBoundaryLinkExtractor implements LinkExtractor {

    private static final String PRODUCER = "java-source";
    private static final String GENERATION_ID = "graph-1";
    /** The pre-338 placeholder, emitted only where nothing was ever located. */
    private static final int PLACEHOLDER_LINE = 1;

    /**
     * Deterministic site order: the earliest reference within a type wins the edge's evidence, so
     * five positions naming one external type produce one edge whose evidence names a stated site
     * rather than whichever one the iteration happened to reach first.
     */
    private static final Comparator<ExternalTypeReferences.Reference> SITE_ORDER = Comparator
            .comparing((ExternalTypeReferences.Reference site) ->
                    site.sourcePath() == null ? "" : site.sourcePath())
            .thenComparing(site -> site.line() == null ? Integer.MAX_VALUE : site.line())
            .thenComparing(ExternalTypeReferences.Reference::position)
            .thenComparing(ExternalTypeReferences.Reference::written);

    @Override
    public List<Link> extract(LinkContext context) {
        List<Artifact> artifacts = context.artifacts();
        if (artifacts == null || artifacts.isEmpty()) {
            return List.of();
        }
        // Feature 348: a boundary record that names something this repository DOES declare is
        // removed from the union by the platform's shadowing rule. Applying the SAME rule here means
        // no edge is ever minted toward a target the graph will not keep — the alternative is a
        // correct graph reported through a `dangling_link_dropped` diagnostic per dropped LINK — not
        // per name, which understates it — and that reads like a defect while not being one.
        java.util.Map<String, java.util.Set<String>> declaredNames =
                io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing.declaredNames(artifacts);
        Set<String> boundaryIds = artifacts.stream()
                .filter(artifact -> JavaExternalBoundaryFields.KIND.equals(artifact.kind()))
                .filter(artifact -> !io.effective.retrieval.core.api.model.PlaceholderArtifactShadowing
                        .isShadowed(artifact, declaredNames))
                .map(Artifact::id)
                .collect(Collectors.toUnmodifiableSet());
        if (boundaryIds.isEmpty()) {
            return List.of();
        }

        Map<String, ExternalTypeReferences.Reference> earliest = new LinkedHashMap<>();
        for (ExternalTypeReferences.Reference reference
                : ExternalTypeReferences.from(artifacts).references()) {
            if (!reference.mints()
                    || !ExternalTypeReferences.CHANNEL_USAGE.equals(reference.channel())) {
                continue;
            }
            String targetId = JavaExternalBoundaryFields.idOf(reference.fullyQualifiedName());
            // An edge is minted ONLY toward a record that exists, so no target can dangle.
            if (!boundaryIds.contains(targetId)) {
                continue;
            }
            String key = reference.declaringType().id() + " " + targetId;
            earliest.merge(key, reference, JavaExternalBoundaryLinkExtractor::earlier);
        }

        List<Link> links = new ArrayList<>(earliest.size());
        earliest.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> links.add(link(entry.getValue())));
        return List.copyOf(links);
    }

    private static ExternalTypeReferences.Reference earlier(ExternalTypeReferences.Reference left,
            ExternalTypeReferences.Reference right) {
        return SITE_ORDER.compare(left, right) <= 0 ? left : right;
    }

    private static Link link(ExternalTypeReferences.Reference site) {
        String sourceId = site.declaringType().id();
        String targetId = JavaExternalBoundaryFields.idOf(site.fullyQualifiedName());
        String reason = sourceId + " " + JavaExternalBoundaryFields.EXITS_REPOSITORY + " "
                + site.fullyQualifiedName() + " (" + site.position() + "; " + site.outcome() + ")";
        Integer line = site.line();
        Evidence evidence = line != null
                ? new Evidence(PRODUCER, site.sourcePath(), line, line, "", reason,
                        Confidence.INFERRED, EvidencePrecision.PARTIAL_LINE)
                : new Evidence(PRODUCER, site.sourcePath(), PLACEHOLDER_LINE, PLACEHOLDER_LINE, "",
                        reason, Confidence.INFERRED, EvidencePrecision.FILE_LEVEL);
        return new Link(sourceId + ":" + JavaExternalBoundaryFields.EXITS_REPOSITORY + ":" + targetId,
                sourceId, targetId, JavaExternalBoundaryFields.EXITS_REPOSITORY,
                // INFERRED, not EXACT: the declared type is an exact source fact, but the target node
                // is synthesised from a name and nothing read the external declaration. The same
                // posture the bytecode-confirmed inheritance edges take, and for the same reason.
                Confidence.INFERRED, reason,
                Map.of(JavaInheritanceLinkExtractor.PROVENANCE,
                        JavaInheritanceLinkExtractor.EXTERNAL_BOUNDARY_PROVENANCE + ":" + site.outcome()),
                PRODUCER, GENERATION_ID, List.of(evidence));
    }
}
