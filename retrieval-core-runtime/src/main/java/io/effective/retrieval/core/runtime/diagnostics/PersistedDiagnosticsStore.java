package io.effective.retrieval.core.runtime.diagnostics;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class PersistedDiagnosticsStore {
    public void saveCodes(Path file, List<Diagnostic> diagnostics) {
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, diagnostics.stream().map(Diagnostic::code).sorted().toList());
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to save diagnostics " + file, ex);
        }
    }

    public List<String> loadCodes(Path file) {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            return Files.readAllLines(file);
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to load diagnostics " + file, ex);
        }
    }
}
