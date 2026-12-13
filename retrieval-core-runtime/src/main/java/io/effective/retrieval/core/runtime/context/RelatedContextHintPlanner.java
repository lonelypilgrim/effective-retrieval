package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 180 (FR-035…FR-037 / D9) — the deterministic follow-up-hint planner. Emits ONLY hints whose
 * {@code arguments} pass the named target tool's REAL input schema (SC-012) AND whose args are DERIVABLE
 * from the artifact/seed data on hand. The mutually-exclusive selection (entrypoint XOR tableName;
 * clusterId XOR artifactId) is PLANNER-enforced (the target schemas declare no input {@code required}/{@code
 * oneOf} for these). Ranked, capped at {@code followUpHintLimit}, canonical order.
 */
public final class RelatedContextHintPlanner {

    /** A hint candidate emitted by a per-resource situation, before the global rank+cap pass. */
    public record Situation(int priority, String tool, Map<String, Object> arguments, String reason,
                            String expectedValue) {
    }

    /**
     * Plans the global follow-up hints for the packet. {@code seed} is the primary seed artifact (nullable);
     * {@code resources} are the ranked resources (their artifacts are looked up via {@code artifactById}).
     */
    public List<FollowUpHint> plan(RelatedIntent intent, Artifact seed, List<RankedResource> resources,
                                   boolean sourceOnly, boolean pathsTruncated, String normalizedQuery,
                                   java.util.function.Function<String, Artifact> artifactById,
                                   java.util.function.Function<String, String> clusterIdForArtifact,
                                   int limit) {
        List<Situation> situations = new ArrayList<>();

        // Intent=modify hints anchored on the method seed (or first java.method resource).
        Artifact methodAnchor = methodAnchor(seed, resources, artifactById);
        if (intent == RelatedIntent.MODIFY && methodAnchor != null) {
            situations.add(new Situation(10, "validate_refactoring",
                    args("artifactId", methodAnchor.id(), "changeType", "rename"),
                    "Pre-flight contract-safety for the planned change.",
                    "Reports rename/move/delete contract risks before editing."));
            situations.add(new Situation(11, "recommend_tests",
                    args("artifactIds", List.of(methodAnchor.id())),
                    "Identify the tests to run/update for this change.",
                    "Bounded ranked test recommendations for the change set."));
        }

        // Per-resource situations in ranked order (deterministic).
        for (RankedResource r : resources) {
            Artifact a = artifactById.apply(r.artifactId());
            if (a == null) {
                continue;
            }
            // entrypoint → trace_boundary_flow(entrypoint) — derivable only for an entrypoint artifact.
            if (isEntrypoint(a)) {
                String entrypoint = entrypointId(a);
                if (entrypoint != null) {
                    situations.add(new Situation(20, "trace_boundary_flow",
                            args("entrypoint", entrypoint),
                            "Trace the boundary flow forward from this entrypoint.",
                            "Entrypoint → service → persistence call chain."));
                }
            } else if (isTable(a)) {
                // db.table → trace_boundary_flow(tableName)
                situations.add(new Situation(21, "trace_boundary_flow",
                        args("tableName", a.name()),
                        "Trace what writes/reads this table in reverse.",
                        "Reverse boundary flow from the table to its writers/readers."));
            }
            // java.method → assemble_fix_context + impact
            if (isMethod(a)) {
                situations.add(new Situation(30, "assemble_fix_context",
                        args("artifactId", a.id()),
                        "Assemble the certified change-context packet for this method.",
                        "Callers/callees/tests/risk for the method."));
                situations.add(new Situation(31, "impact",
                        args("artifactId", a.id()),
                        "List what is impacted by changing this artifact.",
                        "Forward impact set with evidence."));
            }
            // cluster membership → get_cluster_info (clusterId XOR artifactId; planner-enforced)
            String clusterId = clusterIdForArtifact == null ? null : clusterIdForArtifact.apply(a.id());
            if (clusterId != null && !clusterId.isBlank()) {
                situations.add(new Situation(40, "get_cluster_info",
                        args("clusterId", clusterId),
                        "Describe the cluster this artifact belongs to.",
                        "Cluster members + cohesion for orientation."));
            }
        }

        // path-truncated → traverse(fromArtifactId)
        if (pathsTruncated && !resources.isEmpty()) {
            situations.add(new Situation(50, "traverse",
                    args("fromArtifactId", resources.get(0).artifactId()),
                    "Walk deeper from the top resource for more paths.",
                    "Bounded link paths with per-hop evidence."));
        }

        // source-only packet → search_artifacts + search_source
        if (sourceOnly && normalizedQuery != null && !normalizedQuery.isBlank()) {
            situations.add(new Situation(60, "search_artifacts",
                    args("query", normalizedQuery),
                    "Retry typed search to anchor the packet on typed artifacts.",
                    "Typed ranked artifacts (preferred over raw source)."));
            situations.add(new Situation(61, "search_source",
                    args("query", normalizedQuery),
                    "Lexical source fallback for file:line snippet hits.",
                    "Raw source matches when no typed artifact owns the query."));
        }

        // Deterministic global order: priority asc → tool asc → canonical-arg-string asc; dedup by (tool,args).
        situations.sort((x, y) -> {
            int p = Integer.compare(x.priority(), y.priority());
            if (p != 0) {
                return p;
            }
            int t = x.tool().compareTo(y.tool());
            if (t != 0) {
                return t;
            }
            return canonical(x.arguments()).compareTo(canonical(y.arguments()));
        });

        List<FollowUpHint> hints = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        int rank = 1;
        for (Situation s : situations) {
            // Feature 372 (FR-015): test the limit BEFORE appending. This loop previously appended and
            // then broke on `hints.size() >= limit`, so limit=0 emitted one hint and was
            // indistinguishable from limit=1 -- while assemble_related_context.schema.json advertises
            // `minimum: 0`. A declared control that cannot be exercised is a false statement on the
            // served surface, which is what this feature exists to remove. Behaviour for every limit
            // >= 1 is unchanged: the cut still lands after the nth accepted hint.
            if (hints.size() >= limit) {
                break;
            }
            String dedupKey = s.tool() + "|" + canonical(s.arguments());
            if (seen.contains(dedupKey)) {
                continue;
            }
            seen.add(dedupKey);
            hints.add(new FollowUpHint(rank++, s.tool(), s.arguments(), s.reason(), s.expectedValue()));
        }
        return hints;
    }

    private static Artifact methodAnchor(Artifact seed, List<RankedResource> resources,
                                         java.util.function.Function<String, Artifact> artifactById) {
        if (seed != null && isMethod(seed)) {
            return seed;
        }
        for (RankedResource r : resources) {
            Artifact a = artifactById.apply(r.artifactId());
            if (a != null && isMethod(a)) {
                return a;
            }
        }
        return null;
    }

    static boolean isMethod(Artifact a) {
        // No null guard: every caller already null-checks, and feature 393's final review deleted a
        // "defensive" branch of that shape after establishing no test could reach it.
        return isMethodKind(a.kind());
    }

    /**
     * The same predicate over a served {@code kind} string.
     *
     * <p>Feature 396: the change-surface embed rule tests an {@link Artifact} and the omission count
     * tests a {@code RankedResource}'s served kind, and the diff gate observed that two spellings of
     * one predicate agree only until a namespaced method subtype appears — at which point the note and
     * the embed rule would disagree about the same resource. One rule, two callers.
     */
    static boolean isMethodKind(String kind) {
        return kind != null && kind.startsWith("java.method");
    }

    static boolean isTable(Artifact a) {
        return "db.table".equals(a.kind());
    }

    static boolean isEntrypoint(Artifact a) {
        Object role = a.fields() == null ? null : a.fields().get("role");
        if (role != null && ("entry".equals(String.valueOf(role)) || "entrypoint".equals(String.valueOf(role)))) {
            return true;
        }
        String kind = a.kind() == null ? "" : a.kind();
        return kind.contains("endpoint") || kind.contains("servlet") || kind.endsWith(".entry")
                || kind.equals("web.mapping") || kind.startsWith("scheduling.scheduled")
                || kind.equals("scheduling.quartz_job");
    }

    static String entrypointId(Artifact a) {
        String qn = a.qualifiedName();
        if (qn != null && !qn.isBlank()) {
            return qn;
        }
        return a.name();
    }

    private static Map<String, Object> args(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    static String canonical(Map<String, Object> args) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> e : args.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
        }
        return sb.toString();
    }
}
