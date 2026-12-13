package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.GroupBy;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 407 (FR-007, research R10): the render-time controls of ONE {@code search_artifacts} call —
 * how the page is written, never which rows it holds.
 *
 * <p>Built once per call from the raw input and handed to the JSON adapter by closure. It replaces
 * the {@code volatile} "last parsed" fields {@code SearchArtifactsTool} used to carry: a field shared by
 * every call let call A render with call B's controls whenever B's {@code handle} ran between A's
 * {@code handle} and A's render — a race nothing tested until this feature added a third such control.
 */
public record RenderControls(DetailLevel detailLevel, boolean includeRankExplanation, GroupBy groupBy) {

    /** What a call that names none of the three keys gets. */
    public static final RenderControls DEFAULTS =
            new RenderControls(DetailLevel.STANDARD, false, GroupBy.NONE);

    public RenderControls {
        Objects.requireNonNull(detailLevel, "detailLevel");
        Objects.requireNonNull(groupBy, "groupBy");
    }

    /**
     * The same parses {@code SearchArtifactsTool.handle} has always applied: {@code detailLevel} and
     * {@code groupBy} reject an unknown non-blank value with {@link IllegalArgumentException} (surfaced
     * as {@code invalid_parameters}); {@code includeRankExplanation} reads a boolean or its string form.
     */
    public static RenderControls of(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        return new RenderControls(
                DetailLevel.parse(text(values.get("detailLevel"))),
                flag(values.get("includeRankExplanation")),
                GroupBy.parse(text(values.get("groupBy"))));
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static boolean flag(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        return value != null && !String.valueOf(value).isBlank() && Boolean.parseBoolean(String.valueOf(value));
    }
}
