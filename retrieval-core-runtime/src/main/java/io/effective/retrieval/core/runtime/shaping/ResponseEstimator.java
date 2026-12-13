package io.effective.retrieval.core.runtime.shaping;

import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView.CoverageEntry;
import io.effective.retrieval.core.runtime.source.SourceHit;
import java.util.List;

/**
 * Feature 083 — the deterministic core-runtime STRUCTURAL byte/token sizer for the v1 shaped tools.
 *
 * <p>This is intentionally NOT the exact serialized wire byte length. The only exact sizer
 * ({@code McpResponseSizer}) lives in {@code retrieval-mcp}, uses Jackson, and produces an
 * MCP-JSON-specific number that core-runtime cannot import (Constitution I/V) and that would differ
 * from the CLI text surface — breaking the required MCP/CLI parity. Instead this reuses the same
 * structural shapes the service already used for response-size bounding
 * ({@code RetrievalService.serializedBytes} for search, {@code ImpactReadModel.serializedImpactBytes} for impact — the latter moved there by feature 327 — and the
 * {@code SourceContentSearchService} per-hit cost), so the byte estimate is identical across surfaces.
 *
 * <p>{@code tokenEstimate = ceil(byteEstimate / 4)} (DIVISOR=4, a documented chars-per-token heuristic;
 * deterministic, no tokenizer/network dependency).
 *
 * @since 083
 */
public final class ResponseEstimator {

    /** Documented chars-per-token divisor for the deterministic token estimate. */
    public static final int TOKEN_DIVISOR = 4;

    private static final int ENVELOPE_BASE = 2;
    private static final int RANKED_PER_ITEM = 96;
    private static final int IMPACT_PER_ITEM = 96;
    /** Feature 411: the structural characters of {@code ,"viaMember":""}, charged only when present. */
    private static final int VIA_MEMBER_KEY = 15;
    /** Feature 490: {@code ,"linkSites":[]}, charged only when present, plus {@code "",} per site. */
    private static final int LINK_SITES_KEY = 14;
    private static final int LINK_SITE_QUOTES = 3;
    /** Feature 492: {@code ,"linkMembers":[]}, charged only when present, plus {@code "",} per member. */
    private static final int LINK_MEMBERS_KEY = 16;
    /** Feature 529: {@code ,"linkFields":{}}, the key and the empty object's braces. */
    private static final int LINK_FIELDS_KEY = 16;
    // Feature 531 (FR-017): `,"reachedFrom":[` and `]`, less the one comma listBytes counts per element.
    private static final int REACHED_FROM_KEY = 16;
    private static final int SOURCE_PER_ITEM = 32;
    private static final int COVERAGE_PER_ITEM = 32;

    private ResponseEstimator() {
    }

    /**
     * FULL search estimate: includes the {@code explanation} length per entry, plus the new feature-127
     * fields ({@code kind}, {@code module}, {@code moduleSource}, {@code location.path},
     * {@code location.rangePrecision}, {@code location.coordinateSource}).
     */
    public static int searchBytes(List<RankedResult> ranked) {
        int bytes = ENVELOPE_BASE;
        for (RankedResult r : ranked) {
            bytes += r.artifactId().length()
                    + r.name().length()
                    + r.qualifiedName().length()
                    + r.sourceLocation().length()
                    + r.matchPhase().name().length()
                    + r.explanation().length()
                    + locationBytes(r)
                    + RANKED_PER_ITEM;
        }
        return bytes;
    }

    /**
     * CONCISE search estimate: the FULL estimate minus the dropped {@code explanation} length per entry.
     * Includes the feature-127 location/kind/module/moduleSource fields (same as FULL — they appear in both).
     */
    public static int conciseSearchBytes(List<RankedResult> ranked) {
        int bytes = ENVELOPE_BASE;
        for (RankedResult r : ranked) {
            bytes += r.artifactId().length()
                    + r.name().length()
                    + r.qualifiedName().length()
                    + r.sourceLocation().length()
                    + r.matchPhase().name().length()
                    + locationBytes(r)
                    + RANKED_PER_ITEM;
        }
        return bytes;
    }

    /**
     * Feature 127: the per-entry byte contribution of the new location/kind/module/moduleSource fields.
     * Sums: {@code kind} length (or 0 if null) + {@code module} length (or 0) + {@code moduleSource}
     * name length (or 0) + {@code location.path} length (or 0) + {@code rangePrecision} name +
     * {@code coordinateSource} name.
     */
    private static int locationBytes(RankedResult r) {
        int bytes = 0;
        bytes += len(r.kind());
        bytes += len(r.module());
        bytes += r.moduleSource() != null ? r.moduleSource().name().length() : 0;
        io.effective.retrieval.core.api.model.SourceLocation loc = r.location();
        if (loc != null) {
            bytes += len(loc.path());
            bytes += loc.rangePrecision().name().length();
            bytes += loc.coordinateSource().name().length();
            // 127 review I2: startLine/endLine serialize as JSON integers — count their digits
            // (omitting them made the estimate systematically low for ranged artifacts).
            bytes += loc.startLine() != null ? Integer.toString(loc.startLine()).length() : 0;
            bytes += loc.endLine() != null ? Integer.toString(loc.endLine()).length() : 0;
        } else {
            // In-memory fallback: UNKNOWN + NONE
            bytes += io.effective.retrieval.core.api.model.RangePrecision.UNKNOWN.name().length();
            bytes += io.effective.retrieval.core.api.model.CoordinateSource.NONE.name().length();
        }
        return bytes;
    }

    private static int linkSitesBytes(List<String> sites) {
        return listBytes(sites, LINK_SITES_KEY);
    }

    private static int listBytes(List<String> values, int key) {
        if (values == null) {
            return 0;
        }
        int bytes = key;
        for (String value : values) {
            bytes += value.length() + LINK_SITE_QUOTES;
        }
        return bytes;
    }

    /**
     * Feature 529: the compact JSON length of a row's {@code linkFields} object (key, braces, each {@code "k":value},
     * the commas between them), so a row with fields counts toward the byte bound by what it serializes to. Strings
     * are counted unescaped, as everywhere in this estimator.
     */
    private static int linkFieldsBytes(java.util.Map<String, Object> fields) {
        if (fields == null) {
            return 0;
        }
        int bytes = LINK_FIELDS_KEY + Math.max(0, fields.size() - 1);
        for (java.util.Map.Entry<String, Object> entry : fields.entrySet()) {
            bytes += entry.getKey().length() + 3 + jsonValueBytes(entry.getValue());
        }
        return bytes;
    }

    private static int jsonValueBytes(Object value) {
        if (value == null) {
            return 4;
        }
        if (value instanceof CharSequence text) {
            return text.length() + 2;
        }
        if (value instanceof java.util.Collection<?> values) {
            int bytes = 2 + Math.max(0, values.size() - 1);
            for (Object element : values) {
                bytes += jsonValueBytes(element);
            }
            return bytes;
        }
        if (value instanceof java.util.Map<?, ?> map) {
            int bytes = 2 + Math.max(0, map.size() - 1);
            for (java.util.Map.Entry<?, ?> entry : map.entrySet()) {
                bytes += String.valueOf(entry.getKey()).length() + 3 + jsonValueBytes(entry.getValue());
            }
            return bytes;
        }
        return String.valueOf(value).length();
    }

    public static int impactBytes(List<ImpactHop> hops) {
        int bytes = ENVELOPE_BASE;
        for (ImpactHop hop : hops) {
            bytes += hop.artifactId().length()
                    + hop.artifactKind().length()
                    + hop.name().length()
                    + hop.linkType().length()
                    + (hop.sourceLocation() == null ? 0 : hop.sourceLocation().length())
                    + (hop.viaMember() == null ? 0 : VIA_MEMBER_KEY + hop.viaMember().length())
                    + linkSitesBytes(hop.linkSites())
                    + listBytes(hop.linkMembers(), LINK_MEMBERS_KEY)
                    + linkFieldsBytes(hop.linkFields())
                    + listBytes(hop.reachedFrom(), REACHED_FROM_KEY)
                    + IMPACT_PER_ITEM;
        }
        return bytes;
    }

    /**
     * Feature 531 (FR-017): the serialized length of a multi-origin reply's {@code originCap}, {@code origins} and
     * {@code diff} keys, charged once per page.
     */
    public static int impactOriginsBytes(io.effective.retrieval.core.api.model.ImpactOrigins origins) {
        return origins == null ? 0
                : jsonValueBytes(io.effective.retrieval.core.api.output.ImpactOriginsProjection.fields(origins));
    }

    public static int sourceBytes(List<SourceHit> hits) {
        int bytes = ENVELOPE_BASE;
        for (SourceHit hit : hits) {
            bytes += hit.path().length() + hit.snippet().length() + SOURCE_PER_ITEM;
        }
        return bytes;
    }

    public static int coverageBytes(List<CoverageEntry> entries) {
        int bytes = ENVELOPE_BASE;
        for (CoverageEntry e : entries) {
            bytes += len(e.targetId())
                    + len(e.targetKind())
                    + len(e.targetName())
                    + len(e.evidence())
                    + len(e.confidence())
                    + COVERAGE_PER_ITEM;
        }
        return bytes;
    }

    private static int len(String s) {
        return s == null ? 0 : s.length();
    }

    /** {@code ceil(byteEstimate / 4)}, deterministic. */
    public static int tokens(int byteEstimate) {
        if (byteEstimate < 0) {
            throw new IllegalArgumentException("byteEstimate must be non-negative");
        }
        return (byteEstimate + TOKEN_DIVISOR - 1) / TOKEN_DIVISOR;
    }
}
