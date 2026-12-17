package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface RetrievalPlugin {
    PluginDescriptor descriptor();
    default Optional<EmbeddingProjection> embedding() { return Optional.empty(); }

    /**
     * Exhaustive case-sensitive file suffixes for per-path attribution across all supported roots
     * and settings. A missing suffix rules out an unknown match. A present suffix proves nothing.
     * Declare only simple extensions such as {@code .xml}. Leave empty if any input is uncertain.
     * Independent of extraction, coverage counts and incremental reuse eligibility.
     */
    default Set<String> receiptInputSuffixes() {
        return Set.of();
    }

    default List<ArtifactExtractor> artifactExtractors() {
        return List.of();
    }

    /**
     * Identify derived artifact IDs that changed due to a binding in another file.
     * Called on the combined extraction result before links or index writes. A non-empty
     * result triggers a full rebuild on an incremental run. On a full rebuild, prior IDs
     * withdrawn because of the new binding explain derived-artifact removals.
     */
    default Set<String> reboundArtifactIds(List<Artifact> artifacts, Set<String> priorArtifactIds) {
        return Set.of();
    }

    /** Opt in to exact prior facts while retaining the existing rebind and shrink-guard protocol. */
    default Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
        return reboundArtifactIds(artifacts, context.priorArtifactIds());
    }

    /**
     * Feature 122 (FR-012, D7): optional plugin-supplied DATA for the framework-agnostic core dedup
     * conflict hook. When two same-id artifacts carry differing opaque {@code versionBand} values, the
     * coordinator uses this plan (sentinel band, confidence, framework/axis/pluginId, diagnostic code)
     * to rewrite the survivor and register a path-scope conflict — core never names {@code jpa-*}.
     * Default: empty (the plugin does not participate in version-conflict resolution).
     */
    default Optional<VersionConflictPlan> versionConflictPlan() {
        return Optional.empty();
    }

    default List<LinkExtractor> linkExtractors() {
        return List.of();
    }

    /**
     * Feature 490 (research R7): an opaque string naming the EFFECTIVE value of any index input this plugin
     * resolves from a built-in default rather than from a profile key. {@code ProfileInputHash} already hashes
     * {@code pluginSettings}, so an edited key moves the hash; this covers a changed built-in default, where the
     * YAML is byte-identical (the 351 tokenization-mode pattern). Core never interprets the value.
     *
     * <p>Default {@code ""}: the plugin contributes nothing, and the hash is byte-identical to the pre-490
     * hash, so no existing index full-rebuilds on upgrade.
     */
    default String indexInputFingerprint(ProjectProfile profile) {
        return "";
    }

    default List<RoleClassifier> roleClassifiers() {
        return List.of();
    }

    /**
     * Feature 163 (FR-002/RISK-3): optional plugin-supplied deriver mapping one artifact to the OPAQUE
     * resolution keys its presence affects — the basis for the resolution-aware bounded-relink closure.
     * A plugin that owns a {@code BOUNDED_RELINK_SAFE} link extractor supplies this so core can derive a
     * change set's affected keys from cached∪fresh artifacts WITHOUT re-parsing, minting key strings with
     * the SAME normalization its extractor captured (key parity). Default: empty — the plugin does not
     * participate in bounded re-link (core falls back to re-link-all for its extractors).
     */
    default Optional<ResolutionKeyDeriver> resolutionKeyDeriver() {
        return Optional.empty();
    }

    /**
     * Optional: derive a high-signal, deterministic, search-friendly one-paragraph
     * summary from the artifact's structured fields. Called by IndexingCoordinator
     * before persistence; the returned value replaces {@code Artifact.summary}.
     *
     * <p>Default implementation preserves the existing templated stub. Plugins
     * override this to produce richer summaries built from their own
     * {@code fields} map (no LLM, no network, no extra I/O) — feature 051
     * (Phase C Task 6).
     *
     * <p>Contract per D5/D8:
     * <ul>
     *   <li>MUST be deterministic for the same input artifact.
     *   <li>MUST return non-null, non-blank string (the 048 contract test
     *       extension verifies this once 051 lands).
     *   <li>SHOULD complete in &lt;2 ms per artifact (microbench gate per
     *       Phase C risk register — 035 made indexing async; slow
     *       summarize() degrades throughput).
     *   <li>MUST NOT throw — fallback to {@code artifact.summary()} when
     *       fields are absent or malformed.
     * </ul>
     */
    default String summarize(Artifact artifact) {
        return artifact.summary();
    }

    /**
     * Feature 249 (FR-001, D1): optional plugin-supplied entrypoint-kind declarations — the additive SDK
     * hook by which a plugin tells core which artifact {@code kind()} is an entrypoint and how to resolve
     * its handler (an ordered link-type chain; EMPTY chain = SELF). Core builds an
     * {@code EntrypointKindRegistry} from all loaded plugins' declarations and consults it in
     * {@code trace_boundary_flow} (forward), so entrypoint recognition is plugin-contributed rather than a
     * hardcoded core constant. Strictly additive: a plugin that does not override this contributes no
     * entrypoint kinds and is otherwise unchanged (SC-006). Default: empty.
     */
    default List<EntrypointKindDeclaration> entrypointKinds() {
        return List.of();
    }

    /**
     * Feature 337 (FR-001a) — optional plugin-supplied structural-plausibility rules: the additive SDK
     * hook by which a plugin states that one of ITS artifact kinds implies one of ITS link types, so
     * core can detect a generation that lost a whole edge family without core knowing what any of those
     * names mean. Core builds a {@code StructuralPlausibilityRegistry} from all loaded plugins'
     * declarations and evaluates it against the persisted manifest counts on the serving path.
     *
     * <p>Mirrors {@link #entrypointKinds()} deliberately: same additive shape, same "no core-seeded
     * defaults" rule (feature 249 D4). Core holds NO built-in rule — a tree in which no plugin declares
     * one reports every generation clean, which is why the owning plugin's declaration is asserted
     * directly by a test rather than assumed.
     *
     * <p>Strictly additive: a plugin that does not override this contributes no rules and is otherwise
     * unchanged. Default: empty.
     */
    default List<StructuralPlausibilityRule> structuralPlausibilityRules() {
        return List.of();
    }

    /**
     * Feature 499 — the artifact kinds whose records this plugin builds from sites in SEVERAL source
     * files (cross-file aggregates), so the platform can keep an incremental re-index equal to a full one.
     *
     * <p><b>The contract a declared kind takes on.</b> The plugin emits one <em>contribution</em> per
     * (artifact id, source file) instead of one record per run: its evidence comes from that file alone,
     * collapsed, ordered and capped by {@code AggregateEvidence.assemble}, and every other component
     * (kind, module, name, qualified name, summary, searchable text, source location, fields, producer)
     * is a function of the id. The platform caches each file's contributions with that file, so a reload
     * of unchanged files plus a re-extraction of changed ones reproduces exactly the contributions a full
     * run makes.
     *
     * <p><b>What the platform does with them.</b> In the shared dedup step it assembles one record per id
     * from all its contributions: evidence unioned through {@code AggregateEvidence.assemble}, no
     * {@code index.duplicate_artifact_merged} diagnostic and no {@code duplicateOccurrenceCount}, and the
     * record counts once in plugin status and role diagnostics. Contributions that disagree on any
     * non-evidence component are not assembled: they take the ordinary duplicate merge, WARN and count
     * included, so a producer that breaks the contract stays visible.
     *
     * <p>Declare only kinds this plugin itself produces: the platform matches a declared kind on
     * {@code Artifact.kind()} whoever emitted it, so declaring another plugin's kind would silence that
     * plugin's same-producer duplicates too. Role diagnostics other than {@code role.unknown}
     * ({@code role.invalid}, {@code role.ambiguous}, {@code role.failed}) are raised per contribution, so a
     * role classifier for an aggregate kind would see one diagnostic per file.
     *
     * <p>Only a per-file-safe plugin needs this; a plugin that re-extracts everything every run is exact
     * already. Strictly additive. Default: empty.
     */
    default Set<String> crossFileAggregateKinds() {
        return Set.of();
    }
}
