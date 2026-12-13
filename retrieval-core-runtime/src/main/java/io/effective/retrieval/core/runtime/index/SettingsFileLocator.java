package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 349 (FR-007, FR-008) — locates and PARSES every {@code settings.gradle(.kts)} at or below
 * the indexed root, and answers what each one NAMES.
 *
 * <p><b>Ownership.</b> This class locates and parses; {@link GradleProjectRootDetector} consumes the
 * result and assigns kinds and origins. Includes are therefore parsed exactly once, in one place.
 *
 * <p><b>An include resolves against its own settings file's directory, never against the project
 * root.</b> That is Gradle's rule — a settings file's directory <i>is</i> its {@code rootDir} — and
 * today's code is correct only by coincidence, because the only settings file it ever reads sits at
 * the project root. For a settings file at {@code sub/settings.gradle}, {@code include ":a:b"} names
 * {@code sub/a/b}. The guarding fixture places the settings file BELOW the root, because a
 * root-level fixture cannot distinguish the two rules and neither can a presence-only assertion —
 * the filesystem complement finds the directory either way.
 *
 * <p><b>Zero includes narrow nothing.</b> {@code liferay-portal/modules/settings.gradle} is 67 lines
 * with exactly one {@code include}, guarded on a file that does not exist; every other Liferay
 * project is discovered by a Gradle plugin, which would require executing Gradle. So the settings
 * parse yields nothing there and the complement is the entire fix — which is why a settings file
 * that names nothing must not suppress anything.
 *
 * @since 349
 */
class SettingsFileLocator {

    private static final Pattern QUOTED_VALUE = Pattern.compile("['\"]([^'\"]+)['\"]");

    /**
     * RC-006 — the refusal stream from settings parsing is BOUNDED. Locating settings at every depth
     * newly reaches 154 files on {@code liferay-portal}, each able to emit a per-line refusal
     * (`unsupported_dynamic_include`, `malformed_gradle_settings`), so an unbounded stream would
     * flood index-status exactly as the empty-module record would have without FR-019a.
     */
    static final int REFUSAL_CAP = 25;

    /** One module a settings file named, with the settings file that named it. */
    record NamedModule(String settingsPath, String modulePath) {
    }

    /** Every named module across every located settings file, plus the refusals. */
    record Result(List<NamedModule> modules, List<Diagnostic> diagnostics) {
        Result {
            modules = List.copyOf(modules);
            diagnostics = List.copyOf(diagnostics);
        }
    }

    Result locate(Path projectRoot, ProjectDirectoryScan.Result scan) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<NamedModule> modules = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        // Canonical directory → the module path that already claimed it. FR-007b: the first settings
        // file in ascending-path order wins, and the loser is named in a diagnostic rather than
        // silently discarded.
        Map<Path, String> claimed = new LinkedHashMap<>();
        // The settings file that claimed each directory, so the .gradle/.kts pair in ONE directory
        // is not reported as a conflict — see the note on `duplicate` below.
        Map<Path, String> claimedBySettings = new LinkedHashMap<>();

        for (String settingsPath : scan.settingsPaths()) {
            Path settings = root.resolve(settingsPath);
            Path base = settings.getParent();
            for (String project : includedProjects(settings, settingsPath, diagnostics)) {
                Path directory = base.resolve(project).normalize();
                if (!directory.startsWith(root)) {
                    diagnostics.add(skip(settingsPath, project, "invalid_gradle_project_path"));
                    continue;
                }
                String modulePath = MavenProjectRootDetector.slash(root.relativize(directory).toString());
                if (modulePath.isBlank()) {
                    diagnostics.add(skip(settingsPath, project, "invalid_gradle_project_path"));
                    continue;
                }
                Path canonical = canonical(directory);
                String existing = claimed.putIfAbsent(canonical, modulePath);
                if (existing != null) {
                    // A `settings.gradle` and a `settings.gradle.kts` in the SAME directory are two
                    // spellings of ONE build, not two builds competing for a module — Gradle picks
                    // one and the pair coexists in real repositories. Reporting that as a conflict
                    // would emit a WARN on every such project. A duplicate across DIFFERENT
                    // directories is the real signal FR-007b wants, and it is still reported.
                    String claimant = claimedBySettings.get(canonical);
                    if (!sameDirectory(claimant, settingsPath)) {
                        diagnostics.add(duplicate(settingsPath, modulePath, existing));
                    }
                    continue;
                }
                claimedBySettings.put(canonical, settingsPath);
                modules.add(new NamedModule(settingsPath, modulePath));
            }
        }
        return new Result(modules, bounded(diagnostics));
    }

    /** Keeps at most {@link #REFUSAL_CAP} refusals and appends one row stating what was omitted. */
    private static List<Diagnostic> bounded(List<Diagnostic> diagnostics) {
        if (diagnostics.size() <= REFUSAL_CAP) {
            return diagnostics;
        }
        List<Diagnostic> capped = new ArrayList<>(diagnostics.subList(0, REFUSAL_CAP));
        capped.add(MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                DiagnosticSeverity.WARN,
                "Further settings-file refusals were omitted.",
                Map.of("reason", "settings_refusals_truncated",
                        "root", "", "modulePath", "",
                        "returned", REFUSAL_CAP,
                        "omitted", diagnostics.size() - REFUSAL_CAP,
                        "total", diagnostics.size())));
        return capped;
    }

    /** True when two project-root-relative settings paths sit in the same directory. */
    private static boolean sameDirectory(String left, String right) {
        return left != null && parentOf(left).equals(parentOf(right));
    }

    private static String parentOf(String settingsPath) {
        int slash = settingsPath.lastIndexOf('/');
        return slash < 0 ? "" : settingsPath.substring(0, slash);
    }

    private static Path canonical(Path directory) {
        try {
            return directory.toRealPath();
        } catch (IOException ex) {
            return directory;
        }
    }

    private List<String> includedProjects(Path settings, String settingsPath,
            List<Diagnostic> diagnostics) {
        List<String> projects = new ArrayList<>();
        try {
            for (String rawLine : Files.readAllLines(settings)) {
                String line = stripLineComment(rawLine).trim();
                if (line.isBlank()) {
                    continue;
                }
                String withoutQuotedText = withoutQuotedText(line);
                boolean startsWithInclude = withoutQuotedText.stripLeading().startsWith("include");
                if (!startsWithInclude && withoutQuotedText.contains("include(")) {
                    diagnostics.add(skip(settingsPath, "dynamic", "unsupported_dynamic_include"));
                    continue;
                }
                if (!startsWithInclude) {
                    continue;
                }
                if (line.contains("(") && !line.contains(")")) {
                    diagnostics.add(skip(settingsPath, "malformed", "malformed_gradle_settings"));
                    continue;
                }
                Matcher matcher = QUOTED_VALUE.matcher(line);
                boolean found = false;
                while (matcher.find()) {
                    found = true;
                    String project = gradleProjectPath(matcher.group(1));
                    if (project == null) {
                        diagnostics.add(skip(settingsPath, matcher.group(1),
                                "invalid_gradle_project_path"));
                    } else {
                        projects.add(project);
                    }
                }
                if (!found) {
                    diagnostics.add(skip(settingsPath, "dynamic", "unsupported_dynamic_include"));
                }
            }
        } catch (IOException ex) {
            diagnostics.add(skip(settingsPath, settingsPath, "settings_read_failed"));
        }
        return projects;
    }

    /**
     * A Gradle project path becomes a relative directory path. {@code ..} segments are PRESERVED
     * here rather than rejected, so the containment check in {@link #locate} can see the escape and
     * refuse it with a reason — rejecting them silently would lose the diagnostic.
     */
    private static String gradleProjectPath(String rawProjectPath) {
        if (rawProjectPath == null || rawProjectPath.isBlank()) {
            return null;
        }
        String normalized = rawProjectPath.trim();
        while (normalized.startsWith(":")) {
            normalized = normalized.substring(1);
        }
        normalized = normalized.replace(':', '/');
        if (normalized.isBlank() || Path.of(normalized).isAbsolute()) {
            return null;
        }
        return normalized;
    }

    private static String stripLineComment(String line) {
        boolean quoted = false;
        char quote = 0;
        for (int index = 0; index < line.length() - 1; index++) {
            char current = line.charAt(index);
            if ((current == '"' || current == '\'') && (index == 0 || line.charAt(index - 1) != '\\')) {
                if (!quoted) {
                    quoted = true;
                    quote = current;
                } else if (quote == current) {
                    quoted = false;
                }
            }
            if (!quoted && current == '/' && line.charAt(index + 1) == '/') {
                return line.substring(0, index);
            }
        }
        return line;
    }

    private static String withoutQuotedText(String line) {
        StringBuilder builder = new StringBuilder(line.length());
        boolean quoted = false;
        char quote = 0;
        for (int index = 0; index < line.length(); index++) {
            char current = line.charAt(index);
            if ((current == '"' || current == '\'') && (index == 0 || line.charAt(index - 1) != '\\')) {
                if (!quoted) {
                    quoted = true;
                    quote = current;
                } else if (quote == current) {
                    quoted = false;
                }
                builder.append(' ');
            } else {
                builder.append(quoted ? ' ' : current);
            }
        }
        return builder.toString();
    }

    private static Diagnostic skip(String settingsPath, String modulePath, String reason) {
        return MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                DiagnosticSeverity.WARN, "Gradle project source root candidate was skipped.",
                Map.of("settingsPath", settingsPath, "modulePath", modulePath, "root", modulePath,
                        "reason", reason));
    }

    private static Diagnostic duplicate(String settingsPath, String modulePath, String claimedBy) {
        return MavenProjectRootDetector.diagnostic(ProfileDiagnosticCodes.SOURCE_ROOT_SKIPPED,
                DiagnosticSeverity.WARN,
                "Gradle project directory was already named by an earlier settings file.",
                Map.of("settingsPath", settingsPath, "modulePath", modulePath, "root", modulePath,
                        "duplicateOf", claimedBy, "reason", "duplicate_physical_root"));
    }
}
