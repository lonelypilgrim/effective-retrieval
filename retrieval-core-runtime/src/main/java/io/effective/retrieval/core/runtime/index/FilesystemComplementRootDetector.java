package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 349 (FR-002..FR-005) — turns the scan's conventional-directory candidates into resolved
 * roots carrying origin {@value #ORIGIN}.
 *
 * <p><b>Its resource-kind roots are filtered by the resolver, and that filter is load-bearing.</b>
 * This detector proposes all four kinds; {@link ProjectProfileResolver} keeps a complement
 * {@code resource.*} root only when a NAMED detector already published that kind. A resolved
 * {@code resource.main} / {@code resource.test} root does not merely add scope — it <b>replaces</b> a
 * plugin's built-in default roots (feature 099, {@code PluginRootResolver.resolveScope}). Several
 * config plugins default to the WHOLE TREE: {@code LiquibaseRetrievalPlugin} asks for
 * {@code RESOURCE_MAIN}/{@code RESOURCE_TEST}/{@code SQL_SOURCE} with default {@code List.of(".")}.
 * So on a project that previously resolved no roots at all, Liquibase scanned everything and found a
 * changelog at {@code db/changelog.xml}; had this detector published a {@code resource.main} root,
 * Liquibase would have been narrowed to {@code src/main/resources} and <b>silently stopped finding
 * it</b>.
 *
 * <p>That is a coverage regression, not a tightening, and it was caught by a shipped contract test
 * ({@code PerPluginDeclaredEqualsEmittedTest}) during the first full {@code verify} of this feature.
 *
 * <p><b>It is a complement, not a replacement.</b> The named detectors keep resolving by name — a
 * pom's {@code <modules>} chain, a settings {@code include}, a component container — because
 * provenance is the product. If only this detector ran, Liferay would index but every root would say
 * "found by looking", and Fineract's 37 declared modules would lose the names Gradle gave them.
 * Precedence (FR-011) resolves the overlap in {@link ProjectRootInventory}.
 *
 * @since 349
 */
class FilesystemComplementRootDetector {

    static final String ORIGIN = "filesystem-complement";


    ProjectRootInventory detect(Path projectRoot, ProjectDirectoryScan.Result scan) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<ProjectProfileRootResolver.ResolvedRoot> roots = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<String> modulePaths = new ArrayList<>();

        for (ProjectDirectoryScan.Candidate candidate : scan.candidates()) {
            if (!staysUnderRoot(root, candidate.path())) {
                // The containment rule is least-privilege (feature 260), not tidiness — which is why
                // the terminal fallback must not re-admit a path refused here (FR-022b).
                diagnostics.add(skip(candidate.path(),
                        ConventionalSourceLayout.SYMLINK_ESCAPES_PROJECT_ROOT));
                continue;
            }
            String modulePath = owningModule(candidate.path());
            roots.add(new ProjectProfileRootResolver.ResolvedRoot(candidate.kind(),
                    candidate.kind().name(), candidate.path(), ORIGIN,
                    modulePath.isEmpty() ? null : modulePath, true, null));
            if (!modulePath.isEmpty()) {
                modulePaths.add(modulePath);
            }
        }
        return new ProjectRootInventory(modulePaths, roots, diagnostics);
    }

    /** The directory that owns a conventional path — its {@code src/...} tail removed. */
    private static String owningModule(String candidatePath) {
        for (String tail : ConventionalSourceLayout.conventionalTails()) {
            if (candidatePath.equals(tail)) {
                return "";
            }
            if (candidatePath.endsWith("/" + tail)) {
                return candidatePath.substring(0, candidatePath.length() - tail.length() - 1);
            }
        }
        return "";
    }

    private static boolean staysUnderRoot(Path projectRoot, String relative) {
        try {
            return projectRoot.resolve(relative).toRealPath().startsWith(projectRoot.toRealPath());
        } catch (IOException ex) {
            return false;
        }
    }

    private static Diagnostic skip(String root, String reason) {
        return MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                DiagnosticSeverity.WARN, "Filesystem-complement source root candidate was skipped.",
                Map.of("root", root, "origin", ORIGIN, "reason", reason));
    }
}
