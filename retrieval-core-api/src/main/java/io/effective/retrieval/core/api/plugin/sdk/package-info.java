/**
 * Plugin author SDK utilities for the effective-retrieval framework.
 *
 * <p>This package provides four plugin-agnostic helpers that consolidate
 * patterns previously inlined across plugins (035–040). 042–045 plugins
 * SHOULD adopt these utilities instead of reimplementing the patterns.
 *
 * <ul>
 *   <li>{@link io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver}
 *       — resolves operator-configurable plugin-specific source roots from
 *       {@code pluginSettings.<pluginId>.roots}, relevant project
 *       {@code sourceRoots}, and default roots with metadata and safety
 *       checks. It also builds per-plugin include/exclude selectors from
 *       {@code pluginSettings.<pluginId>.include/exclude}.</li>
 *   <li>{@link io.effective.retrieval.core.api.plugin.sdk.PluginSettingsReader}
 *       — reads a single typed value from a plugin's settings map with
 *       per-key default and malformed-input handling.</li>
 *   <li>{@link io.effective.retrieval.core.api.plugin.sdk.RegexExtractorTemplate}
 *       — applies named regex patterns to file content and yields matches
 *       with 1-based line numbers for evidence.</li>
 *   <li>{@link io.effective.retrieval.core.api.plugin.sdk.XmlStaxStackParser}
 *       — walks XML with an element-path-aware StAX visitor pattern and
 *       safe-XML (no external entities, no DTD) configuration.</li>
 * </ul>
 *
 * <h2>Diagnostic codes emitted by the SDK</h2>
 *
 * The {@link io.effective.retrieval.core.api.plugin.sdk.PluginRootResolver}
 * and {@link io.effective.retrieval.core.api.plugin.sdk.PluginSettingsReader}
 * utilities emit diagnostics with codes namespaced to the CALLING plugin's id:
 *
 * <ul>
 *   <li>{@code <pluginId>.malformed_settings} — emitted exactly once when
 *       the relevant settings map or key has the wrong type, fails a range
 *       check, or contains a path-traversal entry. Severity: WARN.</li>
 *   <li>{@code <pluginId>.no_roots_match} — emitted exactly once by
 *       {@code PluginRootResolver} when the operator configured a non-empty
 *       roots list whose entries all resolve to nonexistent directories.
 *       Severity: WARN.</li>
 *   <li>{@code <pluginId>.unsafe_path} — emitted by root resolution or
 *       path-aware extraction context checks when a configured root or
 *       matched file would escape the project root, or when a matched file
 *       cannot be resolved safely (broken symlink, deleted mid-walk).
 *       Severity: WARN.</li>
 *   <li>{@code <pluginId>.defaults_displaced} — emitted exactly once by
 *       {@code PluginRootResolver} when configured project {@code sourceRoots}
 *       replace a plugin's non-empty built-in default roots, so a partially
 *       configured profile cannot silently shrink a plugin's scan scope.
 *       Severity: INFO.</li>
 * </ul>
 *
 * Plugin authors adopting these utilities SHOULD list all applicable codes in
 * their own {@code PluginDescriptor.diagnostics()} declaration so the codes
 * surface through the standard diagnostic channel.
 *
 * <h2>Thread-safety</h2>
 *
 * All four utilities are thread-safe after construction.
 * {@link io.effective.retrieval.core.api.plugin.sdk.PluginSettingsReader}
 * instances are immutable; the other three are stateless static helpers.
 *
 * @since 041
 */
package io.effective.retrieval.core.api.plugin.sdk;
