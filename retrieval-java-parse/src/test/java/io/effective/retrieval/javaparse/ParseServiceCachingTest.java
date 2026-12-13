package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.body.MethodDeclaration;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (FR-003/FR-004): the ParseService cache keys, the IOException-vs-parse-failure split, the
 * resolved-level/source surface, and the once-per-run diagnostic accumulation contract. These pin
 * behaviors DISTINCT from {@link ParseServiceTest} (which covers basic success/failure/same-file cache
 * reuse and unsupported-backend).
 */
class ParseServiceCachingTest {

    private static ProjectProfile profile() {
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "gen-1");
    }

    @Test
    void cachedParseKeepsMethodRangeAndReleasesTokenRange(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("Ranged.java");
        Files.writeString(file, "package p; class Ranged { void m() {} }");
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(),
                Optional.of(17), 25, "gen-1");

        ParsedUnit first = service.parse(file);
        ParsedUnit cached = service.parse(file);

        assertThat(cached).isSameAs(first);
        MethodDeclaration method = cached.compilationUnit().orElseThrow().getType(0).getMethods().get(0);
        assertThat(method.getRange()).isPresent();
        assertThat(method.getBegin().orElseThrow().line).isGreaterThan(0);
        assertThat(method.getTokenRange()).isEmpty();
    }

    @Test
    void differentFilesUseDistinctCacheKeysAndAreParsedIndependently(@TempDir Path dir) throws IOException {
        Path a = dir.resolve("A.java");
        Path b = dir.resolve("B.java");
        Files.writeString(a, "package p; class A {}");
        Files.writeString(b, "package p; class B {}");
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(),
                Optional.of(17), 25, "gen-1");

        ParsedUnit ua = service.parse(a);
        ParsedUnit ub = service.parse(b);

        // Distinct keys (different paths) => distinct units, each with its own compilation unit.
        assertThat(ub).isNotSameAs(ua);
        assertThat(ua.compilationUnit().orElseThrow().getType(0).getNameAsString()).isEqualTo("A");
        assertThat(ub.compilationUnit().orElseThrow().getType(0).getNameAsString()).isEqualTo("B");
        // Re-parsing A returns the SAME cached unit (key reuse), not a fresh parse.
        assertThat(service.parse(a)).isSameAs(ua);
    }

    @Test
    void sameFileAtDifferentResolvedLevelsIsCachedSeparately(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("C.java");
        Files.writeString(file, "package p; class C {}");
        // Two services over INDEPENDENT run states resolve to different levels (17 vs 21); the cache key
        // embeds the level, so each holds its own unit.
        ParseService at17 = ParseService.forRun(ParseRunState.create(), profile(),
                Optional.of(17), 25, "gen-1");
        ParseService at21 = ParseService.forRun(ParseRunState.create(), profile(),
                Optional.of(21), 25, "gen-1");

        ParsedUnit u17 = at17.parse(file);
        ParsedUnit u21 = at21.parse(file);

        assertThat(at17.resolvedLevel()).isEqualTo(LanguageLevel.JAVA_17);
        assertThat(at21.resolvedLevel()).isEqualTo(LanguageLevel.JAVA_21);
        // Different run state + level => different unit instances (not cross-contaminated).
        assertThat(u21).isNotSameAs(u17);
        assertThat(u17.success()).isTrue();
        assertThat(u21.success()).isTrue();
    }

    @Test
    void unreadableFilePropagatesIoExceptionDistinctFromParseFailure(@TempDir Path dir) throws IOException {
        Path missing = dir.resolve("DoesNotExist.java");
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(),
                Optional.of(17), 25, "gen-1");

        // FR-004: a missing/unreadable file PROPAGATES IOException (the read-failure lane), it does NOT
        // return an unsuccessful ParsedUnit (which is reserved for the parse-failure lane).
        assertThatThrownBy(() -> service.parse(missing)).isInstanceOf(IOException.class);

        // A syntactically-broken (but readable) file instead returns an UNSUCCESSFUL unit, no throw.
        Path broken = dir.resolve("Broken.java");
        Files.writeString(broken, "package p; class Broken { @@@ }");
        ParsedUnit unit = service.parse(broken);
        assertThat(unit.success()).isFalse();
        assertThat(unit.problems()).isNotEmpty();
    }

    @Test
    void missingFileThrowsNoSuchFileException(@TempDir Path dir) {
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(),
                Optional.of(17), 25, "gen-1");
        // The concrete IOException subtype is the standard NIO no-such-file signal.
        assertThatThrownBy(() -> service.parse(dir.resolve("Nope.java")))
                .isInstanceOf(NoSuchFileException.class);
    }

    @Test
    void languageLevelSourceIsRuntimeJdkWhenNoProfileOrMavenSignal(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("D.java");
        Files.writeString(file, "class D {}");
        // No profile level (empty block) and no maven major => RUNTIME_JDK tier at the supplied major.
        ParseService service = ParseService.forRun(ParseRunState.create(), profile(),
                Optional.empty(), 21, "gen-1");

        assertThat(service.languageLevelSource()).isEqualTo(LanguageLevelSource.RUNTIME_JDK);
        assertThat(service.resolvedLevel()).isEqualTo(LanguageLevel.JAVA_21);
        // The host-fallback WARN is in the run diagnostics.
        assertThat(service.diagnostics())
                .anySatisfy(d -> assertThat(d.code())
                        .isEqualTo(JavaParseDiagnosticCodes.LANGUAGE_LEVEL_HOST_FALLBACK));
    }

    @Test
    void resolutionDiagnosticsAreEmittedOncePerRunNotPerService(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("E.java");
        Files.writeString(file, "class E {}");
        ParseRunState runState = ParseRunState.create();
        // Two services for the SAME run (two extractors): the language-level resolution runs once, so the
        // INFO language-level diagnostic appears exactly once across both services' shared diagnostic list.
        ParseService first = ParseService.forRun(runState, profile(), Optional.of(17), 25, "gen-1");
        ParseService second = ParseService.forRun(runState, profile(), Optional.of(17), 25, "gen-1");
        first.parse(file);
        second.parse(file);

        List<Diagnostic> levelDiagnostics = second.diagnostics().stream()
                .filter(d -> JavaParseDiagnosticCodes.LANGUAGE_LEVEL.equals(d.code())).toList();
        assertThat(levelDiagnostics).hasSize(1);
        // Both services see the SAME shared diagnostic list.
        assertThat(first.diagnostics()).isEqualTo(second.diagnostics());
    }

    @Test
    void profileHashBecomesGenerationIdOnResolutionDiagnostics(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("F.java");
        Files.writeString(file, "class F {}");
        ProjectProfile hashed = new ProjectProfile("test", Path.of("."), List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "profile-hash-xyz");
        // forRun(ExtractionContext) derives the generationId from the profile hash; here we exercise the
        // explicit-factory path passing the profile so the resolution diagnostics carry that gen id.
        ParseService service = ParseService.forRun(ParseRunState.create(), hashed,
                Optional.empty(), 21, "profile-hash-xyz");
        service.parse(file);

        assertThat(service.diagnostics()).isNotEmpty();
        assertThat(service.diagnostics()).allSatisfy(d ->
                assertThat(d.generationId()).isEqualTo("profile-hash-xyz"));
    }
}
