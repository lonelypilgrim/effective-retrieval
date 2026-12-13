package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import io.effective.retrieval.core.api.model.ProjectProfileRootKind;
import io.effective.retrieval.core.api.model.ProjectProfileRootResolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Assigns kinds and origins to the modules a settings file NAMED.
 *
 * <p>Feature 349 split this class in two. {@link SettingsFileLocator} locates and parses settings
 * files — at and below the indexed root, resolving each include against <b>its own</b> settings
 * file's directory — and this class consumes the result. Includes are therefore parsed exactly once,
 * in one owner, and this class no longer knows what a settings file looks like.
 *
 * <p>Feature 349 also attaches {@code java.test} and {@code resource.test} (FR-010). Before it, this
 * detector attached only {@code java.source} and {@code resource.main}, while
 * {@code MavenProjectRootDetector} attached all four — so on ANY Gradle corpus no test root was ever
 * inferred and {@code JUnitTestArtifactExtractor} fell back to walking the top level alone. Measured
 * consequence: {@code fineract} has a working root settings file with 37 includes, 31
 * {@code src/test/java} directories and 1,260 test files, and reported {@code testMethodCount: 0}.
 * A convention directory that does not exist is normal and produces no diagnostic — Gradle's own
 * conventions do not require one.
 */
public class GradleProjectRootDetector {

    /**
     * Kind → conventional child directory, taken from the ONE shared definition. Repeating the
     * literals here would be a second definition of "conventional", and sabotage proved that is not
     * theoretical: with the tails hardcoded, deleting {@code src/test/java} from
     * {@code ConventionalSourceLayout} left this detector still attaching it.
     */
    private static final Map<ProjectProfileRootKind, String> KIND_DIRECTORIES =
            ConventionalSourceLayout.directoriesByKind();

    private static final List<ProjectProfileRootKind> KIND_ORDER = ConventionalSourceLayout.kindOrder();

    /** Convenience for callers with no shared scan; performs its own scan and locate. */
    public ProjectRootInventory detect(Path projectRoot) {
        ProjectDirectoryScan.Result scan = new ProjectDirectoryScan().scan(projectRoot);
        return detect(projectRoot, new SettingsFileLocator().locate(projectRoot, scan));
    }

    ProjectRootInventory detect(Path projectRoot, SettingsFileLocator.Result located) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<String> projects = new ArrayList<>();
        List<ProjectProfileRootResolver.ResolvedRoot> roots = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>(located.diagnostics());
        Set<String> seen = new LinkedHashSet<>();

        for (SettingsFileLocator.NamedModule module : located.modules()) {
            String projectPath = module.modulePath();
            if (!seen.add(projectPath)) {
                continue;
            }
            Path projectDirectory = root.resolve(projectPath).normalize();
            String skipReason = prohibitedPathReason(projectPath);
            if (skipReason != null) {
                diagnostics.add(skip(module.settingsPath(), projectPath, projectPath, skipReason));
                continue;
            }
            if (!Files.isDirectory(projectDirectory)) {
                diagnostics.add(skip(module.settingsPath(), projectPath, projectPath,
                        "missing_gradle_project"));
                continue;
            }
            if (!staysUnderRoot(root, projectDirectory)) {
                diagnostics.add(skip(module.settingsPath(), projectPath, projectPath,
                        "symlink_escapes_project_root"));
                continue;
            }
            projects.add(projectPath);
            for (ProjectProfileRootKind kind : KIND_ORDER) {
                addRoot(root, projectDirectory, projectPath, kind, KIND_DIRECTORIES.get(kind), roots,
                        diagnostics, module.settingsPath());
            }
        }
        return new ProjectRootInventory(projects, roots, diagnostics);
    }

    private void addRoot(
            Path projectRoot,
            Path projectDirectory,
            String projectPath,
            ProjectProfileRootKind kind,
            String childPath,
            List<ProjectProfileRootResolver.ResolvedRoot> roots,
            List<Diagnostic> diagnostics,
            String settingsPath
    ) {
        Path sourceRoot = projectDirectory.resolve(childPath).normalize();
        if (!Files.isDirectory(sourceRoot)) {
            // Normal, not a skip: Gradle's conventions do not require a convention directory to
            // exist, so diagnosing its absence would emit noise on every module without tests.
            return;
        }
        if (!staysUnderRoot(projectRoot, sourceRoot)) {
            diagnostics.add(skip(settingsPath, projectPath,
                    projectRoot.relativize(sourceRoot).toString(), "symlink_escapes_project_root"));
            return;
        }
        String relative = MavenProjectRootDetector.slash(projectRoot.relativize(sourceRoot).toString());
        String skipReason = prohibitedPathReason(relative);
        if (skipReason != null) {
            diagnostics.add(skip(settingsPath, projectPath, relative, skipReason));
            return;
        }
        roots.add(new ProjectProfileRootResolver.ResolvedRoot(kind, kind.name(), relative,
                "gradle-inferred", projectPath, true, null));
    }

    private boolean staysUnderRoot(Path projectRoot, Path candidate) {
        try {
            return candidate.toRealPath().startsWith(projectRoot.toRealPath());
        } catch (IOException ex) {
            return false;
        }
    }

    /** Delegates to the shared predicate so the refusal vocabulary has exactly one definition. */
    private String prohibitedPathReason(String path) {
        return ConventionalSourceLayout.refusalReason(path).orElse(null);
    }

    private Diagnostic skip(String settingsPath, String modulePath, String root, String reason) {
        return MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                DiagnosticSeverity.WARN, "Gradle project source root candidate was skipped.",
                Map.of("settingsPath", settingsPath, "modulePath", modulePath, "root",
                        MavenProjectRootDetector.slash(root), "reason", reason));
    }
}
