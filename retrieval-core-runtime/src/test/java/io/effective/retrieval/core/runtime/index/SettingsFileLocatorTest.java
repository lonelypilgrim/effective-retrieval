package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 349 (T025–T028) — settings files NAME, NEST and BLESS; they do not gate.
 *
 * <p><b>Every fixture here that tests include resolution places the settings file BELOW the indexed
 * root.</b> That is not decoration: today's code is correct only because the only settings file it
 * ever reads sits at the project root, so a root-level fixture cannot tell the right rule from the
 * wrong one. Neither can a "non-zero roots" assertion — the complement finds the directories either
 * way. Only the exact module path discriminates (FR-008b).
 */
class SettingsFileLocatorTest {

    @TempDir
    Path root;

    // ---- T025: an include resolves against its OWN settings file's directory (FR-008a) -------

    @Test
    void resolvesAnIncludeAgainstTheSettingsFilesOwnDirectoryNotTheProjectRoot() throws Exception {
        write("sub/settings.gradle", "include \":a:b\"\n");
        mkdirs("sub/a/b", "a/b");

        assertThat(modulePaths()).containsExactly("sub/a/b");
    }

    @Test
    void aRootLevelSettingsFileStillResolvesAgainstTheRoot() throws Exception {
        write("settings.gradle", "include \":a:b\"\n");
        mkdirs("a/b");

        assertThat(modulePaths()).containsExactly("a/b");
    }

    @Test
    void colonSeparatedProjectPathsBecomeSlashSeparatedModulePaths() throws Exception {
        write("settings.gradle", "include \"a:b\", \":c\"\n");
        mkdirs("a/b", "c");

        assertThat(modulePaths()).containsExactlyInAnyOrder("a/b", "c");
    }

    // ---- T026: many settings files union, deterministically (FR-007a, FR-007b) ---------------

    @Test
    void unionsEveryLocatedSettingsFileRatherThanLettingOneWin() throws Exception {
        write("one/settings.gradle", "include \"x\"\n");
        write("two/settings.gradle", "include \"y\"\n");
        mkdirs("one/x", "two/y");

        assertThat(modulePaths()).containsExactlyInAnyOrder("one/x", "two/y");
    }

    @Test
    void processesSettingsFilesInAscendingPathOrder() throws Exception {
        write("zzz/settings.gradle", "include \"m\"\n");
        write("aaa/settings.gradle", "include \"m\"\n");
        write("settings.gradle", "include \"m\"\n");
        mkdirs("zzz/m", "aaa/m", "m");

        assertThat(new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root))
                .modules())
                .extracting(SettingsFileLocator.NamedModule::settingsPath)
                .containsExactly("aaa/settings.gradle", "settings.gradle", "zzz/settings.gradle");
    }

    @Test
    void twoSettingsFilesNamingTheSamePhysicalDirectoryResolveToTheFirstWithADiagnostic()
            throws Exception {
        // The two settings files must produce DIFFERENT module-path strings for the SAME physical
        // directory, or the assertion cannot tell first-wins from last-wins. A symlink alias does
        // that: `alias` and `shared` are the same directory under different names.
        //
        // Found by sabotage: the first version had both files yield the string "shared", so
        // reversing the processing order changed nothing observable and the guard recorded 0 reds.
        mkdirs("shared");
        Files.createSymbolicLink(root.resolve("alias"), root.resolve("shared"));
        write("settings.gradle", "include \"alias\"\n");
        write("zzz/settings.gradle", "include \":..:shared\"\n");

        SettingsFileLocator.Result result =
                new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root));

        // Ascending path order puts `settings.gradle` before `zzz/settings.gradle`, so `alias` wins.
        assertThat(result.modules()).extracting(SettingsFileLocator.NamedModule::modulePath)
                .containsExactly("alias");
        assertThat(result.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("reason"))
                .contains("duplicate_physical_root");
        assertThat(result.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("duplicateOf"))
                .contains("alias");
    }

    @Test
    void aGradleAndKtsPairInTheSameDirectoryIsOneBuildNotADuplicateConflict() throws Exception {
        // Both spellings coexist in real repositories and Gradle picks one. Reporting that as a
        // conflict would put a WARN on every such project. The cross-directory case above is still
        // reported — that one is a real conflict.
        write("settings.gradle", "include \"m\"\n");
        write("settings.gradle.kts", "include(\"m\")\n");
        mkdirs("m");

        SettingsFileLocator.Result result =
                new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root));

        assertThat(result.modules()).extracting(SettingsFileLocator.NamedModule::modulePath)
                .containsExactly("m");
        assertThat(result.diagnostics()).isEmpty();
    }

    // ---- T027: containment (rules 19, 20, 25) ----------------------------------------------

    @Test
    void locatesSettingsFilesBelowTheIndexedRoot() throws Exception {
        write("a/b/c/settings.gradle", "include \"m\"\n");
        mkdirs("a/b/c/m");

        assertThat(modulePaths()).containsExactly("a/b/c/m");
    }

    @Test
    void neverLocatesASettingsFileInTheParentOfTheIndexedRoot() throws Exception {
        // Rule (20). getParent() is not a walkFileTree, so no scan-level test catches an upward
        // reach — this one indexes a SUBDIRECTORY and puts the settings file above it.
        write("settings.gradle", "include \"outer\"\n");
        mkdirs("outer", "indexed/inner");

        Path indexed = root.resolve("indexed");
        ProjectDirectoryScan.Result scan = new ProjectDirectoryScan().scan(indexed);

        // Asserted on the LOCATED FILE SET, not merely on the module list. Found by sabotage: a
        // version that reaches upward still produces no modules, because the containment check
        // refuses the escaping directory afterwards — so "modules is empty" passes for the wrong
        // reason and rule (20) recorded 0 reds. The rule is that the file is never located at all.
        assertThat(scan.settingsPaths()).isEmpty();
        SettingsFileLocator.Result result = new SettingsFileLocator().locate(indexed, scan);
        assertThat(result.modules()).isEmpty();
        assertThat(result.diagnostics()).isEmpty();
    }

    @Test
    void aSettingsFileInsideBuildOutputIsAbsentFromTheLocatorsOwnFileSet() throws Exception {
        // Rule (25): asserted on the LOCATOR's result, not merely on the scan's pruning, because the
        // locator is what the Gradle detector consumes.
        write("build/settings.gradle", "include \"ghost\"\n");
        write("ok/settings.gradle", "include \"real\"\n");
        mkdirs("ok/real");

        assertThat(new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root))
                .modules())
                .extracting(SettingsFileLocator.NamedModule::settingsPath)
                .containsExactly("ok/settings.gradle");
    }

    // ---- T028: zero includes narrow nothing (FR-009, FR-009a) -------------------------------

    @Test
    void aSettingsFileWithNoIncludesNamesNothingAndIsNotAnError() throws Exception {
        // liferay-portal/modules/settings.gradle in miniature: 67 lines, one conditional include on
        // a file that does not exist, everything else discovered by a Gradle plugin.
        write("modules/settings.gradle", "apply plugin: \"com.liferay.settings.plugin\"\n");

        SettingsFileLocator.Result result =
                new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root));

        assertThat(result.modules()).isEmpty();
        assertThat(result.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("reason"))
                .doesNotContain("malformed_gradle_settings");
    }

    @Test
    void anIncludeWithNoLiteralProjectNameIsRefusedAsDynamic() throws Exception {
        // Hits the "line starts with include but names no literal" branch. Found by sabotage: the
        // eachDir fixture below reaches a DIFFERENT branch (`contains("include(")`), so deleting
        // this one left the class green and rule (27) recorded 0 reds.
        write("settings.gradle", "include projectName\n");

        SettingsFileLocator.Result result =
                new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root));

        assertThat(result.modules()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsOnly("profile.source_root_skipped");
        assertThat(result.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsOnly("unsupported_dynamic_include");
    }

    @Test
    void aDynamicIncludeKeepsItsReasonAsADetailsValueNeverAsADiagnosticCode() throws Exception {
        write("settings.gradle", "rootDir.eachDir { include(it.name) }\n");

        SettingsFileLocator.Result result =
                new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root));

        assertThat(result.diagnostics()).extracting(Diagnostic::code)
                .containsOnly("profile.source_root_skipped");
        assertThat(result.diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("reason"))
                .contains("unsupported_dynamic_include");
    }

    @Test
    void anIncludeNamingADirectoryOutsideTheProjectRootIsRefused() throws Exception {
        write("sub/settings.gradle", "include \":..:..:escape\"\n");

        assertThat(new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root))
                .diagnostics())
                .extracting(diagnostic -> diagnostic.details().get("reason"))
                .contains("invalid_gradle_project_path");
    }

    @Test
    void theSettingsRefusalStreamIsBoundedWithATruncationRowNamingTheOmittedCount() throws Exception {
        // RC-006. Locating settings at every depth reaches 154 files on liferay-portal, each able to
        // emit a per-line refusal, so an unbounded stream would flood index-status exactly as the
        // empty-module record would have without FR-019a.
        StringBuilder dynamic = new StringBuilder();
        for (int line = 0; line < 40; line++) {
            dynamic.append("include projectName").append(line).append('\n');
        }
        write("settings.gradle", dynamic.toString());

        SettingsFileLocator.Result result =
                new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root));

        assertThat(result.diagnostics()).hasSize(SettingsFileLocator.REFUSAL_CAP + 1);
        assertThat(result.diagnostics().getLast().details())
                .containsEntry("reason", "settings_refusals_truncated")
                .containsEntry("returned", SettingsFileLocator.REFUSAL_CAP)
                .containsEntry("omitted", 40 - SettingsFileLocator.REFUSAL_CAP)
                .containsEntry("total", 40);
    }

    private java.util.List<String> modulePaths() {
        return new SettingsFileLocator().locate(root, new ProjectDirectoryScan().scan(root))
                .modules().stream().map(SettingsFileLocator.NamedModule::modulePath).toList();
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void mkdirs(String... relative) throws Exception {
        for (String path : relative) {
            Files.createDirectories(root.resolve(path));
        }
    }
}
