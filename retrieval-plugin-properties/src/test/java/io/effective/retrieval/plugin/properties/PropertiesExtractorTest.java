package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ProjectProfileRootKinds;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 067 — the productionized properties extractor: real keys, real 1-based line evidence, both
 * {@code =}/{@code :} separators, bounded searchableText (no value leak), malformed handling, and NO
 * hardcoded corpus identity.
 */
class PropertiesExtractorTest {

    @Test
    void extractsKeysWithRealLineEvidenceAndBothSeparators(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/app.properties",
                "# comment line\ndb.url=jdbc:mariadb://h/ocjutest\napp.name : MyApp\n\nstandalone.flag\n");
        ExtractionContext context = context(project);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id).containsExactly(
                "config.property:db.url", "config.property:app.name", "config.property:standalone.flag");
        Artifact dbUrl = artifacts.get(0);
        assertThat(dbUrl.kind()).isEqualTo("config.property");
        assertThat(dbUrl.name()).isEqualTo("db.url");
        assertThat(dbUrl.producer()).isEqualTo("properties");
        assertThat(dbUrl.sourceLocation()).isEqualTo("src/main/resources/app.properties");
        // G1: the property VALUE is now appended to searchableText and exposed as a "value" field.
        assertThat(dbUrl.searchableText()).isEqualTo("db.url jdbc:mariadb://h/ocjutest");
        assertThat(dbUrl.fields()).containsEntry("key", "db.url")
                .containsEntry("value", "jdbc:mariadb://h/ocjutest");
        assertThat(dbUrl.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("properties");
            assertThat(evidence.lineStart()).isEqualTo(2); // line 1 is the comment
        });
        // FR-015: the value never leaks through any non-searchableText/non-fields.value surface —
        // evidence snippet, summary, name, and qualifiedName all stay key-only.
        assertThat(dbUrl.evidence().getFirst().snippet())
                .doesNotContain("jdbc").doesNotContain("mariadb").doesNotContain("ocjutest");
        assertThat(dbUrl.summary()).doesNotContain("jdbc").doesNotContain("mariadb").doesNotContain("ocjutest");
        assertThat(dbUrl.name()).doesNotContain("jdbc").doesNotContain("mariadb").doesNotContain("ocjutest");
        assertThat(dbUrl.qualifiedName())
                .doesNotContain("jdbc").doesNotContain("mariadb").doesNotContain("ocjutest");
        // A bare-key property (no value) keeps key-only searchableText.
        assertThat(artifacts.get(2).searchableText()).isEqualTo("standalone.flag");
        // Colon separator, on line 3 — the ':' value path indexes identically to the '=' path (FR-001).
        assertThat(artifacts.get(1).evidence().get(0).lineStart()).isEqualTo(3);
        assertThat(artifacts.get(1).searchableText()).isEqualTo("app.name MyApp");
        assertThat(artifacts.get(1).fields()).containsEntry("value", "MyApp");
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void redactsValueWhenKeyMatchesDefaultSecretPattern(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/secure.properties",
                "db.password=hunter2\nauth.apiKey=AKIA123\napp.title=Payments\n");
        ExtractionContext context = context(project);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        Artifact password = artifacts.get(0);
        assertThat(password.searchableText()).isEqualTo("db.password [REDACTED]");
        assertThat(password.fields()).containsEntry("value", "[REDACTED]");
        assertThat(artifacts.get(1).fields()).containsEntry("value", "[REDACTED]"); // apiKey
        // A non-secret key is indexed verbatim.
        assertThat(artifacts.get(2).searchableText()).isEqualTo("app.title Payments");
        // FR-015: the raw secret never leaks through Evidence, summary, name, or qualifiedName.
        assertThat(password.evidence().getFirst().snippet()).doesNotContain("hunter2");
        assertThat(password.summary()).doesNotContain("hunter2");
        assertThat(password.name()).doesNotContain("hunter2");
        assertThat(password.qualifiedName()).doesNotContain("hunter2");
    }

    @Test
    void redactionMatchesOnKeyNotValueSoASecretSubstringInAValueIsIndexed(@TempDir Path project)
            throws IOException {
        // Key "notes" is not a secret key; its value literally contains "secret" and IS indexed —
        // redaction keys on the KEY name (deterministic), never value content.
        write(project, "src/main/resources/n.properties", "notes=this is a secret note\n");
        ExtractionContext context = context(project);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(a.searchableText()).isEqualTo("notes this is a secret note");
            assertThat(a.fields()).containsEntry("value", "this is a secret note");
        });
    }

    @Test
    void capsLongValuesAtTwoThousandChars(@TempDir Path project) throws IOException {
        String longValue = "x".repeat(2_500);
        write(project, "src/main/resources/big.properties", "blob=" + longValue + "\n");
        ExtractionContext context = context(project);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        assertThat(artifacts).singleElement().satisfies(a -> {
            assertThat(String.valueOf(a.fields().get("value"))).hasSize(2_000);
            assertThat(a.searchableText()).hasSize("blob ".length() + 2_000);
        });
    }

    @Test
    void profileOverrideOfRedactKeyPatternsReplacesDefaults(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/o.properties", "db.password=hunter2\ninternal.pin=1234\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("properties", Map.of("redactKeyPatterns", List.of("pin"))),
                List.of(), Map.of(), "test");
        ExtractionContext context = context(profile);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        // Override list replaces defaults: "password" no longer redacts; "pin" now does.
        assertThat(artifacts.get(0).fields()).containsEntry("value", "hunter2");
        assertThat(artifacts.get(0).searchableText()).isEqualTo("db.password hunter2");
        assertThat(artifacts.get(1).fields()).containsEntry("value", "[REDACTED]");
        assertThat(artifacts.get(1).searchableText()).isEqualTo("internal.pin [REDACTED]");
    }

    @Test
    void keyWithSeparatorButEmptyValueYieldsKeyOnlySearchableText(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/empty.properties", "key=\ncolon :\n");
        ExtractionContext context = context(project);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        assertThat(artifacts.get(0).searchableText()).isEqualTo("key");
        assertThat(artifacts.get(0).fields()).containsEntry("value", "");
        assertThat(artifacts.get(1).searchableText()).isEqualTo("colon");
        assertThat(artifacts.get(1).fields()).containsEntry("value", "");
    }

    @Test
    void malformedOverrideRegexIsSkippedAndValidPatternStillApplies(@TempDir Path project) throws IOException {
        // Branch 1: some entries invalid, one valid ("pin" compiles) — the valid entry applies and the
        // override still REPLACES defaults (password no longer redacts).
        write(project, "src/main/resources/o1.properties", "db.password=hunter2\ninternal.pin=1234\n");
        ProjectProfile profile1 = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("properties", Map.of("redactKeyPatterns", List.of("(unclosed", "pin"))),
                List.of(), Map.of(), "test");
        ExtractionContext context1 = context(profile1);

        List<Artifact> artifacts1 = new PropertiesArtifactExtractor().extract(project, context1);

        assertThat(context1.diagnostics()).isEmpty(); // no abort on malformed regex
        assertThat(artifacts1.get(0).fields()).containsEntry("value", "hunter2"); // password: not redacted
        assertThat(artifacts1.get(1).fields()).containsEntry("value", "[REDACTED]"); // pin: redacted

        // Branch 2: EVERY entry invalid — falls back to the six built-in defaults (a distinct branch from
        // the empty-list case).
        Path project2 = project.resolve("branch2");
        write(project2, "src/main/resources/o2.properties", "db.password=hunter2\n");
        ProjectProfile profile2 = new ProjectProfile("test", project2, List.of(), List.of(),
                Map.of("properties", Map.of("redactKeyPatterns", List.of("(unclosed", "[invalid"))),
                List.of(), Map.of(), "test");
        ExtractionContext context2 = context(profile2);

        List<Artifact> artifacts2 = new PropertiesArtifactExtractor().extract(project2, context2);

        assertThat(artifacts2).singleElement().satisfies(a ->
                assertThat(a.fields()).containsEntry("value", "[REDACTED]"));
    }

    @Test
    void emptyOrWhitespaceOnlyOverrideFallsBackToDefaults(@TempDir Path project) throws IOException {
        // Case A: an empty override list falls back to the built-in defaults.
        Path caseA = project.resolve("caseA");
        write(caseA, "src/main/resources/a.properties", "db.password=hunter2\n");
        ProjectProfile profileA = new ProjectProfile("test", caseA, List.of(), List.of(),
                Map.of("properties", Map.of("redactKeyPatterns", List.of())),
                List.of(), Map.of(), "test");
        List<Artifact> artifactsA = new PropertiesArtifactExtractor().extract(caseA, context(profileA));
        assertThat(artifactsA).singleElement().satisfies(a ->
                assertThat(a.fields()).containsEntry("value", "[REDACTED]"));

        // Case B: a whitespace-only entry is treated as absent — same fallback as the empty list.
        Path caseB = project.resolve("caseB");
        write(caseB, "src/main/resources/b.properties", "db.password=hunter2\n");
        ProjectProfile profileB = new ProjectProfile("test", caseB, List.of(), List.of(),
                Map.of("properties", Map.of("redactKeyPatterns", List.of("  "))),
                List.of(), Map.of(), "test");
        List<Artifact> artifactsB = new PropertiesArtifactExtractor().extract(caseB, context(profileB));
        assertThat(artifactsB).singleElement().satisfies(a ->
                assertThat(a.fields()).containsEntry("value", "[REDACTED]"));
    }

    @Test
    void separatorWithNoKeyEmitsMalformedDiagnosticAndSkips(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/bad.properties", "=orphanValue\ngood.key=v\n");
        ExtractionContext context = context(project);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id).containsExactly("config.property:good.key");
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("properties.malformed");
            assertThat(diagnostic.producer()).isEqualTo("properties");
            assertThat(diagnostic.details()).containsEntry("line", 1)
                    .containsEntry("path", "src/main/resources/bad.properties");
        });
    }

    @Test
    void noResourceDirectoryYieldsNothing(@TempDir Path project) {
        ExtractionContext context = context(project);
        assertThat(new PropertiesArtifactExtractor().extract(project, context)).isEmpty();
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void walksMainAndTestResourceRootsInDeterministicOrder(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/a.properties", "main.key=1\n");
        write(project, "src/test/resources/z.properties", "test.key=2\n");
        ExtractionContext context = context(project);

        List<Artifact> first = new PropertiesArtifactExtractor().extract(project, context);
        List<Artifact> second = new PropertiesArtifactExtractor().extract(project, context(project));

        assertThat(first).extracting(Artifact::id)
                .containsExactly("config.property:main.key", "config.property:test.key");
        assertThat(second).extracting(Artifact::id)
                .containsExactlyElementsOf(first.stream().map(Artifact::id).toList());
        assertThat(first.get(1).sourceLocation()).isEqualTo("src/test/resources/z.properties");
    }

    @Test
    void configuredRootsIncludeModuleResourceProperties(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/root.properties", "root.key=1\n");
        write(project, "api/src/main/resources/messages.properties", "general.save=Save\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("properties", Map.of("roots", List.of("api/src/main/resources"))),
                List.of(), Map.of(), "test");
        ExtractionContext context = context(profile);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("config.property:general.save");
        assertThat(artifacts.getFirst().sourceLocation())
                .isEqualTo("api/src/main/resources/messages.properties");
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void inferredResourceRootsAreUsedAsDefaults(@TempDir Path project) throws IOException {
        write(project, "api/src/main/resources/messages.properties", "general.save=Save\n");
        write(project, "api/src/test/resources/test.properties", "test.key=ok\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(
                        "resource.main", List.of("api/src/main/resources"),
                        "resource.test", List.of("api/src/test/resources")), "test");
        ExtractionContext context = context(profile);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("config.property:general.save", "config.property:test.key");
    }

    @Test
    void sourceRootsAreUsedWhenNoPluginRootsConfigured(@TempDir Path project) throws IOException {
        write(project, "custom/resources/app.properties", "custom.key=1\n");
        write(project, "src/main/resources/default.properties", "default.key=2\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(
                        ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("custom/resources")), "test");
        ExtractionContext context = context(profile);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("config.property:custom.key");
        assertThat(artifacts.getFirst().sourceLocation())
                .isEqualTo("custom/resources/app.properties");
        assertThat(artifacts.getFirst().evidence().getFirst().sourcePath())
                .isEqualTo("custom/resources/app.properties");
        // The displaced default roots are reported, not silently skipped.
        assertThat(context.diagnostics()).singleElement().satisfies(diagnostic ->
                assertThat(diagnostic.code()).isEqualTo("properties.defaults_displaced"));
    }

    @Test
    void pluginRootsOverrideResourceSourceRootsWithoutDisplacementNoise(@TempDir Path project) throws IOException {
        write(project, "plugin/props/app.properties", "plugin.key=1\n");
        write(project, "other/resources/app.properties", "source.key=2\n");
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of("properties", Map.of("roots", List.of("plugin/props"))),
                List.of(), Map.of(
                        ProjectProfileRootKinds.RESOURCE_MAIN.name(), List.of("other/resources")), "test");
        ExtractionContext context = context(profile);

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context);

        // Explicit per-plugin roots outrank sourceRoots; an explicit override is intent, not displacement.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("config.property:plugin.key");
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void latin1PropertyFilesDoNotAbortExtraction(@TempDir Path project) throws IOException {
        Path file = project.resolve("src/main/resources/messages_es.properties");
        Files.createDirectories(file.getParent());
        Files.write(file, "general.save=Guardar\nlabel=Espa\u00f1ol\n".getBytes(StandardCharsets.ISO_8859_1));

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context(project));

        assertThat(artifacts).extracting(Artifact::id)
                .containsExactly("config.property:general.save", "config.property:label");
    }

    @Test
    void emitsNoHardcodedCorpusIdentity(@TempDir Path project) throws IOException {
        write(project, "src/main/resources/x.properties", "a.b=c\n");
        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context(project));
        assertThat(artifacts.toString()).doesNotContain("com.example");
    }

    // ---- Feature 290 (T004/AC-007/AC-011/AC-012) — role classification honesty ----

    @Test
    void sqlValuedPropertyGetsSqlStatementRoleAndUnchangedSearchableText(@TempDir Path project)
            throws IOException {
        write(project, "src/main/resources/app.properties",
                "db.query=SELECT id FROM CMS_RESOURCES\n");

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context(project));

        Artifact property = artifacts.get(0);
        assertThat(property.fields()).containsEntry("role", "sql-statement");
        // Honesty: searchableText follows the PRE-290 rule byte-for-byte — role never entered BM25 text.
        assertThat(property.searchableText()).isEqualTo("db.query SELECT id FROM CMS_RESOURCES");
    }

    @Test
    void guiKeyPropertyGetsMessageBundleRoleAndUnchangedSearchableText(@TempDir Path project)
            throws IOException {
        write(project, "src/main/resources/workplace.properties", "GUI_TITLE_HELP=Help\n");

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context(project));

        Artifact property = artifacts.get(0);
        assertThat(property.fields()).containsEntry("role", "message-bundle");
        assertThat(property.searchableText()).isEqualTo("GUI_TITLE_HELP Help");
    }

    @Test
    void dottedRuntimeKeyPropertyGetsRuntimeConfigRoleAndUnchangedSearchableText(@TempDir Path project)
            throws IOException {
        write(project, "src/main/resources/app.properties", "db.url=jdbc:mariadb://h/db\n");

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context(project));

        Artifact property = artifacts.get(0);
        assertThat(property.fields()).containsEntry("role", "runtime-config");
        assertThat(property.searchableText()).isEqualTo("db.url jdbc:mariadb://h/db");
    }

    @Test
    void redactKeyOrderingProvesClassificationRunsOnScrubbedNotRawValue(@TempDir Path project)
            throws IOException {
        // AC-011: the key matches the default redact pattern ("token"); the RAW value is verb-leading
        // SQL. A wrong call order (classify-then-scrub) would emit "sql-statement"; the correct order
        // (scrub-then-classify) sees only "[REDACTED]" and must emit "runtime-config" (redaction wins).
        write(project, "src/main/resources/app.properties",
                "auth.token.query=SELECT secret FROM CREDS\n");

        List<Artifact> artifacts = new PropertiesArtifactExtractor().extract(project, context(project));

        Artifact property = artifacts.get(0);
        assertThat(property.fields()).containsEntry("value", "[REDACTED]");
        assertThat(property.fields()).containsEntry("role", "runtime-config");
    }

    private static ExtractionContext context(Path project) {
        ProjectProfile profile = new ProjectProfile("test", project, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        return context(profile);
    }

    private static ExtractionContext context(ProjectProfile profile) {
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new ExtractionContext(profile, lookup);
    }

    private static void write(Path project, String relative, String content) throws IOException {
        Path file = project.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
