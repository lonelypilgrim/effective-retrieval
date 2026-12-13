package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.javaparse.JavaParseSettings;
import java.util.function.Consumer;

/**
 * Feature 241 (T040/FR-010, contracts/java-parse-settings.md "Backward compatibility"): resolves
 * whether the opt-in symbol-solver lane is enabled, honoring the two-key precedence:
 *
 * <ol>
 *   <li>{@code java-parse.enrichers.symbolSolver} — the new CANONICAL control. When present
 *       ({@code on}/{@code off}) it WINS.</li>
 *   <li>{@code java-source.symbolSolver} — the LEGACY control. Honored silently when the new key is
 *       ABSENT (no superseded/precedence diagnostic — the plan-critique dropped that code).</li>
 * </ol>
 *
 * <p>The new-key value is read via {@link JavaParseSettings#symbolSolverOverride()}. Malformed
 * {@code java-parse} settings are surfaced once by the parse seam ({@link
 * io.effective.retrieval.javaparse.ParseService}), so this resolver uses a no-op sink for that block to
 * avoid duplicate WARNs; the legacy {@code java-source} block's own malformed diagnostics still flow to
 * {@code diagnosticSink}.
 */
final class SymbolSolverActivation {

    private SymbolSolverActivation() {
    }

    /** Resolve the effective symbol-solver lane gate for {@code profile}. */
    static boolean resolve(ProjectProfile profile, Consumer<Diagnostic> diagnosticSink) {
        JavaParseSettings parseSettings = JavaParseSettings.from(profile, d -> { });
        if (parseSettings.symbolSolverOverride().isPresent()) {
            return parseSettings.symbolSolverOverride().get();
        }
        // New key absent ⇒ honor the legacy java-source.symbolSolver (its own malformed WARNs flow out).
        return JavaSourceSettings.from(profile, diagnosticSink).symbolSolverEnabled();
    }
}
