package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.Position;
import com.github.javaparser.ast.Node;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class JpaEvidenceFactory {
    static final String PRODUCER = "jpa-hibernate";
    static final String DEFAULT_GENERATION = "artifacts-1";

    private JpaEvidenceFactory() {
    }

    static Evidence exact(Path projectRoot, Path file, Node node, String snippet, String reason, Confidence confidence) {
        Optional<com.github.javaparser.Range> range = node.getRange();
        if (range.isEmpty()) {
            // This branch has already announced reduced precision in its own reason text; it must not then
            // claim an exact locality. The path is all it knows (feature 338).
            return new Evidence(PRODUCER, relativize(projectRoot, file), null, null, snippet,
                    reason + " with reduced parser range precision", Confidence.HEURISTIC,
                    EvidencePrecision.FILE_LEVEL);
        }
        Position begin = range.get().begin;
        Position end = range.get().end;
        return new Evidence(PRODUCER, relativize(projectRoot, file), begin.line, end.line, snippet, reason, confidence,
                EvidencePrecision.EXACT_RANGE);
    }

    static Evidence diagnosticEvidence(Path projectRoot, Path file, String code, String message) {
        return new Evidence(PRODUCER, relativize(projectRoot, file), null, null, code, message, Confidence.HEURISTIC,
                EvidencePrecision.FILE_LEVEL);
    }

    static Diagnostic diagnostic(
            String code,
            DiagnosticSeverity severity,
            String message,
            Path projectRoot,
            Path path,
            List<String> affectedArtifactIds,
            List<Evidence> evidence,
            String action,
            String generationId,
            Map<String, Object> details
    ) {
        String sourcePath = relativize(projectRoot, path);
        List<Evidence> diagnosticEvidence = evidence == null || evidence.isEmpty()
                ? List.of(diagnosticEvidence(projectRoot, path, code, message))
                : evidence;
        return new Diagnostic(code, severity, message, affectedArtifactIds, sourcePath, diagnosticEvidence, action,
                generationId, PRODUCER, details == null ? Map.of() : details);
    }

    static String relativize(Path root, Path path) {
        Path absoluteRoot = root.toAbsolutePath().normalize();
        Path absolutePath = path.toAbsolutePath().normalize();
        if (absolutePath.startsWith(absoluteRoot)) {
            return absoluteRoot.relativize(absolutePath).toString();
        }
        return path.toString();
    }
}
