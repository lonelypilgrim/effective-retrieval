package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Feature 151 — the thin shared facade behind BOTH the {@code validate_refactoring} MCP tool and the
 * {@code validate-refactoring} CLI command (constitution V: one service, two surfaces — mirrors 086's
 * {@code FixContextService}). Resolves the active snapshot per call via the SAME store the read tools use and
 * delegates composition to the pure {@link ValidateRefactoringReadModel}.
 *
 * <p>Stateless. Never throws: an unbound project / missing/unreadable snapshot / unknown subject returns the
 * {@code validate_refactoring.not_indexed} envelope; an unparseable {@code changeType} returns
 * {@code validation.unsupported_change_type} (FR-015). Both error paths are NEVER reported as SAFE.
 */
public final class ValidateRefactoringService {

    private final ValidateRefactoringReadModel readModel = new ValidateRefactoringReadModel();

    /**
     * Compose the bounded validation result for {@code subjectId} + {@code changeTypeToken} against the index
     * at {@code projectRoot}.
     *
     * @param projectRoot     the active project root; {@code null} → not-indexed envelope
     * @param subjectId       the subject artifact id (one of the 5 v1 kinds)
     * @param changeTypeToken the wire change-type token; unparseable → unsupported_change_type envelope
     * @param newName         optional rename target
     * @param newSignature    optional signature-change target
     * @param newPath         optional move target
     * @param includeInferred default TRUE; when false, INFERRED/HEURISTIC findings drop
     * @param graphStore      the injected snapshot store (same load path the read tools use)
     */
    public ValidationResult validate(Path projectRoot, String subjectId, String changeTypeToken, String newName,
                                     String newSignature, String newPath, boolean includeInferred,
                                     GraphSnapshotStore graphStore) {
        Optional<ChangeType> changeType = ChangeType.parse(changeTypeToken);
        GraphSnapshot snapshot = resolveSnapshot(projectRoot, graphStore);
        // not-indexed is decided first (subject absence) by the read model when snapshot is null/empty; an
        // unparseable change type with a present subject yields unsupported_change_type (changeType==null).
        return readModel.validate(snapshot, subjectId, changeType.orElse(null), newName, newSignature, newPath,
                includeInferred);
    }

    private static GraphSnapshot resolveSnapshot(Path projectRoot, GraphSnapshotStore graphStore) {
        if (projectRoot == null || graphStore == null) {
            return null;
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        if (!Files.exists(snapshotPath)) {
            return null;
        }
        try {
            return graphStore.load(snapshotPath);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
