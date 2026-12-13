package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 256 — the OFBiz {@code ArtifactExtractor} (XML side; plan §1). Discovers entitymodel
 * files; on empty discovery returns immediately (the FR-011 activation gate — NO mint, NO salvage
 * pre-scan). Otherwise mints modeled {@code db.table} (EXACT) + salvage pre-scan {@code db.table}
 * (HEURISTIC) and emits the view-skip / conflict / parse-failure diagnostics.
 */
public final class OfbizEntityModelExtractor implements ArtifactExtractor {

    @Override
    public List<Artifact> extract(Path projectRoot, ExtractionContext context) {
        ProjectProfile profile = context.projectProfile();
        FilePatternSelector selector = resolveSelector(profile, context::emit);
        OfbizModel model = OfbizEntityDiscovery.discover(projectRoot, selector, context::accepts);

        // FR-011 / SC-008 activation gate: empty discovery → fully inert (no mint, no salvage pre-scan,
        // no diagnostics, no AST walk). Symmetric with the link extractor.
        if (model.isEmpty()) {
            return List.of();
        }

        String generationId = generationId(profile);

        // Budget the fan-out view-skip code (the artifact phase owns the XML-declaration view skips).
        context.budgetDiagnostics(OfbizRetrievalPlugin.DIAG_VIEW_ENTITY_SKIPPED,
                OfbizRetrievalPlugin.DIAGNOSTIC_SAMPLE_LIMIT);

        // 1. Modeled <entity> mints (EXACT).
        List<OfbizTableArtifactFactory.TableMint> mints = new ArrayList<>();
        for (OfbizEntityModel entity : model.entities()) {
            mints.add(new OfbizTableArtifactFactory.TableMint(
                    OfbizTableIdentity.physicalTableName(entity), entity.entityName(),
                    entity.sourcePath(), entity.line(), Confidence.EXACT, generationId));
        }

        // 2. Salvage pre-scan mints (HEURISTIC) for unmodeled, non-view, literal delegator entities.
        mints.addAll(salvageMints(projectRoot, model, generationId, context));

        List<Artifact> tables = OfbizTableArtifactFactory.tables(mints);

        // 3. View-skip diagnostics (one budgeted INFO per distinct <view-entity> declaration).
        for (OfbizEntityModel view : model.views()) {
            context.emitBudgeted(viewSkipped(view, generationId));
        }

        // 4. Entity-name conflicts (bounded WARN, one per conflict).
        for (OfbizModel.EntityNameConflict conflict : model.conflicts()) {
            context.emit(conflictDiagnostic(conflict, generationId));
        }

        // 5. Per-file parse failures (bounded WARN, one per malformed file).
        for (OfbizModel.ParseFailure failure : model.parseFailures()) {
            context.emit(parseFailure(failure, generationId));
        }

        context.flushDiagnosticBudgets();
        return tables;
    }

    /** The artifact-phase salvage pre-scan (T075): mint unmodeled-entity {@code db.table} nodes. */
    private static List<OfbizTableArtifactFactory.TableMint> salvageMints(Path projectRoot,
            OfbizModel model, String generationId, ExtractionContext context) {
        List<OfbizTableArtifactFactory.TableMint> mints = new ArrayList<>();
        for (OfbizDelegatorScanner.ResolvedCall call
                : OfbizDelegatorScanner.scan(projectRoot, context::accepts)) {
            if (!call.isLiteral() || call.entityName() == null) {
                continue;
            }
            String entityName = call.entityName();
            // Known view → suppress (no salvage node; the view-skip is owned at declaration / link side).
            if (model.knownViews().contains(entityName)) {
                continue;
            }
            // Modeled → the EXACT mint already covers it; no salvage node needed (it converges anyway,
            // but minting via the modeled physical name is cleaner). Skip here; the modeled mint owns it.
            if (model.entityMap().containsKey(entityName)) {
                continue;
            }
            String physical = OfbizTableIdentity.javaNameToDbName(entityName);
            mints.add(new OfbizTableArtifactFactory.TableMint(physical, entityName,
                    call.sourcePath(), call.line(), Confidence.HEURISTIC, generationId));
        }
        return mints;
    }

    private static Diagnostic viewSkipped(OfbizEntityModel view, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("viewName", view.entityName());
        details.put("sourcePath", view.sourcePath());
        details.put("line", view.tagEndLine());
        return new Diagnostic(OfbizRetrievalPlugin.DIAG_VIEW_ENTITY_SKIPPED, DiagnosticSeverity.INFO,
                "OFBiz view-entity is not a physical table and was skipped: " + view.entityName(),
                List.of(), view.sourcePath(), List.of(),
                "No db.table is minted for a view-entity; query its member entities instead.",
                generationId, OfbizRetrievalPlugin.PRODUCER, details);
    }

    private static Diagnostic conflictDiagnostic(OfbizModel.EntityNameConflict conflict,
            String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("entityName", conflict.entityName());
        details.put("winningTable", conflict.winningTable());
        details.put("winningPath", conflict.winningPath());
        details.put("winningLine", conflict.winningLine());
        details.put("losingTable", conflict.losingTable());
        details.put("losingPath", conflict.losingPath());
        details.put("losingLine", conflict.losingLine());
        return new Diagnostic(OfbizRetrievalPlugin.DIAG_ENTITY_NAME_CONFLICT, DiagnosticSeverity.WARN,
                "OFBiz entity-name " + conflict.entityName() + " resolves to divergent table names; "
                        + conflict.winningTable() + " (lexicographically-smallest path) wins",
                List.of(), conflict.winningPath(), List.of(),
                "Align the table-name overrides or accept the first-wins resolution.",
                generationId, OfbizRetrievalPlugin.PRODUCER, details);
    }

    private static Diagnostic parseFailure(OfbizModel.ParseFailure failure, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourcePath", failure.sourcePath());
        details.put("reason", failure.reason());
        return new Diagnostic(OfbizRetrievalPlugin.DIAG_XML_PARSE_FAILURE, DiagnosticSeverity.WARN,
                "Unable to parse OFBiz entitymodel file: " + failure.sourcePath(),
                List.of(), failure.sourcePath(), List.of(),
                "Fix the XML syntax or exclude this entitymodel file.",
                generationId, OfbizRetrievalPlugin.PRODUCER, details);
    }

    static FilePatternSelector resolveSelector(ProjectProfile profile,
            java.util.function.Consumer<Diagnostic> diagnosticSink) {
        if (profile == null) {
            return OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR;
        }
        Map<String, Object> pluginSettings = profile.pluginSettings();
        if (pluginSettings == null) {
            return OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR;
        }
        Object settings = pluginSettings.get(OfbizEntityDiscovery.PLUGIN_ID);
        if (!(settings instanceof Map<?, ?> map)) {
            return OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR;
        }
        Object patterns = map.get("filePatterns");
        if (!(patterns instanceof List<?> rawList)) {
            return OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR;
        }
        List<String> filePatterns = rawList.stream()
                .filter(e -> e instanceof String)
                .map(e -> (String) e)
                .toList();
        if (filePatterns.isEmpty()) {
            return OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR;
        }
        FilePatternSelector override =
                FilePatternSelector.of(OfbizEntityDiscovery.PLUGIN_ID, filePatterns, diagnosticSink);
        return override != null ? override : OfbizEntityDiscovery.DEFAULT_FILE_PATTERN_SELECTOR;
    }

    static String generationId(ProjectProfile profile) {
        if (profile == null || profile.profileHash() == null || profile.profileHash().isBlank()) {
            return "artifacts-1";
        }
        return profile.profileHash();
    }
}
