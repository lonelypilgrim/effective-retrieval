package io.effective.retrieval.core.runtime.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 253 (FR-006 / FR-008 / SC-001..SC-004 / SC-006 / TQ-001/003/004): EXECUTABLE guard that the
 * DEAD {@code IndexingCoordinator → RetrievalService} back-reference is severed and STAYS severed.
 *
 * <p>Reads {@code IndexingCoordinator.java}, NORMALIZES it with the single-source normative
 * {@link SourceScanSupport#stripCommentsAndLiterals(String)} character scanner (removing {@code //}
 * line / {@code /* *}{@code /} block comments AND blanking the CONTENTS of string/char literals), then
 * asserts — matched on TOKEN/IDENTIFIER BOUNDARY (NOT naive substring) — that the source contains:
 * <ul>
 *   <li>NO {@code legacyRetrievalService} field/identifier (FR-001/FR-005/FR-006 → SC-001);</li>
 *   <li>NO {@code rebuild(} method form (FR-003 → SC-003) — the bare word {@code rebuild} in prose
 *       is allowed;</li>
 *   <li>NO {@code RetrievalService} SIMPLE-NAME token in ANY form — import line, fully-qualified
 *       {@code io.…service.RetrievalService}, or a bare type reference (FR-002/FR-006 → SC-002) — so
 *       re-coupling cannot bypass the guard via an FQN; matched on {@code \bRetrievalService\b} so a
 *       larger identifier that merely embeds the substring ({@code legacyRetrievalService},
 *       {@code mockRetrievalService}, {@code RetrievalServiceAdapter}) is NOT flagged.</li>
 * </ul>
 * It ALSO asserts {@code RetrievalStatus} is STILL present (FR-004/SC-004 over-removal guard — the
 * still-used {@code exportSnapshot}/{@code importSnapshot} return type must survive the deletion).
 *
 * <p>Self-validation ({@code @Test}s below) proves the scanner FLAGS each forbidden symbol (one
 * positive per symbol + an FQN positive) and does NOT false-fail on a forbidden token confined to a
 * comment OR a string/char literal (all three forbidden patterns assert non-match after
 * {@code stripCommentsAndLiterals}) or on a non-type identifier that embeds {@code RetrievalService}.
 */
class IndexingRetrievalDecouplingAuditTest {

    /** EXACT identifier {@code legacyRetrievalService}, bounded so a larger embedding id is not matched. */
    private static final Pattern LEGACY_FIELD =
            Pattern.compile("\\blegacyRetrievalService\\b");
    /** The {@code rebuild(} method/open-paren form (NOT the bare word {@code rebuild} in prose). */
    private static final Pattern REBUILD_CALL =
            Pattern.compile("\\brebuild\\s*\\(");
    /**
     * The {@code RetrievalService} SIMPLE-NAME token on a WORD/IDENTIFIER boundary. {@code \b} before
     * the {@code R} excludes {@code legacyRetrievalService}/{@code mockRetrievalService}; {@code \b}
     * after the {@code e} excludes {@code RetrievalServiceAdapter}. A leading {@code .} in an FQN
     * ({@code …service.RetrievalService}) is a non-word char, so {@code \b} still matches there —
     * catching import / FQN / bare-type uniformly.
     */
    private static final Pattern RETRIEVAL_SERVICE_TYPE =
            Pattern.compile("\\bRetrievalService\\b");
    /** The still-live {@code RetrievalStatus} type (over-removal guard). */
    private static final Pattern RETRIEVAL_STATUS =
            Pattern.compile("\\bRetrievalStatus\\b");

    private static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null
                && current.getFileName().toString().equals("retrieval-core-runtime")) {
            return current.getParent();
        }
        return current;
    }

    private static Path coordinatorSource() {
        return repoRoot().resolve("retrieval-core-runtime/src/main/java/io/effective/retrieval/"
                + "core/runtime/index/IndexingCoordinator.java");
    }

    @Test
    void indexingCoordinatorHasNoRetrievalServiceBackReference() throws IOException {
        Path source = coordinatorSource();
        assertThat(Files.isRegularFile(source))
                .as("IndexingCoordinator.java must exist at: " + source).isTrue();
        String normalized = SourceScanSupport.stripCommentsAndLiterals(Files.readString(source));

        assertThat(LEGACY_FIELD.matcher(normalized).find())
                .as("IndexingCoordinator must NOT reference the dead 'legacyRetrievalService' "
                        + "field/identifier (FR-001/FR-005/SC-001).")
                .isFalse();

        assertThat(REBUILD_CALL.matcher(normalized).find())
                .as("IndexingCoordinator must NOT declare/call the dead 'rebuild(' method "
                        + "(FR-003/SC-003).")
                .isFalse();

        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(normalized).find())
                .as("IndexingCoordinator must NOT reference the 'RetrievalService' type in ANY form "
                        + "(import, FQN io.…service.RetrievalService, or bare type) (FR-002/FR-006/SC-002).")
                .isFalse();

        // Over-removal guard: the deletion must NOT strip the still-used RetrievalStatus.
        assertThat(RETRIEVAL_STATUS.matcher(normalized).find())
                .as("IndexingCoordinator MUST still reference 'RetrievalStatus' (exportSnapshot/"
                        + "importSnapshot return type) — deletion over-removed it (FR-004/SC-004).")
                .isTrue();
    }

    // ---- Self-validation (TQ-004): the scanner FLAGS each forbidden symbol and tolerates legit prose. ----

    @Test
    void scannerFlagsLegacyFieldIdentifier() {
        String src = "class X { private final RetrievalServiceFoo legacyRetrievalService; }";
        assertThat(LEGACY_FIELD.matcher(SourceScanSupport.stripComments(src)).find())
                .as("positive: the exact 'legacyRetrievalService' identifier must be flagged").isTrue();
    }

    @Test
    void scannerFlagsRebuildMethodForm() {
        String src = "class X { RetrievalStatus rebuild(Path p) { return null; } }";
        assertThat(REBUILD_CALL.matcher(SourceScanSupport.stripComments(src)).find())
                .as("positive: the 'rebuild(' method form must be flagged").isTrue();
    }

    @Test
    void scannerFlagsRetrievalServiceImportAndBareType() {
        String importForm = "import io.effective.retrieval.core.runtime.service.RetrievalService;";
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(SourceScanSupport.stripComments(importForm)).find())
                .as("positive: the RetrievalService import simple-name must be flagged").isTrue();

        String bareType = "class X { private final RetrievalService svc; }";
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(SourceScanSupport.stripComments(bareType)).find())
                .as("positive: a bare RetrievalService type reference must be flagged").isTrue();
    }

    @Test
    void scannerFlagsRetrievalServiceFullyQualifiedReCoupling() {
        // FQN positive: no import line, no bare type — re-coupling via the fully-qualified name.
        String fqn = "class X { io.effective.retrieval.core.runtime.service.RetrievalService f() "
                + "{ return null; } }";
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(SourceScanSupport.stripComments(fqn)).find())
                .as("FQN positive: a fully-qualified RetrievalService usage must be flagged "
                        + "(re-coupling cannot bypass via FQN)").isTrue();
    }

    @Test
    void scannerIgnoresForbiddenTokensInCommentsAndStringLiterals() {
        // Forbidden tokens appear ONLY inside a block comment AND inside a string literal in otherwise
        // CLEAN source. After stripCommentsAndLiterals the comment is removed and the literal contents
        // are blanked, so NONE of the three forbidden patterns may match.
        String src = "class X {\n"
                + "  /* RetrievalService legacyRetrievalService rebuild( */\n"
                + "  String x = \"rebuild( RetrievalService legacyRetrievalService\";\n"
                + "}\n";
        String normalized = SourceScanSupport.stripCommentsAndLiterals(src);

        assertThat(LEGACY_FIELD.matcher(normalized).find())
                .as("negative: 'legacyRetrievalService' confined to a comment/string literal must NOT "
                        + "be flagged after stripCommentsAndLiterals")
                .isFalse();
        assertThat(REBUILD_CALL.matcher(normalized).find())
                .as("negative: 'rebuild(' confined to a comment/string literal must NOT be flagged "
                        + "after stripCommentsAndLiterals")
                .isFalse();
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(normalized).find())
                .as("negative: 'RetrievalService' confined to a comment/string literal must NOT be "
                        + "flagged after stripCommentsAndLiterals")
                .isFalse();
    }

    @Test
    void scannerIgnoresForbiddenTokensInLineCommentsAndCharLiterals() {
        // Companion to the block-comment/string-literal negative above: prove stripCommentsAndLiterals
        // ALSO neutralizes forbidden tokens confined to a `//` LINE comment and to a CHAR literal
        // context (the inLine/inChar states of the scanner). None of the three forbidden patterns may
        // match after normalization.

        // (a) `//` LINE comment carrying all three forbidden tokens, in otherwise CLEAN source.
        String lineComment = "class X {\n"
                + "  // legacyRetrievalService rebuild( RetrievalService\n"
                + "  int y = 1;\n"
                + "}\n";
        String normalizedLine = SourceScanSupport.stripCommentsAndLiterals(lineComment);
        assertThat(LEGACY_FIELD.matcher(normalizedLine).find())
                .as("negative: 'legacyRetrievalService' confined to a // LINE comment must NOT be "
                        + "flagged after stripCommentsAndLiterals (inLine state)")
                .isFalse();
        assertThat(REBUILD_CALL.matcher(normalizedLine).find())
                .as("negative: 'rebuild(' confined to a // LINE comment must NOT be flagged after "
                        + "stripCommentsAndLiterals (inLine state)")
                .isFalse();
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(normalizedLine).find())
                .as("negative: 'RetrievalService' confined to a // LINE comment must NOT be flagged "
                        + "after stripCommentsAndLiterals (inLine state)")
                .isFalse();

        // (b) CHAR-literal context: a real char literal followed by a // line comment carrying the
        // forbidden tokens — exercises the inChar state (the `'x'` literal) plus inLine. The char
        // literal contents are blanked and the comment is dropped, so nothing forbidden remains.
        String charLiteral = "class X { char c = 'x'; // legacyRetrievalService rebuild( RetrievalService\n}\n";
        String normalizedChar = SourceScanSupport.stripCommentsAndLiterals(charLiteral);
        assertThat(LEGACY_FIELD.matcher(normalizedChar).find())
                .as("negative: 'legacyRetrievalService' in a char-literal-bearing line's comment must "
                        + "NOT be flagged after stripCommentsAndLiterals (inChar + inLine states)")
                .isFalse();
        assertThat(REBUILD_CALL.matcher(normalizedChar).find())
                .as("negative: 'rebuild(' in a char-literal-bearing line's comment must NOT be flagged "
                        + "after stripCommentsAndLiterals (inChar + inLine states)")
                .isFalse();
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(normalizedChar).find())
                .as("negative: 'RetrievalService' in a char-literal-bearing line's comment must NOT be "
                        + "flagged after stripCommentsAndLiterals (inChar + inLine states)")
                .isFalse();
    }

    @Test
    void scannerDoesNotFlagEmbeddingNonTypeIdentifiers() {
        // Token-boundary negative: identifiers that merely EMBED the RetrievalService substring but are
        // not the forbidden simple-name type token must NOT be flagged.
        String mockField = "class X { private final Object mockRetrievalService = null; }";
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(SourceScanSupport.stripComments(mockField)).find())
                .as("negative: 'mockRetrievalService' embeds but is not the RetrievalService type token")
                .isFalse();

        String adapterType = "class X { private final RetrievalServiceAdapter a = null; }";
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(SourceScanSupport.stripComments(adapterType)).find())
                .as("negative: 'RetrievalServiceAdapter' embeds but is a distinct type token")
                .isFalse();

        // And legacyRetrievalService must not trip the RetrievalService simple-name scan either.
        String legacy = "class X { private final Object legacyRetrievalService = null; }";
        assertThat(RETRIEVAL_SERVICE_TYPE.matcher(SourceScanSupport.stripComments(legacy)).find())
                .as("negative: 'legacyRetrievalService' embeds but is not the RetrievalService type token")
                .isFalse();
    }
}
