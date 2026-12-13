package io.effective.retrieval.core.api.plugin.sdk;

import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 164 (FR-005/FR-013): the generic, pure resolver for a plugin's <strong>type domain</strong> —
 * the set of project files a plugin reads, used as the ownership predicate for the incremental
 * unsafe-plugin extraction skip. The type domain is the plugin's declared {@code filePatterns} (a
 * file-NAME glob set), surfaced from the plugin's own self-describing {@link PluginDescriptor#configSchema()}
 * (feature 100) so core never names a plugin id.
 *
 * <p><strong>Effective {@code filePatterns}</strong> (plan-critique override semantics):
 * <ol>
 *   <li>a VALID {@code pluginSettings.<id>.filePatterns} override (WHOLE-OVERRIDE <em>REPLACE</em>, not
 *       union — matching {@link FilePatternSelector} "WHOLE-OVERRIDE REJECT"); else</li>
 *   <li>the descriptor {@code configSchema} entry whose key is {@code filePatterns} (its default list).</li>
 * </ol>
 * The effective patterns are compiled to a name-glob {@link FileSelector} (reusing
 * {@link FilePatternSelector}) whose {@link FileSelector#accepts(String)} matches the bare FILE NAME of a
 * project-root-relative path. {@link Optional#empty()} is returned when the plugin declares no usable
 * {@code filePatterns} key (its type domain is undeterminable) — the caller then conservatively
 * re-extracts the plugin fully (FR-013).
 *
 * <p>Pure, deterministic, no I/O, no run-state.
 *
 * @since 164
 */
public final class PluginTypeDomain {

    private PluginTypeDomain() {
    }

    /**
     * Resolves {@code pluginId}'s effective {@code filePatterns} type domain to a name-glob
     * {@link FileSelector}, or {@link Optional#empty()} when no usable {@code filePatterns} is declared.
     *
     * @param descriptor the plugin descriptor (source of the {@code configSchema} default); a null
     *                    descriptor yields {@link Optional#empty()}
     * @param profile     the resolved project profile (source of a {@code pluginSettings.<id>.filePatterns}
     *                    override); null is treated as no override
     * @param pluginId    the plugin id whose type domain is resolved
     */
    public static Optional<FileSelector> resolve(PluginDescriptor descriptor, ProjectProfile profile,
            String pluginId) {
        if (descriptor == null || pluginId == null || pluginId.isBlank()) {
            return Optional.empty();
        }
        // 1. A VALID override REPLACES the descriptor default (whole-override REPLACE, not union). An
        //    invalid override (FilePatternSelector returns null) falls through to the descriptor default;
        //    the indexing path already emits the malformed_settings diagnostic via PluginRootResolver, so
        //    this resolver swallows it (a duplicate would diverge the manifest from a full rebuild).
        List<String> overridePatterns = overrideFilePatterns(profile, pluginId);
        if (overridePatterns != null && !overridePatterns.isEmpty()) {
            FilePatternSelector overrideSelector = FilePatternSelector.of(pluginId, overridePatterns,
                    ignored -> { });
            if (overrideSelector != null) {
                return Optional.of(toFileSelector(overrideSelector));
            }
        }
        // 2. The descriptor configSchema `filePatterns` default list.
        List<String> defaultPatterns = descriptorFilePatterns(descriptor);
        if (defaultPatterns == null || defaultPatterns.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toFileSelector(FilePatternSelector.defaultOf(defaultPatterns)));
    }

    /** The {@code pluginSettings.<id>.filePatterns} list, or null when absent/non-list. */
    private static List<String> overrideFilePatterns(ProjectProfile profile, String pluginId) {
        if (profile == null) {
            return null;
        }
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null || !(pluginSettings.get(pluginId) instanceof Map<?, ?> nested)) {
            return null;
        }
        return stringList(nested.get("filePatterns"));
    }

    /** The descriptor {@code configSchema} {@code filePatterns} default glob list, or null when absent. */
    private static List<String> descriptorFilePatterns(PluginDescriptor descriptor) {
        if (descriptor.configSchema() == null) {
            return null;
        }
        for (PluginConfigKey key : descriptor.configSchema()) {
            if (key != null && "filePatterns".equals(key.key())) {
                return stringList(key.defaultValue());
            }
        }
        return null;
    }

    /**
     * Parses a settings/default value as a normalized list of non-blank strings; an unusable shape ⇒
     * null.
     *
     * <p>Feature 345 (final-review C3): a BARE SCALAR is read as a one-element pattern list. The
     * declared config type is {@code list<string>}, but a declaration may supply the single-pattern case
     * as a plain string, and before this a scalar fell through to {@code null} — the plugin's type domain
     * became <em>undeterminable</em> and it dropped out of the coverage census entirely, so a tree full
     * of files that plugin declares it reads could report a completeness denominator of zero and call
     * itself a "valid, empty index". That is precisely the confident-empty feature 345 exists to remove,
     * and it was reachable on the shipped plugin set (two default extractors declare their single glob
     * this way).
     *
     * <p>This is a tolerance for a declared VALUE SHAPE, not a plugin-specific constant: no plugin id,
     * pattern or module is named here, and every declaration — plugin descriptor default or
     * {@code retrieval-profile.yml} {@code pluginSettings.<id>.filePatterns} override — is read through
     * the same rule (constitution Principle I).
     */
    private static List<String> stringList(Object raw) {
        if (raw instanceof CharSequence scalar) {
            String single = scalar.toString();
            return single.isBlank() ? List.of() : List.of(single);
        }
        if (!(raw instanceof List<?> list)) {
            return null;
        }
        List<String> entries = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item != null && !item.toString().isBlank()) {
                entries.add(item.toString());
            }
        }
        return entries;
    }

    /**
     * Wraps a name-glob {@link FilePatternSelector} in a path-keyed {@link FileSelector} whose
     * {@code accepts(relativePath)} matches the bare file NAME (the {@link FilePatternSelector} contract:
     * match the file name, not the path). A relative path's file name = the segment after the last
     * {@code /} (paths are normalized to {@code /} separators across the codebase).
     */
    private static FileSelector toFileSelector(FilePatternSelector nameSelector) {
        return FileSelector.matching(relativePath -> {
            String normalized = relativePath.replace('\\', '/');
            int slash = normalized.lastIndexOf('/');
            String fileName = slash >= 0 ? normalized.substring(slash + 1) : normalized;
            return nameSelector.matches(fileName);
        });
    }
}
