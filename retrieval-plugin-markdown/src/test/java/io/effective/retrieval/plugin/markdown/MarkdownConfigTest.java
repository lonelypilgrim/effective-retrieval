package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Configuration-read coverage for {@link MarkdownConfig#read}: defaults when unset, numeric/string/bool
 * coercion, ordered rule parsing from YAML-shaped maps (kind/status/exclude/docStatusFromFrontmatter),
 * and the {@code markdown.unknown_setting} WARN. The config layer is otherwise only smoke-tested via the
 * extractor, so these pin the parse contract directly.
 */
class MarkdownConfigTest {

    private static ExtractionContext context(Map<String, Object> markdownSettings) {
        ProjectProfile profile = new ProjectProfile("p", Path.of("."), List.of(), List.of(),
                Map.of("markdown", markdownSettings), List.of(), Map.of(), null);
        return new ExtractionContext(profile, q -> null);
    }

    @Test
    void defaultsApplyWhenNoSettings() {
        MarkdownConfig config = MarkdownConfig.read(context(Map.of()));
        assertThat(config.docsRoots).isEqualTo(MarkdownConfig.DEFAULT_DOCS_ROOTS);
        assertThat(config.filePatterns).isEqualTo(MarkdownConfig.DEFAULT_FILE_PATTERNS);
        assertThat(config.maxHeadingDepth).isEqualTo(3);
        assertThat(config.sectionBodyCharCap).isEqualTo(5000);
        assertThat(config.fileBodyCharCap).isEqualTo(8000);
        assertThat(config.fileByteCap).isEqualTo(2_000_000L);
        assertThat(config.referenceCap).isEqualTo(50);
        assertThat(config.defaultDocKind).isEqualTo(DocKind.UNKNOWN);
        assertThat(config.defaultDocStatus).isEqualTo(DocStatus.ACTIVE);
        assertThat(config.includeArchived).isFalse();
        assertThat(config.includeRejected).isFalse();
        assertThat(config.rules).isEmpty();
    }

    @Test
    void numericAndStringAndBoolCoercion() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("maxHeadingDepth", "2"); // string number
        settings.put("sectionBodyCharCap", 100); // number
        settings.put("fileByteCap", "500"); // string long
        settings.put("referenceCap", 7);
        settings.put("defaultDocKind", "guide");
        settings.put("defaultDocStatus", "draft");
        settings.put("includeArchived", true);
        settings.put("includeRejected", "true");
        MarkdownConfig config = MarkdownConfig.read(context(settings));
        assertThat(config.maxHeadingDepth).isEqualTo(2);
        assertThat(config.sectionBodyCharCap).isEqualTo(100);
        assertThat(config.fileByteCap).isEqualTo(500L);
        assertThat(config.referenceCap).isEqualTo(7);
        assertThat(config.defaultDocKind).isEqualTo(DocKind.GUIDE);
        assertThat(config.defaultDocStatus).isEqualTo(DocStatus.DRAFT);
        assertThat(config.includeArchived).isTrue();
        assertThat(config.includeRejected).isTrue();
    }

    @Test
    void malformedNumberFallsBackToDefaultAndEmitsWarn() {
        ExtractionContext ctx = context(Map.of("referenceCap", "abc"));
        MarkdownConfig config = MarkdownConfig.read(ctx);
        assertThat(config.referenceCap).isEqualTo(MarkdownConfig.DEFAULT_REFERENCE_CAP); // default applied
        // Honesty: a malformed numeric setting surfaces exactly one markdown.malformed_settings WARN.
        var malformed = ctx.diagnostics().stream()
                .filter(d -> d.code().equals("markdown.malformed_settings")).toList();
        assertThat(malformed).hasSize(1);
        assertThat(malformed.get(0).severity())
                .isEqualTo(io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN);
        assertThat(malformed.get(0).details()).containsEntry("key", "referenceCap");
    }

    @Test
    void wellFormedNumericSettingsEmitNoMalformedWarn() {
        ExtractionContext ctx = context(Map.of("maxHeadingDepth", "2", "referenceCap", 10,
                "fileByteCap", "500"));
        MarkdownConfig.read(ctx);
        assertThat(ctx.diagnostics()).noneMatch(d -> d.code().equals("markdown.malformed_settings"));
    }

    @Test
    void everyNumericKeyEmitsAMalformedWarnWhenNonNumericString() {
        // All five numeric keys must surface the malformed WARN + fall back to their own default.
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("maxHeadingDepth", "x");
        settings.put("sectionBodyCharCap", "y");
        settings.put("fileBodyCharCap", "z");
        settings.put("fileByteCap", "q");
        settings.put("referenceCap", "w");
        ExtractionContext ctx = context(settings);
        MarkdownConfig config = MarkdownConfig.read(ctx);
        assertThat(config.maxHeadingDepth).isEqualTo(MarkdownConfig.DEFAULT_MAX_HEADING_DEPTH);
        assertThat(config.sectionBodyCharCap).isEqualTo(MarkdownConfig.DEFAULT_SECTION_BODY_CAP);
        assertThat(config.fileBodyCharCap).isEqualTo(MarkdownConfig.DEFAULT_FILE_BODY_CAP);
        assertThat(config.fileByteCap).isEqualTo(MarkdownConfig.DEFAULT_FILE_BYTE_CAP);
        assertThat(config.referenceCap).isEqualTo(MarkdownConfig.DEFAULT_REFERENCE_CAP);
        var keys = ctx.diagnostics().stream()
                .filter(d -> d.code().equals("markdown.malformed_settings"))
                .map(d -> d.details().get("key")).toList();
        assertThat(keys).containsExactlyInAnyOrder("maxHeadingDepth", "sectionBodyCharCap",
                "fileBodyCharCap", "fileByteCap", "referenceCap");
    }

    @Test
    void aNonStringNonNumberNumericValueAlsoEmitsMalformedWarnAndDefaults() {
        // A boolean/list under a numeric key is neither Number nor parseable String → WARN + default.
        ExtractionContext ctx = context(Map.of("referenceCap", true));
        MarkdownConfig config = MarkdownConfig.read(ctx);
        assertThat(config.referenceCap).isEqualTo(MarkdownConfig.DEFAULT_REFERENCE_CAP);
        assertThat(ctx.diagnostics()).filteredOn(d -> d.code().equals("markdown.malformed_settings"))
                .hasSize(1);
    }

    @Test
    void aBlankNumericStringFallsBackWithAWarn() {
        ExtractionContext ctx = context(Map.of("maxHeadingDepth", "   "));
        MarkdownConfig config = MarkdownConfig.read(ctx);
        assertThat(config.maxHeadingDepth).isEqualTo(MarkdownConfig.DEFAULT_MAX_HEADING_DEPTH);
        assertThat(ctx.diagnostics()).anyMatch(d -> d.code().equals("markdown.malformed_settings"));
    }

    @Test
    void aNegativeNumericStringIsAcceptedAsParsedNotMalformed() {
        // "-1" is a valid integer literal: parsed (no WARN). We assert the honesty boundary precisely —
        // malformed means "not numeric", not "out of an expected range".
        ExtractionContext ctx = context(Map.of("maxHeadingDepth", "-1"));
        MarkdownConfig config = MarkdownConfig.read(ctx);
        assertThat(config.maxHeadingDepth).isEqualTo(-1);
        assertThat(ctx.diagnostics()).noneMatch(d -> d.code().equals("markdown.malformed_settings"));
    }

    @Test
    void docsRootsAndFilePatternsOverride() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("docsRoots", List.of("documentation"));
        settings.put("filePatterns", List.of("*.md"));
        MarkdownConfig config = MarkdownConfig.read(context(settings));
        assertThat(config.docsRoots).containsExactly("documentation");
        assertThat(config.filePatterns).containsExactly("*.md");
    }

    @Test
    void rulesAreParsedFromOrderedMaps() {
        Map<String, Object> r1 = new LinkedHashMap<>();
        r1.put("pattern", "docs/internal/**");
        r1.put("exclude", true);
        Map<String, Object> r2 = new LinkedHashMap<>();
        r2.put("pattern", "docs/legacy/**");
        r2.put("docKind", "guide");
        r2.put("docStatus", "archived");
        Map<String, Object> r3 = new LinkedHashMap<>();
        r3.put("pattern", "docs/adr/**");
        r3.put("docStatusFromFrontmatter", true);
        r3.put("docStatusDefault", "draft");

        MarkdownConfig config = MarkdownConfig.read(context(Map.of("docs.rules", List.of(r1, r2, r3))));
        assertThat(config.rules).hasSize(3);
        assertThat(config.rules.get(0).exclude()).isTrue();
        assertThat(config.rules.get(0).matches("docs/internal/x.md")).isTrue();
        assertThat(config.rules.get(1).kind()).isEqualTo(DocKind.GUIDE);
        assertThat(config.rules.get(1).status()).isEqualTo(DocStatus.ARCHIVED);
        assertThat(config.rules.get(2).docStatusFromFrontmatter()).isTrue();
        assertThat(config.rules.get(2).docStatusDefault()).isEqualTo(DocStatus.DRAFT);
    }

    @Test
    void aRuleWithoutAPatternIsDropped() {
        Map<String, Object> bad = new LinkedHashMap<>();
        bad.put("docKind", "guide"); // no pattern
        MarkdownConfig config = MarkdownConfig.read(context(Map.of("docs.rules", List.of(bad))));
        assertThat(config.rules).isEmpty();
    }

    @Test
    void unknownSettingEmitsWarn() {
        ExtractionContext ctx = context(Map.of("bogusKey", 1));
        MarkdownConfig.read(ctx);
        assertThat(ctx.diagnostics()).extracting(d -> d.code()).contains("markdown.unknown_setting");
        assertThat(ctx.diagnostics()).filteredOn(d -> d.code().equals("markdown.unknown_setting"))
                .allMatch(d -> d.severity() == io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN);
    }

    @Test
    void knownSettingsEmitNoUnknownWarn() {
        ExtractionContext ctx = context(Map.of("maxHeadingDepth", 2, "referenceCap", 10));
        MarkdownConfig.read(ctx);
        assertThat(ctx.diagnostics()).noneMatch(d -> d.code().equals("markdown.unknown_setting"));
    }

    @Test
    void emptyOverrideListsFallBackToDefaults() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("docsRoots", List.of()); // empty → fallback
        settings.put("filePatterns", List.of());
        MarkdownConfig config = MarkdownConfig.read(context(settings));
        assertThat(config.docsRoots).isEqualTo(MarkdownConfig.DEFAULT_DOCS_ROOTS);
        assertThat(config.filePatterns).isEqualTo(MarkdownConfig.DEFAULT_FILE_PATTERNS);
    }

    @Test
    void allConfigKeysHaveTypeTokenAndDescription() {
        assertThat(MarkdownConfig.CONFIG_KEYS).allSatisfy(k -> {
            assertThat(k.key()).isNotBlank();
            assertThat(k.valueType()).isIn("list<string>", "string", "number");
            assertThat(k.description()).isNotBlank();
        });
    }

    @Test
    void unknownDefaultDocKindFoldsToUnknownEnum() {
        MarkdownConfig config = MarkdownConfig.read(context(Map.of("defaultDocKind", "videoguide")));
        assertThat(config.defaultDocKind).isEqualTo(DocKind.UNKNOWN);
    }

    @Test
    void rulesPreserveOrderForFirstMatchWins() {
        Map<String, Object> r1 = new LinkedHashMap<>();
        r1.put("pattern", "docs/**");
        r1.put("docKind", "guide");
        Map<String, Object> r2 = new LinkedHashMap<>();
        r2.put("pattern", "docs/adr/**");
        r2.put("docKind", "adr");
        MarkdownConfig config = MarkdownConfig.read(context(Map.of("docs.rules", List.of(r1, r2))));
        // The broad docs/** rule is first; first-match-wins means it shadows docs/adr/**.
        assertThat(config.rules.get(0).pattern()).isEqualTo("docs/**");
        assertThat(config.rules.get(1).pattern()).isEqualTo("docs/adr/**");
    }
}
