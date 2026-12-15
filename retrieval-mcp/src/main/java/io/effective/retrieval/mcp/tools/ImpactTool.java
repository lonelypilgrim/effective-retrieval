package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.DiffSeedRequest;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.api.output.ImpactOriginsProjection;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.NegativeClaimPostureFold;
import io.effective.retrieval.core.runtime.structure.CompletenessPayload;
import io.effective.retrieval.core.runtime.structure.CompletenessViewMapper;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class ImpactTool {
    private final McpRetrievalFacade facade;

    public ImpactTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "impact";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("impact",
                // Feature 177 (FR-001/data-model §2): one discriminating sentence (break/affected keywords).
                "Report what could break by listing the reverse-dependency callers affected if a given "
                        + "artifact changes.",
                "mcp/tools/impact.schema.json", "mcp/tools/impact.schema.json",
                65536, "FAST", List.of(), List.of("impact-analysis", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public ImpactResult handle(Map<String, Object> input) {
        return facade.impact(parse(input));
    }

    public static ImpactQuery parse(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        RetrievalControls defaults = RetrievalControls.defaults();
        // Feature 179 (US5/FR-038): STANDARD (the single default) is a documented NO-OP for impact, but an
        // UNKNOWN detailLevel VALUE is still rejected (no silent fallback). Absent-arg behavior is
        // byte-identical to the legacy projection path (STANDARD ⇄ legacy CONCISE no-op).
        DetailLevel detailLevel = DetailLevel.parse(string(values, "detailLevel"));
        RetrievalControls controls = new RetrievalControls(
                defaults.minScore(),
                integer(values, "maxResults", defaults.maxResults()),
                integer(values, "maxResponseSize", defaults.maxResponseSize()),
                defaults.maxHops(),
                integer(values, "maxDepth", defaults.maxDepth()),
                defaults.bm25MaxCandidates(),
                defaults.includeLowConfidence(),
                Set.of(),
                Set.of(),
                detailLevel)
                // Feature 287: opt-in to the `lexical.` cross-tier link tier (default false).
                .withIncludeLexical(bool(values, "includeLexical", false))
                // Feature 343 (FR-005/FR-006): the two calls-facet widens. Default false on BOTH — the
                // filters are on, the widens are off, and the SERVED default is the contract (no repeat
                // of the graphExpand record-vs-schema split).
                .withIncludeMentions(bool(values, "includeMentions", false))
                .withIncludeMay(bool(values, "includeMay", false))
                // Feature 490 (FR-013a): admit links marked defaultWalk=exclude (import-only references).
                .withIncludeImportOnly(bool(values, "includeImportOnly", false));
        return query(values, controls);
    }

    /**
     * Feature 531 (FR-001, D9): exactly one origin mode. {@code artifactId} alone is today's call; {@code artifactIds}
     * and {@code seedsFromDiff: true} are the new modes. No mode, two modes, or a diff argument without
     * {@code seedsFromDiff} is a {@code modeConflict}, refused before any git work. A malformed id list or path
     * list is carried as one blank entry, so the read model refuses it with its own code.
     */
    static ImpactQuery query(Map<String, Object> values, RetrievalControls controls) {
        String artifactId = string(values, "artifactId");
        String cursor = string(values, "cursor");
        boolean hasIds = values.get("artifactIds") != null;
        boolean fromDiff = bool(values, "seedsFromDiff", false);
        boolean diffArguments = values.get("baseRef") != null || values.get("headRef") != null
                || values.get("diffPaths") != null;
        int modes = (artifactId != null ? 1 : 0) + (hasIds ? 1 : 0) + (fromDiff ? 1 : 0);
        if (modes == 1 && artifactId != null && !diffArguments) {
            return new ImpactQuery(artifactId, controls, cursor);
        }
        boolean conflict = modes != 1 || (diffArguments && !fromDiff);
        List<String> ids = hasIds ? strings(values.get("artifactIds")) : null;
        DiffSeedRequest diff = fromDiff ? new DiffSeedRequest(string(values, "baseRef"), string(values, "headRef"),
                values.get("diffPaths") == null ? null : strings(values.get("diffPaths"))) : null;
        return new ImpactQuery(artifactId, ids, diff, conflict, controls, cursor);
    }

    /** A JSON array of strings; anything else is one blank entry, which the read model refuses. */
    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of("");
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object element : list) {
            if (!(element instanceof String text)) {
                return List.of("");
            }
            out.add(text);
        }
        return out;
    }

    /**
     * Back-compat overload: no registry, so the completeness block carries no {@code posture}. Prefer
     * {@link #toPayload(ImpactResult, EdgeTypeRegistry)} on any served path — omitting the posture there
     * would silently drop the half of the block that says whether an empty result may be read as an
     * absence.
     */
    public static Map<String, Object> toPayload(ImpactResult result) {
        return toPayload(result, null);
    }

    /**
     * Feature 130 US2 (T027): the compact JSON payload for {@code impact}. Each impacted hop is the
     * uniform {@link ArtifactRefFactory} reference ({@code id}/{@code name}/{@code kind}/{@code location}/
     * {@code confidence}) — built from the hop's flat {@code sourceLocation} string — with the
     * traversal-specific {@code hopDistance}/{@code linkType} appended. The constant per-hop fields
     * (kind, confidence, linkType, …) are left for the serializer to hoist into {@code impactedDefaults}.
     *
     * <p>Feature 339: prefixed by the {@code completeness} block when the result is empty and/or a bound
     * fired.
     */
    public static Map<String, Object> toPayload(ImpactResult result, EdgeTypeRegistry registry) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (result.origins() != null) {
            // Feature 531 (D4): a multi-origin or diff-seeded reply, refusals included, leads with originCap,
            // origins and diff in place of originArtifactId/originLocation.
            payload.putAll(ImpactOriginsProjection.fields(result.origins()));
        } else {
            payload.put("originArtifactId", result.originArtifactId());
            // Feature 512 (FR-001/FR-002): the subject's own location, in the same null-omitting shape as every
            // row's location. Present on a resolved subject only, so an unresolved reply keeps its bytes.
            if (result.originLocation() != null) {
                payload.put("originLocation", ArtifactRefFactory.location(result.originLocation()));
            }
        }

        // Feature 339 (FR-005): the completeness block sits immediately before the row list, so an agent
        // reading keys in order cannot reach a row without having seen whether the rows are the whole
        // answer. impact's type scope is ALL registered types — the surface passes no link-type filter
        // (ImpactTool.handle below builds RetrievalControls with Set.of(), and ImpactReadModel documents
        // the traversal as unrestricted), so the scope is the registry's full vocabulary.
        Map<String, Object> completeness = CompletenessPayload.of(CompletenessViewMapper.toView(
                result.impacted().isEmpty(),
                impactBounds(result),
                registry == null ? null : NegativeClaimPostureFold.merge(registry, registry.knownTypes())));
        if (completeness != null) {
            payload.put("completeness", completeness);
        }

        List<Map<String, Object>> impacted = new ArrayList<>();
        for (ImpactHop hop : result.impacted()) {
            Map<String, Object> ref = ArtifactRefFactory.compactRefFromSourceLocation(
                    hop.artifactId(), hop.name(), null, hop.artifactKind(),
                    hop.sourceLocation(), hop.confidence());
            ref.put("hopDistance", hop.hopDistance());
            ref.put("linkType", hop.linkType());
            // Feature 411 (FR-007): the declared member a type-origin hop was reached through. Written
            // only when present, so a row reached through the origin itself keeps its bytes.
            if (hop.viaMember() != null) {
                ref.put("viaMember", hop.viaMember());
            }
            // Feature 490 (R6): the site kinds of the link this row crossed, only when it carried any.
            if (hop.linkSites() != null) {
                ref.put("linkSites", hop.linkSites());
            }
            // Feature 492 (R5): the dependent's members holding the crossed link's sites, only when it carried any.
            if (hop.linkMembers() != null) {
                ref.put("linkMembers", hop.linkMembers());
            }
            // Feature 529: the crossed link's plugin-declared fields, keyed last, only on a row that has them.
            if (hop.linkFields() != null) {
                ref.put("linkFields", hop.linkFields());
            }
            // Feature 531 (FR-005): the origins this row was reached from at its distance, only in multi mode.
            if (hop.reachedFrom() != null) {
                ref.put("reachedFrom", hop.reachedFrom());
            }
            impacted.add(ref);
        }
        payload.put("impacted", impacted);

        payload.put("freshnessState", result.freshnessState() == null ? null : result.freshnessState().name());

        ContinuationMetadata cont = result.continuation();
        if (cont != null) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("cursor", cont.cursor());
            c.put("offset", cont.offset());
            c.put("followupQuery", cont.followupQuery());
            c.put("narrowingHints", cont.narrowingHints());
            c.put("hasMore", cont.hasMore());
            c.put("diagnostics", cont.diagnostics());
            payload.put("continuation", c);
        }

        // T010: compact embedded Diagnostic records to Maps so Rule 1 strips their null/empty fields.
        payload.put("diagnostics", DiagnosticCompactor.compact(result.diagnostics()));

        ResponseConfidence rc = result.responseConfidence();
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("highest", rc.highest() == null ? null : rc.highest().name());
        confidence.put("lowest", rc.lowest() == null ? null : rc.lowest().name());
        confidence.put("countsByBand", rc.countsByBand());
        payload.put("responseConfidence", confidence);

        if (result.pageInfo() != null) {
            payload.put("pageInfo", PageInfoPayload.of(result.pageInfo()));
        }
        // Feature 167 (US2/C-2): the DOCUMENTED-SUBSET uncertainty block (counts + reasonSummary; no enumerated
        // lists). Present on a resolved origin; ABSENT (null view) on a non-resolving origin (FR-008).
        Map<String, Object> uncertainty = UncertaintyPayload.toImpactPayload(result.uncertainty());
        if (uncertainty != null) {
            payload.put("uncertainty", uncertainty);
        }
        // Feature 229 (FR-010): the ordered kind histogram over the FULL impacted set. Null-guarded like
        // pageInfo/uncertainty so empty paths omit the key entirely (byte-parity preserved).
        if (result.impactedKindHistogram() != null) {
            List<Map<String, Object>> histogram = new ArrayList<>();
            for (io.effective.retrieval.core.api.model.KindCount entry : result.impactedKindHistogram()) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("kind", entry.kind());
                e.put("count", entry.count());
                histogram.add(e);
            }
            payload.put("impactedKindHistogram", histogram);
        }
        return payload;
    }

    /**
     * Feature 339 (FR-005b) — which controls cut this response. Each detector maps to the control the agent
     * would relax, never to the detector itself: {@code continuation.hasMore} is how truncation becomes
     * visible, but {@code maxResults} is what an agent can actually change.
     *
     * <p>{@code impact} has no top-level {@code truncated} field at all, which is why this cannot be a
     * single flag check.
     */
    private static List<CompletenessView.BoundRef> impactBounds(ImpactResult result) {
        List<CompletenessView.BoundRef> bounds = new ArrayList<>();
        ContinuationMetadata cont = result.continuation();
        if (cont != null && cont.hasMore()) {
            bounds.add(CompletenessViewMapper.bound("maxResults", null));
        }
        for (Diagnostic diagnostic : result.diagnostics()) {
            if ("impact.response_item_exceeds_bound".equals(diagnostic.code())) {
                bounds.add(CompletenessViewMapper.bound("maxResponseSize", null));
            } else if ("impact.search_budget_exhausted".equals(diagnostic.code())) {
                // The server-side traceNodeBudget (RetrievalService.java:1389), not a caller input — the
                // mapper marks it relaxable:false so the agent is not sent to retune an argument that
                // does not exist.
                bounds.add(CompletenessViewMapper.bound("traceNodeBudget", null));
            } else if ("impact.depth_limit_reached".equals(diagnostic.code())) {
                // Feature 512 (FR-005): the walk stopped at the caller's maxDepth with dependents left. The
                // limit is read from the diagnostic itself, so the bound and the diagnostic cannot disagree.
                Object depth = diagnostic.details() == null ? null : diagnostic.details().get("maxDepth");
                bounds.add(CompletenessViewMapper.bound("maxDepth",
                        depth instanceof Number number ? number.intValue() : null));
            }
        }
        return bounds;
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int integer(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null || String.valueOf(value).isBlank() ? fallback : Integer.parseInt(String.valueOf(value));
    }

    private static boolean bool(Map<String, Object> values, String key, boolean fallback) {
        Object value = values.get(key);
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }
}
