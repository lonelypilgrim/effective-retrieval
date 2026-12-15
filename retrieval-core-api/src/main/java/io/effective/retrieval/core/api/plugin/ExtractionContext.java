package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.DiagnosticSummary;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.version.VersionEvidence;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

public class ExtractionContext {
    private final ProjectProfile projectProfile;
    private final ArtifactLookup artifactLookup;
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<DiagnosticSummary> diagnosticSummaries = new ArrayList<>();
    private final Map<String, DiagnosticBudget> diagnosticBudgets = new LinkedHashMap<>();
    // Feature 098: project-wide file selection. Accept-all by default (back-compat); the
    // IndexingCoordinator sets the resolved selector before extraction. File-walking extractors
    // consult accepts(relativePath) before reading so excluded files produce no artifacts/links.
    private FileSelector fileSelector = FileSelector.acceptAll();
    private FileSelector pluginFileSelector = FileSelector.acceptAll();
    // Feature 098 (FR-003b): always-on secret-skip base, applied before the user selector. Default is
    // "nothing is secret" so contexts not wired by the coordinator (e.g. plugin unit tests) are
    // unaffected; the coordinator installs the real secret predicate.
    private Predicate<String> secretSkip = path -> false;
    // Feature 517: the run's project file selection for reading other files as inputs (never for emitting
    // artifacts). Accept-all until the coordinator sets it; ignores the incremental change selector and the
    // plugin selector by construction.
    private FileSelector projectInputSelector = FileSelector.acceptAll();
    private boolean projectInputDependence;
    private long excludedFileCount;
    private long pluginExcludedFileCount;
    private String pluginId = "plugin";
    // Feature 099 (perf): the project root is invariant for a context's whole extraction run, so its
    // realpath is resolved once instead of per candidate file (large-repo hot path).
    private Path realProjectRootKey;
    private Path realProjectRootValue;
    // Feature 122 (D1): the per-run framework-version decision store. Empty default so contexts not
    // wired by the coordinator (e.g. plugin unit tests) see a working, no-decisions store; the
    // coordinator installs the single shared run store before extraction/linking.
    private FrameworkSelectionStore frameworkSelectionStore = FrameworkSelectionStore.empty();
    // Feature 122 (FR-005, D2): the generic project-scope POM version evidence the coordinator's pre-pass
    // collected; a plugin reads it back by coordinate. Empty until the coordinator installs it.
    private List<VersionEvidence> pomVersionEvidence = List.of();
    // Feature 241 (FR-003/SC-003, D3): the per-run, type-neutral parse-state holder (parse cache +
    // P2 bytecode-fact index). Default is a fresh empty holder so contexts not wired by the
    // coordinator (e.g. plugin unit tests) still get a working store; the coordinator installs the
    // single shared run holder before extraction/linking — exactly like frameworkSelectionStore.
    private ParseRunState parseRunState = ParseRunState.create();
    // Feature 533 (research D6, FR-018): sees every emitted diagnostic once, before a budget samples it. Null is
    // HEAD's behaviour exactly.
    private java.util.function.Consumer<Diagnostic> skipObserver;

    private final String indexInputFingerprint;

    public ExtractionContext(ProjectProfile projectProfile, ArtifactLookup artifactLookup) {
        this(projectProfile, artifactLookup, "");
    }

    public ExtractionContext(ProjectProfile projectProfile, ArtifactLookup artifactLookup, String fingerprint) {
        this.projectProfile = projectProfile;
        this.artifactLookup = artifactLookup;
        this.indexInputFingerprint = fingerprint == null ? "" : fingerprint;
    }

    /** Opaque input value supplied by this plugin during planning of the current indexing attempt. */
    public String indexInputFingerprint() {
        return indexInputFingerprint;
    }

    public ProjectProfile projectProfile() {
        return projectProfile;
    }

    public ArtifactLookup artifactLookup() {
        return artifactLookup;
    }

    /** Feature 098: the resolved project-wide file selector (accept-all until the coordinator sets it). */
    public FileSelector fileSelector() {
        return fileSelector;
    }

    /** Feature 098: installed by the IndexingCoordinator from the resolved profile. Null → accept-all. */
    public void setFileSelector(FileSelector fileSelector) {
        this.fileSelector = fileSelector == null ? FileSelector.acceptAll() : fileSelector;
    }

    /** Feature 517: the run's project file selection, for {@link #acceptsProjectInput}. Null → accept-all. */
    public void setProjectInputSelector(FileSelector projectInputSelector) {
        this.projectInputSelector = projectInputSelector == null ? FileSelector.acceptAll() : projectInputSelector;
    }

    /**
     * Feature 517: may an extractor READ {@code file} as an input to a value it computes for another file
     * (a constant's declaration, say)? Applies path safety, the secret-skip base and the run's project file
     * selection; ignores the incremental change selector and the plugin's own selector, so an unchanged file
     * stays readable on an incremental run. Emission stays gated by {@link #accepts(Path, Path)}. Rejections
     * are neither counted nor diagnosed: the artifact extractors that own those files already do both.
     */
    public boolean acceptsProjectInput(Path projectRoot, Path file) {
        if (projectRoot == null || file == null) {
            return false;
        }
        String relativePath = relativize(projectRoot, file);
        try {
            if (!file.toRealPath().startsWith(realProjectRoot(projectRoot))) {
                return false;
            }
        } catch (IOException ex) {
            return false;
        }
        return relativePath != null && !secretSkip.test(relativePath) && projectInputSelector.accepts(relativePath);
    }

    /**
     * Feature 517 (FR-011): this plugin computed a value that depends on another project source file in this
     * generation, so its output for one file can change when a different file changes. Idempotent.
     */
    public void recordProjectInputDependence() {
        projectInputDependence = true;
    }

    /** Feature 517: whether {@link #recordProjectInputDependence} was called on this context. */
    public boolean projectInputDependenceRecorded() {
        return projectInputDependence;
    }

    /** Feature 099: plugin-specific selector refinement. Null → accept-all. */
    public void setPluginFileSelector(FileSelector pluginFileSelector) {
        this.pluginFileSelector = pluginFileSelector == null ? FileSelector.acceptAll() : pluginFileSelector;
    }

    /** Feature 099: plugin id used for plugin-scoped diagnostics emitted by this context. */
    public void setPluginId(String pluginId) {
        if (pluginId != null && !pluginId.isBlank()) {
            this.pluginId = pluginId;
        }
    }

    /** Feature 098 (FR-003b): installs the always-on secret-skip base. Null → nothing is secret. */
    public void setSecretSkip(Predicate<String> secretSkip) {
        this.secretSkip = secretSkip == null ? path -> false : secretSkip;
    }

    /** Feature 122 (D1): installed by the IndexingCoordinator as the single shared run store. Null → empty(). */
    public void setFrameworkSelectionStore(FrameworkSelectionStore frameworkSelectionStore) {
        this.frameworkSelectionStore = frameworkSelectionStore == null
                ? FrameworkSelectionStore.empty()
                : frameworkSelectionStore;
    }

    /** Feature 122 (D1): the per-run framework-version decision store (empty default until injected). */
    public FrameworkSelectionStore frameworkSelectionStore() {
        return frameworkSelectionStore;
    }

    /** Feature 122 (FR-005, D2): installed by the coordinator from the POM pre-pass. Null → empty. */
    public void setPomVersionEvidence(List<VersionEvidence> pomVersionEvidence) {
        this.pomVersionEvidence = pomVersionEvidence == null ? List.of() : List.copyOf(pomVersionEvidence);
    }

    /** Feature 122 (FR-005, D2): the generic project-scope POM version evidence for plugin band resolution. */
    public List<VersionEvidence> pomVersionEvidence() {
        return pomVersionEvidence;
    }

    /** Feature 241 (D3): installed by the IndexingCoordinator as the single shared run holder. Null → create(). */
    public void setParseRunState(ParseRunState parseRunState) {
        this.parseRunState = parseRunState == null ? ParseRunState.create() : parseRunState;
    }

    /**
     * Feature 241 (FR-003/SC-003, D3): the per-run shared parse-state holder, inherited by
     * {@link LinkContext}. The {@code retrieval-java-parse} library stores its parse cache (and the P2
     * bytecode-fact index) here so a Java file is parsed once per run across all extractors. Empty
     * default until the coordinator injects the single shared holder.
     */
    public ParseRunState parseRunState() {
        return parseRunState;
    }

    /**
     * Feature 098: consult file selection for a project-root-relative path before reading it. Returns
     * true when the file should be processed. The secret-skip base (FR-003b) is applied first and
     * unconditionally — a secret file is rejected even when a user {@code include} would match it —
     * and is NOT counted toward {@code profile.files_excluded} (it keeps its own concern). Each user
     * {@code include}/{@code exclude} rejection is counted so the coordinator can emit a single
     * aggregate {@code profile.files_excluded} diagnostic per run (FR-008).
     */
    public boolean accepts(String relativePath) {
        if (relativePath == null) {
            return false;
        }
        if (secretSkip.test(relativePath)) {
            return false;
        }
        if (fileSelector.accepts(relativePath)) {
            if (pluginFileSelector.accepts(relativePath)) {
                return true;
            }
            pluginExcludedFileCount++;
            return false;
        } else {
            excludedFileCount++;
            return false;
        }
    }

    /**
     * Feature 100 (FR-016): returns a {@link Predicate}{@code <String>} that accepts
     * project-root-relative paths using the same path-safety + selection logic as
     * {@link #accepts(Path, Path)}. Replaces the 9 inlined lambdas of the form:
     * <pre>{@code relativePath -> context.accepts(projectRoot, projectRoot.resolve(relativePath))}</pre>
     *
     * <p>The returned predicate is safe to call multiple times; the project-root realpath is cached
     * per context (same as the path-aware overload).
     *
     * @param projectRoot the project root (anchor for path-safety checks and resolution)
     * @return a predicate accepting relative paths safe to read under this context
     */
    public Predicate<String> pathAwareAcceptor(Path projectRoot) {
        return relativePath -> accepts(projectRoot, projectRoot.resolve(relativePath));
    }

    /**
     * Feature 099: path-aware acceptance for file walkers that have the matched {@link Path}.
     * Symlinks or other canonical paths that escape the project root are rejected before the
     * project/global/plugin selectors run, so an accepted glob cannot cause an extractor to read
     * outside the indexed project.
     */
    public boolean accepts(Path projectRoot, Path file) {
        if (projectRoot == null || file == null) {
            return false;
        }
        String relativePath = relativize(projectRoot, file);
        try {
            Path realProjectRoot = realProjectRoot(projectRoot);
            Path realFile = file.toRealPath();
            if (!realFile.startsWith(realProjectRoot)) {
                emit(unsafeMatchedFileDiagnostic(relativePath,
                        "Matched file escapes project root: " + relativePath,
                        "matched_file_escapes_project_root"));
                return false;
            }
        } catch (IOException ex) {
            // Broken symlink, file deleted mid-walk, or permission failure: reject, but leave an
            // operator-visible trace instead of silently dropping the file from the graph.
            emit(unsafeMatchedFileDiagnostic(relativePath,
                    "Matched file cannot be resolved safely: " + relativePath,
                    "matched_file_unresolvable"));
            return false;
        }
        return accepts(relativePath);
    }

    private Path realProjectRoot(Path projectRoot) throws IOException {
        if (!projectRoot.equals(realProjectRootKey)) {
            realProjectRootValue = projectRoot.toRealPath();
            realProjectRootKey = projectRoot;
        }
        return realProjectRootValue;
    }

    /** Feature 099: number of files rejected only by the plugin selector. */
    public long pluginExcludedFileCount() {
        return pluginExcludedFileCount;
    }

    /** Feature 099: the currently installed plugin-specific selector. */
    public FileSelector pluginFileSelector() {
        return pluginFileSelector;
    }

    /** Feature 099: effective global AND plugin selector for tests and simple callers. */
    public FileSelector effectiveFileSelector() {
        return fileSelector.refinedBy(pluginFileSelector);
    }

    /** Feature 098: number of files this context rejected via {@link #accepts(String)} (FR-008). */
    public long excludedFileCount() {
        return excludedFileCount;
    }

    public void emit(Diagnostic diagnostic) {
        observe(diagnostic);
        diagnostics.add(diagnostic);
    }

    /**
     * Feature 533 (research D6, FR-018): the run's skip-receipt tap. The observer is offered every diagnostic this
     * context emits, through {@link #emit} or {@link #emitBudgeted}, exactly once and BEFORE a diagnostic budget
     * decides whether to keep it as a sample, so a budget that keeps 5 of 500 skips still lets all 500 be counted.
     * It does not change {@link #diagnostics()} or {@link #diagnosticSummaries()}. Which diagnostics are skips is
     * the observer's decision ({@code SkipReceiptRules}).
     */
    public void setSkipObserver(java.util.function.Consumer<Diagnostic> observer) {
        this.skipObserver = observer;
    }

    private void observe(Diagnostic diagnostic) {
        if (skipObserver != null && diagnostic != null) {
            skipObserver.accept(diagnostic);
        }
    }

    public void budgetDiagnostics(String code, int sampleLimit) {
        DiagnosticBudget existing = diagnosticBudgets.get(code);
        if (existing != null) {
            if (existing.sampleLimit() != sampleLimit) {
                throw new IllegalArgumentException("diagnostic budget for " + code
                        + " already exists with sampleLimit " + existing.sampleLimit());
            }
            return;
        }
        diagnosticBudgets.put(code, new DiagnosticBudget(code, sampleLimit));
    }

    public void emitBudgeted(Diagnostic diagnostic) {
        DiagnosticBudget budget = diagnosticBudgets.get(diagnostic.code());
        if (budget == null) {
            emit(diagnostic);
            return;
        }
        observe(diagnostic);
        budget.record(diagnostic, diagnostics::add);
    }

    public void flushDiagnosticBudgets() {
        diagnosticBudgets.values().stream()
                .map(DiagnosticBudget::summary)
                .flatMap(Optional::stream)
                .forEach(this::summarize);
    }

    public void summarize(DiagnosticSummary summary) {
        diagnosticSummaries.add(summary);
    }

    public List<Diagnostic> diagnostics() {
        return List.copyOf(diagnostics);
    }

    public List<DiagnosticSummary> diagnosticSummaries() {
        return List.copyOf(diagnosticSummaries);
    }

    private Diagnostic unsafeMatchedFileDiagnostic(String relativePath, String message, String reason) {
        String generationId = projectProfile == null || projectProfile.profileHash() == null
                || projectProfile.profileHash().isBlank()
                ? "artifacts-1"
                : projectProfile.profileHash();
        return new Diagnostic(pluginId + ".unsafe_path", DiagnosticSeverity.WARN,
                message,
                List.of(), "retrieval-profile.yml", List.of(),
                "Remove the symlink or move the target inside the project root.",
                generationId, pluginId,
                Map.of("path", relativePath, "reason", reason));
    }

    private String relativize(Path projectRoot, Path file) {
        try {
            return projectRoot.toAbsolutePath().normalize()
                    .relativize(file.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (IllegalArgumentException ex) {
            return file.toString().replace('\\', '/');
        }
    }
}
