package io.effective.retrieval.core.api.plugin;

/**
 * Feature 157 (FR-012): generic plugin-capability tokens the incremental re-index consults via
 * {@link io.effective.retrieval.core.api.model.PluginDescriptor#capabilities()}. Core reads these
 * GENERICALLY (no plugin-id literals — plugin-first modularity); a plugin OPTS IN by declaring the
 * token in its descriptor's {@code capabilities} list.
 */
public final class IncrementalCapabilities {

    /**
     * Declares that EVERY extractor of the plugin emits artifacts/links ONLY for the file being
     * processed — it honors {@code ExtractionContext.accepts(relativePath)} for BOTH artifact and link
     * extraction and never derives an artifact for file X from the content of another file Y. Such a
     * plugin is "per-file-safe": reloading an UNCHANGED file's cached artifacts is provably identical
     * to re-extracting it, so the incremental fast path may skip its re-extraction. A plugin that does
     * NOT declare this token forces a full-rebuild fallback whenever it is active (FR-010/FR-012).
     */
    public static final String PER_FILE_SAFE = "incremental.per-file-safe";

    /**
     * Feature 163 (FR-004): declares that the plugin owns a SOURCE-FILE-LOCAL link emitter whose
     * full-tree re-parse the incremental path may BOUND to a resolution-aware closure of the change
     * set without altering the post-resolution link set. "Source-file-local link emission" = the
     * link's SOURCE is the file being parsed; a cross-file TARGET (e.g. a single-implementor-interface
     * redirect) still qualifies because the resolution-aware closure handles the cross-file dependency.
     *
     * <p>This is DISTINCT from {@link #PER_FILE_SAFE} (which is about per-file ARTIFACT extraction).
     * The token gates the ROUTER (core reads it generically — no plugin-id literals); the per-EXTRACTOR
     * "I re-parse and I am closure-safe THIS run" decision is the orthogonal
     * {@link LinkExtractor#boundedRelinkSafe(LinkContext)} marker (false by default), so only the
     * re-parsing extractor of a declaring plugin is bounded and the plugin's artifact-driven link
     * extractors keep unconditional re-link-all.
     */
    public static final String BOUNDED_RELINK_SAFE = "incremental.bounded-relink-safe";

    /**
     * The plugin derives facts from multiple admitted project inputs. Re-extract its project inputs
     * on every actual indexing attempt and never replay a whole-plugin extraction snapshot or stale
     * links after failure. Other producers can still use their declared incremental capabilities.
     */
    public static final String PROJECT_INPUTS = "incremental.project-inputs";

    private IncrementalCapabilities() {
    }
}
