package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.CensusSummary;
import io.effective.retrieval.core.api.model.Completeness;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 345 (T061/T062, FR-001..FR-005 / FR-008 / FR-016 / FR-026) — the ONE projection of the
 * bounded census summary that both wires render.
 *
 * <h2>Present on every bound generation</h2>
 *
 * <p>Not gated on a coverage verdict, not gated on {@code SUCCEEDED}, not inside the verbose branch.
 * {@link CensusSummary#honestZero()} is why: MCP strips INFO diagnostics unconditionally, so
 * {@code index.honest_zero} is invisible on that wire and this boolean is its only carrier there — and
 * an honest zero by definition carries no verdict, so a verdict-gated summary would delete exactly the
 * case it was written for.
 *
 * <h2>Absence is a value, not a missing key</h2>
 *
 * <p>{@link #of} returns the literal {@link Completeness#UNKNOWN} — a non-empty String — when no census
 * is bound, for the same reason {@code CompletenessPayload} never returns null: the shared Rule-1 pass
 * strips {@code null} from the payload tree on both wires, so an explicit null key serializes to no key
 * at all, and an omitted key reads as "fine" (SC-009). A String where an object would otherwise sit is
 * the signal; it cannot be mistaken for a census that happened to be empty.
 *
 * <h2>Bounds</h2>
 *
 * <p>The lists arrive already capped at 100 by the projector, with an explicit {@code other} remainder
 * so the bounded list plus the remainder still reconstructs the untruncated total (FR-004). This class
 * re-applies the cap defensively but never re-derives a scalar from a list.
 *
 * @since 345
 */
public final class CensusSummaryPayload {

    /** {@code CensusSummary.MAX_ITEMS}; the projector has already applied it, this is a backstop. */
    public static final int MAX_ITEMS = CensusSummary.MAX_ITEMS;

    private CensusSummaryPayload() {
    }

    /** The census summary object, or the literal {@code UNKNOWN} when no census is bound. */
    public static Object of(CensusSummary summary) {
        if (summary == null) {
            return Completeness.UNKNOWN;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        // The UNTRUNCATED scalars first, and never re-summed from the bounded lists below.
        payload.put("walkedFileCount", summary.walkedFileCount());
        payload.put("completenessNumerator", summary.completenessNumerator());
        payload.put("completenessDenominator", summary.completenessDenominator());
        payload.put("excludedByRuleCount", summary.excludedByRuleCount());
        payload.put("unclaimedByAnyExtractorCount", summary.unclaimedByAnyExtractorCount());
        payload.put("honestZero", summary.honestZero());
        payload.put("partialWalk", summary.partialWalk());
        payload.put("extensionCounts", extensionCounts(summary.extensionCounts()));
        payload.put("extensionOther", remainder(summary.extensionOther()));
        payload.put("extractorRows", extractorRows(summary.extractorRows()));
        payload.put("extractorOther", remainder(summary.extractorOther()));
        payload.put("domainUnknownExtractors", summary.domainUnknownExtractors());
        payload.put("extensionTruncation", truncation(summary.extensionTruncation()));
        payload.put("extractorTruncation", truncation(summary.extractorTruncation()));
        return Collections.unmodifiableMap(payload);
    }

    /**
     * The human one-liner for the CLI's plain render.
     *
     * <p>Segments are separated by {@code /} and NEVER by {@code ", "}: the CLI's plain status line is a
     * {@code key=value, key=value} list that consumers split on that exact delimiter, so a comma inside
     * one value silently corrupts every field after it.
     */
    public static String render(CensusSummary summary) {
        if (summary == null) {
            return Completeness.UNKNOWN;
        }
        return summary.walkedFileCount() + " walked/" + summary.completenessDenominator()
                + " matched/" + summary.completenessNumerator() + " contributing/"
                + summary.excludedByRuleCount() + " excluded-by-rule/"
                + summary.unclaimedByAnyExtractorCount() + " unclaimed"
                + (summary.honestZero() ? "/honest-zero" : "")
                + (summary.partialWalk() ? "/PARTIAL-WALK" : "");
    }

    private static List<Object> extensionCounts(List<CensusSummary.ExtensionCount> rows) {
        List<Object> out = new ArrayList<>();
        for (CensusSummary.ExtensionCount row : bounded(rows)) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("extension", row.extension());
            entry.put("walkedFileCount", row.walkedFileCount());
            out.add(Collections.unmodifiableMap(entry));
        }
        return Collections.unmodifiableList(out);
    }

    private static List<Object> extractorRows(List<CensusSummary.ExtractorRow> rows) {
        List<Object> out = new ArrayList<>();
        for (CensusSummary.ExtractorRow row : bounded(rows)) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("pluginId", row.pluginId());
            // Deliberately nullable (FR-013): an undeterminable domain has NO match count, and the wire
            // writer's null-stripping is the correct rendering of "cannot be asked" — a 0 here would say
            // "matched nothing", which is a different requirement with a different meaning.
            entry.put("matchedFileCount", row.matchedFileCount());
            entry.put("artifactCount", row.artifactCount());
            entry.put("runStatus", row.runStatus());
            entry.put("domainState", row.domainState());
            out.add(Collections.unmodifiableMap(entry));
        }
        return Collections.unmodifiableList(out);
    }

    private static Map<String, Object> remainder(CensusSummary.Remainder other) {
        if (other == null) {
            return null;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("entriesOmitted", other.entriesOmitted());
        entry.put("walkedFileCountOmitted", other.walkedFileCountOmitted());
        return Collections.unmodifiableMap(entry);
    }

    private static Map<String, Object> truncation(IndexingValidationSummary.Truncation truncation) {
        if (truncation == null) {
            return null;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("maxItems", truncation.maxItems());
        entry.put("originalItems", truncation.originalItems());
        entry.put("returnedItems", truncation.returnedItems());
        entry.put("omittedItems", truncation.omittedItems());
        entry.put("reason", truncation.reason());
        return Collections.unmodifiableMap(entry);
    }

    private static <T> List<T> bounded(List<T> rows) {
        if (rows == null) {
            return List.of();
        }
        return rows.size() <= MAX_ITEMS ? rows : rows.subList(0, MAX_ITEMS);
    }
}
