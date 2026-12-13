package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Feature 204 — closed diagnostic codes for the bounded {@code query_graph} surface. Mirrors
 * {@link ClusteringDiagnosticCodes} / {@link TestCoverageDiagnosticCodes}: namespaced
 * {@code namespace.name} constants validated by the shared {@link NamespacedName} convention.
 *
 * <p>The vocabulary splits into two roles (one closed {@code all()} list of 13 codes):
 * <ul>
 *   <li><b>In-payload (success) diagnostics</b> carried in {@link Diagnostic} records on a successful
 *       {@code GraphQueryResult}: {@link #TRUNCATED}, {@link #CLAMPED}, {@link #NO_RESULTS},
 *       {@link #NOT_INDEXED}.</li>
 *   <li><b>Rejection codes</b> carried in the {@code code} field of the single
 *       {@code invalid_parameters} envelope: {@link #INVALID_ARTIFACT_ID}, {@link #ARTIFACT_NOT_FOUND},
 *       {@link #UNDECLARED_EDGE_TYPE}, {@link #UNKNOWN_KIND}, {@link #UNSUPPORTED_WHERE_KEY},
 *       {@link #INVALID_WHERE}, {@link #INVALID_DIRECTION}, {@link #UNSUPPORTED_GROUP_BY},
 *       {@link #UNKNOWN_PARAMETER}.</li>
 * </ul>
 *
 * <p>This is a maintainability convention (a closed {@code all()} list), NOT a build-enforced seam —
 * {@link Diagnostic} validates only the {@code namespace.name} code FORMAT, not registry membership.
 */
public final class GraphQueryDiagnosticCodes {

    /** Producer string the bounded graph-query surface stamps on its diagnostics. */
    public static final String PRODUCER = "core-runtime";

    /** Any bound (depth/limit/budget) cut the bounded result; details name the bound + omittedCount. */
    public static final String TRUNCATED = "graph_query.truncated";

    /** A requested bound exceeded its ceiling and was clamped; details name parameter/requested/ceiling. */
    public static final String CLAMPED = "graph_query.clamped";

    /** Valid vocabulary, zero matches — an honest zero whose message echoes the effective query. */
    public static final String NO_RESULTS = "graph_query.no_results";

    /** Unbound / not-indexed — surfaced via the facade not-indexed rewrite. */
    public static final String NOT_INDEXED = "graph_query.not_indexed";

    public static final String INVALID_ARTIFACT_ID = "graph_query.invalid_artifact_id";
    public static final String ARTIFACT_NOT_FOUND = "graph_query.artifact_not_found";
    public static final String UNDECLARED_EDGE_TYPE = "graph_query.undeclared_edge_type";
    public static final String UNKNOWN_KIND = "graph_query.unknown_kind";
    public static final String UNSUPPORTED_WHERE_KEY = "graph_query.unsupported_where_key";
    public static final String INVALID_WHERE = "graph_query.invalid_where";
    public static final String INVALID_DIRECTION = "graph_query.invalid_direction";
    public static final String UNSUPPORTED_GROUP_BY = "graph_query.unsupported_group_by";
    public static final String UNKNOWN_PARAMETER = "graph_query.unknown_parameter";

    private static final List<String> ALL = List.of(
            TRUNCATED,
            CLAMPED,
            NO_RESULTS,
            NOT_INDEXED,
            INVALID_ARTIFACT_ID,
            ARTIFACT_NOT_FOUND,
            UNDECLARED_EDGE_TYPE,
            UNKNOWN_KIND,
            UNSUPPORTED_WHERE_KEY,
            INVALID_WHERE,
            INVALID_DIRECTION,
            UNSUPPORTED_GROUP_BY,
            UNKNOWN_PARAMETER
    );

    private GraphQueryDiagnosticCodes() {
    }

    public static List<String> all() {
        return ALL;
    }
}
