package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.cluster.ClusterIdentity;
import io.effective.retrieval.core.api.model.cluster.ClusterLineageEdge;
import io.effective.retrieval.core.api.model.cluster.ClusterListItem;
import io.effective.retrieval.core.api.model.cluster.ClusterMemberItem;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.cluster.ClusterSummary;
import io.effective.retrieval.core.api.model.cluster.KindCount;
import io.effective.retrieval.core.api.model.structure.StructureFollowup;
import io.effective.retrieval.core.api.model.structure.StructureTruncation;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.api.output.EvidenceSummary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Markdown/plain renderer for the 059 {@link ClusterPacket} envelope, shared
 * by all three tools/commands; the JSON projection is produced by
 * {@link #toPayload(ClusterPacket)}. This renderer is used only for
 * {@code markdown} / {@code plain}.
 */
public final class ClusterPacketRenderer {

    private final ResponseFormat format;

    public ClusterPacketRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    /**
     * Feature 130 (US4 / T036): the single compact JSON payload for the three clustering tools
     * ({@code cluster_for_artifact} / {@code describe_cluster} / {@code list_clusters}), shared by MCP
     * and the CLI cluster commands so both surfaces are byte-identical (FR-016) and get full Rule 1/3
     * compaction. Each cluster member becomes the uniform {@link ArtifactRefFactory} reference
     * (FR-011) built from its flat {@code sourceLocation} string, so members serialize through the
     * same {@code id}/{@code name}/{@code kind}/{@code location} shape as search/impact/flow. Embedded
     * {@code diagnostics} are mapped via {@link DiagnosticCompactor} and {@code evidence} via
     * {@link EvidenceSummary} so their record nulls are stripped (T010 / review-I1). Rule 1 then drops
     * every empty section, so a cluster_for_artifact packet (only {@code cluster}+{@code summary}) and
     * a list_clusters packet (only {@code clusters}) each carry just their populated keys.
     */
    public static Map<String, Object> toPayload(ClusterPacket packet) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generation", packet.generation());
        if (packet.responseConfidence() != null) {
            payload.put("responseConfidence", packet.responseConfidence().name());
        }
        if (packet.cluster() != null) {
            payload.put("cluster", identityMap(packet.cluster()));
        }
        if (packet.summary() != null) {
            payload.put("summary", summaryMap(packet.summary()));
        }
        List<Map<String, Object>> members = new ArrayList<>();
        for (ClusterMemberItem m : packet.members()) {
            // The uniform ArtifactRef (drops artifactId/sourceLocation string; structured location).
            members.add(ArtifactRefFactory.compactRefFromSourceLocation(
                    m.artifactId(), m.name(), null, m.kind(), m.sourceLocation(), m.confidence()));
        }
        payload.put("members", members);
        List<Map<String, Object>> lineage = new ArrayList<>();
        for (ClusterLineageEdge e : packet.lineage()) {
            Map<String, Object> edge = new LinkedHashMap<>();
            edge.put("neighborClusterId", e.neighborClusterId());
            if (e.neighborSummary() != null) {
                edge.put("neighborSummary", identityMap(e.neighborSummary()));
            }
            lineage.add(edge);
        }
        payload.put("lineage", lineage);
        List<Map<String, Object>> clusters = new ArrayList<>();
        for (ClusterListItem li : packet.clusters()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("clusterId", li.clusterId());
            item.put("algorithm", li.algorithm());
            item.put("size", li.size());
            item.put("dominantKind", li.dominantKind());
            item.put("primaryName", li.primaryName());
            clusters.add(item);
        }
        payload.put("clusters", clusters);
        payload.put("totalClusterCount", packet.totalClusterCount());
        payload.put("nextCursor", packet.nextCursor());
        Map<String, Object> evidence = EvidenceSummary.of(packet.evidence());
        if (evidence != null) {
            payload.put("evidence", evidence);
        }
        payload.put("diagnostics", DiagnosticCompactor.compact(packet.diagnostics()));
        payload.put("truncation", truncationList(packet.truncation()));
        payload.put("followupHandles", followupList(packet.followupHandles()));
        return payload;
    }

    private static Map<String, Object> identityMap(ClusterIdentity c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id());
        m.put("algorithm", c.algorithm());
        m.put("size", c.size());
        m.put("dominantKind", c.dominantKind());
        m.put("primaryName", c.primaryName());
        m.put("generation", c.generation());
        return m;
    }

    private static Map<String, Object> summaryMap(ClusterSummary s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("clusterSize", s.clusterSize());
        m.put("algorithm", s.algorithm());
        m.put("primaryName", s.primaryName());
        List<Map<String, Object>> kinds = new ArrayList<>();
        for (KindCount k : s.dominantKinds()) {
            Map<String, Object> kc = new LinkedHashMap<>();
            kc.put("kind", k.kind());
            kc.put("count", k.count());
            kinds.add(kc);
        }
        m.put("dominantKinds", kinds);
        m.put("topTerms", s.topTerms());
        m.put("tableNames", s.tableNames());
        m.put("urlPatterns", s.urlPatterns());
        m.put("riskTags", s.riskTags());
        m.put("entrypoints", s.entrypoints());
        m.put("bridges", s.bridges());
        return m;
    }

    private static List<Map<String, Object>> truncationList(List<StructureTruncation> truncation) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (StructureTruncation t : truncation) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("scope", t.scope());
            m.put("limit", t.limit());
            m.put("returned", t.returned());
            m.put("omitted", t.omitted());
            if (t.followupHandle() != null) {
                m.put("followupHandle", followupMap(t.followupHandle()));
            }
            out.add(m);
        }
        return out;
    }

    private static List<Map<String, Object>> followupList(List<StructureFollowup> handles) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (StructureFollowup f : handles) {
            out.add(followupMap(f));
        }
        return out;
    }

    private static Map<String, Object> followupMap(StructureFollowup f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", f.kind());
        m.put("params", f.params());
        return m;
    }

    public String render(ClusterPacket packet) {
        StringBuilder out = new StringBuilder();
        out.append("Generation: ").append(packet.generation())
                .append("  Confidence: ").append(packet.responseConfidence()).append('\n');
        if (packet.cluster() != null) {
            ClusterIdentity c = packet.cluster();
            out.append(label("Cluster", "🌐")).append(": ").append(c.id())
                    .append(" (").append(c.algorithm()).append(", size=").append(c.size()).append(")\n");
            out.append("  primaryName: ").append(c.primaryName()).append('\n');
            if (c.dominantKind() != null) {
                out.append("  dominantKind: ").append(c.dominantKind()).append('\n');
            }
        }
        if (packet.summary() != null) {
            out.append('\n').append(label("Summary", "§")).append(":\n");
            if (!packet.summary().dominantKinds().isEmpty()) {
                out.append("  dominantKinds: ");
                packet.summary().dominantKinds().forEach(k ->
                        out.append(k.kind()).append('(').append(k.count()).append(") "));
                out.append('\n');
            }
            appendList(out, "  topTerms", packet.summary().topTerms());
            appendList(out, "  tableNames", packet.summary().tableNames());
            appendList(out, "  urlPatterns", packet.summary().urlPatterns());
            appendList(out, "  entrypoints", packet.summary().entrypoints());
            appendList(out, "  bridges", packet.summary().bridges());
            appendList(out, "  riskTags", packet.summary().riskTags());
        }
        if (!packet.members().isEmpty()) {
            out.append('\n').append(label("Members", "👥")).append(":\n");
            for (ClusterMemberItem m : packet.members()) {
                out.append("  - ").append(m.artifactId());
                if (m.kind() != null) {
                    out.append(" [").append(m.kind()).append(']');
                }
                if (m.sourceLocation() != null) {
                    out.append(" @").append(m.sourceLocation());
                }
                out.append('\n');
            }
        }
        if (!packet.lineage().isEmpty()) {
            out.append('\n').append(label("Lineage", "🔗")).append(":\n");
            for (ClusterLineageEdge e : packet.lineage()) {
                out.append("  - ").append(e.neighborClusterId());
                if (e.neighborSummary() != null) {
                    out.append(" (").append(e.neighborSummary().primaryName()).append(", size=")
                            .append(e.neighborSummary().size()).append(')');
                }
                out.append('\n');
            }
        }
        if (!packet.clusters().isEmpty()) {
            out.append('\n').append(label("Clusters", "📚")).append(" (total=")
                    .append(packet.totalClusterCount()).append("):\n");
            for (ClusterListItem li : packet.clusters()) {
                out.append("  - ").append(li.clusterId()).append(" size=").append(li.size())
                        .append(" name=\"").append(li.primaryName()).append("\"\n");
            }
            if (packet.nextCursor() != null) {
                out.append("  nextCursor: ").append(packet.nextCursor()).append('\n');
            }
        }
        for (StructureTruncation t : packet.truncation()) {
            out.append("truncated[").append(t.scope()).append("]: returned=").append(t.returned())
                    .append(" omitted=").append(t.omitted()).append(" (limit ").append(t.limit()).append(")\n");
        }
        if (!packet.diagnostics().isEmpty()) {
            out.append('\n').append(label("Diagnostics", "⚠️")).append(":\n");
            packet.diagnostics().forEach(d -> out.append("  - ").append(d.code()).append(": ")
                    .append(d.message()).append('\n'));
        }
        return out.toString();
    }

    private void appendList(StringBuilder out, String label, java.util.List<String> values) {
        if (values.isEmpty()) return;
        out.append(label).append(": ").append(String.join(", ", values)).append('\n');
    }

    private String label(String text, String emoji) {
        return format == ResponseFormat.PLAIN ? "[" + text + "]" : emoji + " " + text;
    }

}
