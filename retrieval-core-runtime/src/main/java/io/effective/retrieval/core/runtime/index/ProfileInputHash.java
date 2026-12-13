package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.ManualLinkSpec;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 157 (FR-009/FR-017, D8): a from-scratch SHA-256 profile-input hash that detects ANY
 * change to the resolved indexing inputs even when NO file changed. Stored in the fact-cache
 * header; a mismatch on load forces a full-rebuild fallback (FR-010).
 *
 * <p>NO reusable hash existed before this feature (the {@code ProjectProfile.profileHash} field
 * carries the per-run generationId; {@code RetrievalService.resolveProfileHash} returns a path-name
 * placeholder). The hash is computed over a canonically-ordered concatenation of:
 * <ol>
 *   <li>resolved include globs (sorted);</li>
 *   <li>resolved exclude globs (sorted) — the EFFECTIVE excludes the run used;</li>
 *   <li>{@code pluginSettings} (keys sorted recursively, values deterministically stringified);</li>
 *   <li>{@code sourceRoots} (Map sorted by key; per-key list in declared order);</li>
 *   <li>{@code manualLinks} (101 — canonicalized; a manualLinks edit changes produced links with no
 *       file change, so omitting it would yield a stale incremental result with no fallback);</li>
 *   <li>the active plugin-id SET (sorted);</li>
 *   <li>the Lucene/engine index schema version;</li>
 *   <li>the RESOLVED tokenization mode (351) — an engine-side input no profile key need express, so a
 *       changed built-in DEFAULT moves the hash even when the YAML does not;</li>
 *   <li>each plugin's non-empty {@code indexInputFingerprint} (490), sorted by plugin id — the same reason,
 *       for a plugin-side default; absent entirely when every plugin returns {@code ""}.</li>
 * </ol>
 *
 * <p>Determinism (FR-017): every Map input is canonically ordered before hashing, so iteration
 * order never spuriously changes the hash. The output is {@code "sha256:" + hex} (the
 * {@link GenerationFreshnessService} convention).
 */
public final class ProfileInputHash {

    // Field/element separators (control chars that cannot appear in a glob, plugin id, or settings
    // value) so distinct input boundaries can never collide into the same byte stream.
    private static final char FIELD_SEP = '\u001f';
    private static final char RECORD_SEP = '\u001e';

    private ProfileInputHash() {
    }

    /**
     * Computes the profile-input hash. {@code effectiveExcludes} is the exclude list the run
     * actually applied (which may be the default generated-dir excludes when the operator
     * configured neither include nor exclude), so the hash reflects the real selected file set.
     */
    public static String compute(ProjectProfile profile, List<String> effectiveExcludes,
            List<String> activePluginIds, String indexSchemaVersion, String tokenizationMode) {
        return compute(profile, effectiveExcludes, activePluginIds, indexSchemaVersion, tokenizationMode, Map.of());
    }

    /**
     * Feature 490 (research R7): as above, plus each plugin's {@code indexInputFingerprint}, keyed by plugin id.
     * Only NON-EMPTY fingerprints are appended, ordered by plugin id, in one trailing section; when none is
     * non-empty nothing is appended and the hash equals the pre-490 hash exactly.
     */
    public static String compute(ProjectProfile profile, List<String> effectiveExcludes,
            List<String> activePluginIds, String indexSchemaVersion, String tokenizationMode,
            Map<String, String> pluginFingerprints) {
        StringBuilder canonical = new StringBuilder();
        section(canonical, "include", sortedCopy(profile.includePatterns()));
        section(canonical, "exclude", sortedCopy(effectiveExcludes));
        canonical.append("pluginSettings").append(FIELD_SEP)
                .append(canonicalizeValue(profile.pluginSettings())).append(RECORD_SEP);
        canonical.append("sourceRoots").append(FIELD_SEP)
                .append(canonicalizeValue(profile.sourceRoots())).append(RECORD_SEP);
        section(canonical, "manualLinks", canonicalManualLinks(profile.manualLinks()));
        section(canonical, "plugins", sortedCopy(activePluginIds));
        canonical.append("schemaVersion").append(FIELD_SEP)
                .append(indexSchemaVersion == null ? "" : indexSchemaVersion).append(RECORD_SEP);
        // Feature 351 (FR-015a): the RESOLVED tokenization mode, beside the engine schema version and
        // for the same reason — it is an engine-side input that no profile key necessarily expresses.
        // `pluginSettings` above already covers an EDITED key; this covers a changed built-in DEFAULT,
        // where the YAML is byte-identical and the hash would otherwise not move. Without it an
        // incremental run could write terms from one analysis chain into an index stamped for another.
        canonical.append("tokenizationMode").append(FIELD_SEP)
                .append(tokenizationMode == null ? "" : tokenizationMode).append(RECORD_SEP);
        List<String> fingerprints = new ArrayList<>();
        new TreeMap<>(pluginFingerprints == null ? Map.<String, String>of() : pluginFingerprints)
                .forEach((pluginId, fingerprint) -> {
                    if (fingerprint != null && !fingerprint.isEmpty()) {
                        fingerprints.add(pluginId + '=' + fingerprint);
                    }
                });
        if (!fingerprints.isEmpty()) {
            section(canonical, "pluginFingerprints", fingerprints);
        }
        return sha256(canonical.toString());
    }

    private static void section(StringBuilder out, String label, List<String> sortedValues) {
        out.append(label).append(FIELD_SEP);
        for (String value : sortedValues) {
            out.append(value == null ? "" : value).append(FIELD_SEP);
        }
        out.append(RECORD_SEP);
    }

    private static List<String> sortedCopy(List<String> values) {
        if (values == null) {
            return List.of();
        }
        List<String> copy = new ArrayList<>(values);
        copy.sort(Comparator.nullsFirst(Comparator.naturalOrder()));
        return copy;
    }

    /**
     * Canonicalizes manual links to a sorted list of {@code from|type|to|rationale} strings so a
     * change to ANY field of ANY manual-link entry flips the hash, independent of declaration order.
     */
    private static List<String> canonicalManualLinks(List<ManualLinkSpec> manualLinks) {
        if (manualLinks == null) {
            return List.of();
        }
        List<String> rendered = new ArrayList<>(manualLinks.size());
        for (ManualLinkSpec spec : manualLinks) {
            rendered.add(spec.from() + FIELD_SEP + spec.type() + FIELD_SEP + spec.to()
                    + FIELD_SEP + spec.rationale());
        }
        rendered.sort(Comparator.naturalOrder());
        return rendered;
    }

    /**
     * Deterministically stringifies an arbitrary settings value (Map/List/scalar). Maps are emitted
     * with keys sorted (TreeMap); Lists preserve declared order; scalars use {@code String.valueOf}.
     * This makes the hash invariant under Map iteration order (FR-017) while remaining sensitive to
     * any value change (FR-009).
     */
    private static String canonicalizeValue(Object value) {
        if (value == null) {
            return "∅"; // distinct null marker
        }
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                sorted.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            StringBuilder out = new StringBuilder("{");
            for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                out.append(entry.getKey()).append('=').append(canonicalizeValue(entry.getValue())).append(';');
            }
            return out.append('}').toString();
        }
        if (value instanceof List<?> list) {
            StringBuilder out = new StringBuilder("[");
            for (Object element : list) {
                out.append(canonicalizeValue(element)).append(',');
            }
            return out.append(']').toString();
        }
        return String.valueOf(value);
    }

    private static String sha256(String canonical) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return "sha256:" + HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
