package io.effective.retrieval.plugin.markdown;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 161 (FR-004/FR-005) — the deterministic ASCII-folded heading slugger with a per-file,
 * document-order collision counter. Uses NFD canonical decomposition + combining-mark strip, so Latin
 * accents fold to their base letter ({@code é} -> {@code e}); non-decomposable scripts (e.g. CJK) are
 * dropped, yielding the reserved {@code section} fallback. The reserved fallback {@code section} (for an
 * empty-normalizing heading) shares the SAME
 * counter as a real heading that normalizes to {@code section}. Reserved {@code _root}/{@code _preamble}
 * begin with {@code _} (stripped by normalization) so they are unreachable by heading normalization.
 *
 * <p>One instance per file: it owns the file's collision counter.
 */
final class HeadingSlugger {

    static final String FALLBACK = "section";
    static final String ROOT = "_root";
    static final String PREAMBLE = "_preamble";

    private final Map<String, Integer> counts = new LinkedHashMap<>();

    /**
     * Slug for one heading, applying the collision counter and emitting a
     * {@code markdown.duplicate_heading_slug} diagnostic on each collision.
     *
     * @param headingText the raw heading text
     * @param onCollision a callback receiving (baseSlug) when a collision is disambiguated
     * @return the unique slug for this file
     */
    String slug(String headingText, Consumer<String> onCollision) {
        String base = normalize(headingText);
        if (base.isEmpty()) {
            base = FALLBACK;
        }
        return disambiguate(base, onCollision);
    }

    /** Register a reserved slug ({@code _root}/{@code _preamble}) without counter participation. */
    String reserved(String reservedSlug) {
        return reservedSlug;
    }

    private String disambiguate(String base, Consumer<String> onCollision) {
        Integer seen = counts.get(base);
        if (seen == null) {
            counts.put(base, 0);
            return base;
        }
        int next = seen + 1;
        counts.put(base, next);
        if (onCollision != null) {
            onCollision.accept(base);
        }
        return base + "-" + next;
    }

    /**
     * The ASCII-fold normalization (FR-004): lowercase → Unicode canonical decomposition (NFD) +
     * strip combining marks (so {@code é} folds to its base {@code e}, matching the worked-example
     * collision {@code Héading}/{@code Heading} → {@code heading}/{@code heading-1}; this is a canonical
     * fold, NOT an arbitrary transliteration) → whitespace→hyphen → drop every char not in
     * {@code [a-z0-9-]} (so a fully non-ASCII heading like {@code 日本語} — which has no ASCII base form
     * — normalizes to empty → reserved {@code section}) → collapse repeated hyphens → trim hyphens.
     */
    static String normalize(String headingText) {
        if (headingText == null) {
            return "";
        }
        String lower = headingText.toLowerCase(Locale.ROOT);
        String decomposed = java.text.Normalizer.normalize(lower, java.text.Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder(decomposed.length());
        for (int i = 0; i < decomposed.length(); i++) {
            char c = decomposed.charAt(i);
            if (Character.getType(c) == Character.NON_SPACING_MARK) {
                continue; // strip combining marks (the stripped accent of a decomposed letter)
            }
            if (Character.isWhitespace(c)) {
                sb.append('-');
            } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-') {
                sb.append(c);
            }
            // else: dropped (no transliteration of non-decomposable chars).
        }
        // Collapse repeated hyphens.
        String collapsed = sb.toString().replaceAll("-{2,}", "-");
        // Trim leading/trailing hyphens.
        int start = 0;
        int end = collapsed.length();
        while (start < end && collapsed.charAt(start) == '-') {
            start++;
        }
        while (end > start && collapsed.charAt(end - 1) == '-') {
            end--;
        }
        return collapsed.substring(start, end);
    }
}
