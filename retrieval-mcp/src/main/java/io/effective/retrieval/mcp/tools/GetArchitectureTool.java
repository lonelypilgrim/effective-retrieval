package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.AnchorList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ArchitectureAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.ClusterAnchor;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.CountList;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview.DiagnosticCodeCount;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 111: the {@code get_architecture} MCP tool — deterministic, no-LLM one-call architecture
 * orientation. Delegates to the SHARED architecture-overview service (the same path the CLI
 * {@code architecture} command uses) and maps the bounded {@link ArchitectureOverview} to the JSON payload
 * declared by {@code get_architecture.schema.json}.
 *
 * <p>Bounded by construction: every list is capped + carries {@code truncated}/{@code omittedCount}; the
 * scalar {@code totals} carry the FULL counts; there is NO full-graph dump. Returns
 * {@code architecture.not_indexed} when nothing is bound/indexed.
 */
public class GetArchitectureTool {
    static final int MAX_RESPONSE_SIZE = 262_144;
    // Feature 177 (FR-001): slim served description; lossless prose preserved in MANUAL (FR-010/FIX 1).
    private static final String DESCRIPTION =
            "Give a one-call architecture overview of the active project: totals, entrypoints, persistence "
            + "anchors, hubs, and clusters.";

    public static final String MANUAL =
            "Deterministic, no-LLM one-call architecture orientation for the active project. Aggregates "
            + "already-materialized typed facts into a BOUNDED structured overview: totals, top-N "
            + "kinds/link-types/roles/roots, entrypoint anchors (role.entry/role.controller), persistence "
            + "anchors (db.table with entity/changeset counts), security profiles, a tests summary "
            + "(graphLinkedTestRatio = linkedTestCount/testMethodCount, a graph call-edge-recall lower bound "
            + "- NOT execution coverage; coverageRatio is a deprecated alias with the identical value), "
            + "top-degree structural hubs, a cluster summary (one input, not the whole answer), and an "
            + "uncertainty summary (diagnostics + unresolved-link codes). Every list is capped "
            + "(truncated/omittedCount); the scalar totals carry the FULL counts; there is NO full-graph "
            + "dump. Each anchor id is a stable handle for get_artifact / describe_artifact_structure / "
            + "traverse; each kind feeds search_artifacts --kind. Returns architecture.not_indexed when "
            + "nothing is bound/indexed.";

    private final McpRetrievalFacade facade;

    public GetArchitectureTool() {
        this.facade = null;
    }

    public GetArchitectureTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "get_architecture";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("get_architecture", DESCRIPTION,
                "mcp/tools/get_architecture.schema.json", "mcp/tools/get_architecture.schema.json",
                MAX_RESPONSE_SIZE, "FAST", List.of(),
                List.of("architecture-overview", "mcp-bounded-response"), "SUPPORTED", "");
    }

    public Map<String, Object> handle(Map<String, Object> input) {
        if (facade == null) {
            throw new IllegalStateException("GetArchitectureTool requires a retrieval facade");
        }
        Map<String, Object> values = input == null ? Map.of() : input;
        String projectRoot = string(values, "projectRoot", "");
        ArchitectureOverview overview = projectRoot.isBlank()
                ? facade.getArchitecture()
                : facade.getArchitecture(Path.of(projectRoot));
        return toPayload(overview);
    }

    /** Maps the bounded read-model value to the JSON output payload (get_architecture.schema.json). */
    public static Map<String, Object> toPayload(ArchitectureOverview overview) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", overview.status());
        if (overview.generation() != null) {
            Map<String, Object> generation = new LinkedHashMap<>();
            generation.put("generationId", overview.generation().generationId());
            generation.put("freshness", overview.generation().freshness());
            generation.put("completedAt", overview.generation().completedAt());
            payload.put("generation", generation);
        } else {
            payload.put("generation", null);
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("artifactCount", overview.totals().artifactCount());
        // Feature 112: the navigable graph total, named unambiguously (== status graphLinkCount).
        totals.put("graphLinkCount", overview.totals().graphLinkCount());
        totals.put("distinctKinds", overview.totals().distinctKinds());
        totals.put("distinctLinkTypes", overview.totals().distinctLinkTypes());
        totals.put("distinctRoles", overview.totals().distinctRoles());
        totals.put("distinctRoots", overview.totals().distinctRoots());
        payload.put("totals", totals);

        payload.put("kinds", countList(overview.kinds()));
        payload.put("linkTypes", countList(overview.linkTypes()));
        payload.put("roles", countList(overview.roles()));

        Map<String, Object> roots = new LinkedHashMap<>();
        roots.put("originCounts", overview.roots().originCounts());
        roots.put("truncated", overview.roots().truncated());
        roots.put("omittedCount", overview.roots().omittedCount());
        payload.put("roots", roots);

        payload.put("entrypoints", anchorList(overview.entrypoints()));
        payload.put("persistence", anchorList(overview.persistence()));
        payload.put("security", anchorList(overview.security()));
        payload.put("topDegree", anchorList(overview.topDegree()));

        Map<String, Object> tests = new LinkedHashMap<>();
        tests.put("testMethodCount", overview.tests().testMethodCount());
        tests.put("linkedTestCount", overview.tests().linkedTestCount());
        // Feature 207 (I-3): graphLinkedTestRatio is the honest primary key (graph call-edge-recall lower
        // bound, NOT execution coverage); coverageRatio is the deprecated alias with the identical value.
        tests.put("graphLinkedTestRatio", overview.tests().graphLinkedTestRatio());
        tests.put("coverageRatio", overview.tests().coverageRatio());
        payload.put("tests", tests);

        Map<String, Object> clusters = new LinkedHashMap<>();
        clusters.put("clusterCount", overview.clusters().clusterCount());
        List<Map<String, Object>> top = new ArrayList<>();
        for (ClusterAnchor anchor : overview.clusters().top()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("clusterId", anchor.clusterId());
            entry.put("label", anchor.label());
            entry.put("memberCount", anchor.memberCount());
            top.add(entry);
        }
        clusters.put("top", top);
        clusters.put("truncated", overview.clusters().truncated());
        clusters.put("omittedCount", overview.clusters().omittedCount());
        clusters.put("note", overview.clusters().note());
        // Feature 203 — the actionable not-indexed prose (null on the clustered path).
        clusters.put("recommendedAction", overview.clusters().recommendedAction());
        payload.put("clusters", clusters);

        Map<String, Object> uncertainty = new LinkedHashMap<>();
        uncertainty.put("countsBySeverity", overview.uncertainty().countsBySeverity());
        List<Map<String, Object>> codes = new ArrayList<>();
        for (DiagnosticCodeCount code : overview.uncertainty().codes()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("code", code.code());
            entry.put("count", code.count());
            codes.add(entry);
        }
        uncertainty.put("codes", codes);
        uncertainty.put("truncated", overview.uncertainty().truncated());
        uncertainty.put("omittedCount", overview.uncertainty().omittedCount());
        payload.put("uncertainty", uncertainty);

        payload.put("modules", moduleSpine(overview.modules()));
        payload.put("scheduledEntrypoints", scheduledEntrypoints(overview.scheduledEntrypoints()));

        return payload;
    }

    // Feature 158 (FR-011): the "Scheduled Entrypoints" section, rendered field-by-field (NOT auto-serialized);
    // the CLI architecture command renders the same data.
    private static Map<String, Object> scheduledEntrypoints(ArchitectureOverview.ScheduledEntrypoints section) {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (ArchitectureOverview.ScheduledEntry entry : section.entries()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", entry.id());
            e.put("kind", entry.kind());
            e.put("scheduleKind", entry.scheduleKind());
            e.put("schedule", entry.schedule());
            e.put("target", entry.target());
            entries.add(e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entries", entries);
        out.put("truncated", section.truncated());
        out.put("omittedCount", section.omittedCount());
        return out;
    }

    // Feature 155 (FR-013/FR-021): the Maven module spine, rendered identically by the CLI architecture command.
    private static Map<String, Object> moduleSpine(ArchitectureOverview.ModuleSpine spine) {
        List<Map<String, Object>> modules = new ArrayList<>();
        for (ArchitectureOverview.ModuleEntry entry : spine.modules()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactId", entry.artifactId());
            m.put("groupId", entry.groupId());
            m.put("modulePath", entry.modulePath());
            m.put("packaging", entry.packaging());
            m.put("parentGa", entry.parentGa());
            m.put("reactorRoot", entry.reactorRoot());
            m.put("internalDependencyCount", entry.internalDependencyCount());
            m.put("dependentCount", entry.dependentCount());
            m.put("artifactCount", entry.artifactCount());
            modules.add(m);
        }
        List<Map<String, Object>> edges = new ArrayList<>();
        for (ArchitectureOverview.ModuleEdge edge : spine.edges()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("from", edge.from());
            e.put("to", edge.to());
            e.put("scopes", edge.scopes());
            edges.add(e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("modules", modules);
        out.put("moduleDependencies", edges);
        out.put("truncated", spine.truncated());
        out.put("omittedCount", spine.omittedCount());
        return out;
    }

    private static Map<String, Object> countList(CountList list) {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (KindCount entry : list.entries()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("name", entry.kind());
            e.put("count", entry.count());
            entries.add(e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entries", entries);
        out.put("truncated", list.truncated());
        out.put("omittedCount", list.omittedCount());
        return out;
    }

    private static Map<String, Object> anchorList(AnchorList list) {
        List<Map<String, Object>> anchors = new ArrayList<>();
        for (ArchitectureAnchor anchor : list.anchors()) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("id", anchor.id());
            a.put("kind", anchor.kind());
            a.put("name", anchor.name());
            a.put("role", anchor.role());
            a.put("degree", anchor.degree());
            a.put("entityCount", anchor.entityCount());
            a.put("changesetCount", anchor.changesetCount());
            anchors.add(a);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("anchors", anchors);
        out.put("truncated", list.truncated());
        out.put("omittedCount", list.omittedCount());
        return out;
    }

    private static String string(Map<String, Object> values, String key, String fallback) {
        Object value = values.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            return fallback;
        }
        return String.valueOf(value).trim();
    }
}
