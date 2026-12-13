package io.effective.retrieval.core.api.plugin.sdk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies a list of named regex patterns to file content and yields every
 * match in source order with the 1-based line number of the match's start.
 * Plugin authors writing regex-based file extractors (e.g., 042 FreeMarker,
 * 045 JavaScript) reuse this template to avoid reinventing line-tracking
 * logic.
 *
 * <p>Newline-offset lookup is O(log N) per match via a precomputed offset
 * table; total cost is O(N + M log N) for N characters and M matches.
 *
 * @since 041
 */
public final class RegexExtractorTemplate {

    private RegexExtractorTemplate() {}

    public static List<RegexMatch> apply(String content, List<NamedPattern> patterns) {
        if (content == null || content.isEmpty() || patterns == null || patterns.isEmpty()) {
            return List.of();
        }
        int[] newlineOffsets = newlineOffsets(content);
        List<RegexMatch> results = new ArrayList<>();
        for (NamedPattern named : patterns) {
            Matcher matcher = named.pattern().matcher(content);
            while (matcher.find()) {
                int start = matcher.start();
                int lineNumber = lineNumberFor(newlineOffsets, start);
                List<String> groups = new ArrayList<>(matcher.groupCount());
                for (int i = 1; i <= matcher.groupCount(); i++) {
                    groups.add(matcher.group(i));
                }
                results.add(new RegexMatch(named.name(), matcher.group(), groups, start, lineNumber));
            }
        }
        results.sort(Comparator.comparingInt(RegexMatch::startOffset));
        return List.copyOf(results);
    }

    private static int[] newlineOffsets(String content) {
        List<Integer> offsets = new ArrayList<>();
        offsets.add(-1);
        for (int i = 0; i < content.length(); i++) {
            if (content.charAt(i) == '\n') {
                offsets.add(i);
            }
        }
        int[] table = new int[offsets.size()];
        for (int i = 0; i < table.length; i++) {
            table[i] = offsets.get(i);
        }
        return table;
    }

    private static int lineNumberFor(int[] newlineOffsets, int offset) {
        int lo = 0;
        int hi = newlineOffsets.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (newlineOffsets[mid] < offset) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo + 1;
    }

    public record NamedPattern(String name, Pattern pattern) {
        public NamedPattern {
            Objects.requireNonNull(name, "name is required");
            Objects.requireNonNull(pattern, "pattern is required");
        }
    }

    public record RegexMatch(
            String patternName,
            String matchText,
            List<String> groups,
            int startOffset,
            int lineNumber
    ) {
        public RegexMatch {
            Objects.requireNonNull(patternName, "patternName is required");
            Objects.requireNonNull(matchText, "matchText is required");
            // Null-preserving copy (FR-026 + REVIEW-2 C2): unmatched optional
            // capture groups are represented as null entries; use
            // unmodifiableList(new ArrayList<>(...)) rather than List.copyOf()
            // which rejects null elements.
            groups = groups == null
                    ? List.of()
                    : java.util.Collections.unmodifiableList(new ArrayList<>(groups));
            if (lineNumber < 1) {
                throw new IllegalArgumentException("lineNumber must be >= 1");
            }
        }
    }
}
