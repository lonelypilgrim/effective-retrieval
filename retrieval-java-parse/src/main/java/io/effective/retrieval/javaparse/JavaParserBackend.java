package io.effective.retrieval.javaparse;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Feature 241: the JavaParser-backed {@link ParserBackend} (3.28.2). Constructs a
 * {@link ParserConfiguration} at the resolved {@link LanguageLevel} and parses one file, mapping the
 * result into a {@link ParsedUnit}. This is the ONE place a {@code JavaParser} is constructed for the
 * routed extractors (FR-002): the per-extractor hardcoded {@code JAVA_17} configs are removed.
 *
 * <p>Feature 347: tokens stay enabled for the parse itself so every node receives a {@code Range}.
 * Immediately afterwards {@link LexerStateReleaser} drops the token linked-list, including the token
 * ranges reachable from comment nodes — {@code CompilationUnit.walk} does not visit those, and they
 * pin the entire per-file {@code JavaToken} chain on their own. Production extractors read
 * {@code getRange()}/{@code getBegin()}, never tokens.
 *
 * <p>An {@link IOException} (unreadable file) is PROPAGATED — exactly as {@code JavaParser.parse(Path)}
 * does today — so each caller keeps its existing {@code READ_FAILURE} catch distinct from the
 * {@code PARSE_FAILURE} path it derives from {@link ParsedUnit#success()} (FR-004 parity).
 */
public final class JavaParserBackend implements ParserBackend {

    public static final String ID = "javaparser";

    private final AstCompaction compaction;

    public JavaParserBackend() {
        this(AstCompaction.forProcess());
    }

    /** Feature 486: the run's compactor; {@link AstCompaction#NONE} leaves trees as parsed. */
    JavaParserBackend(AstCompaction compaction) {
        this.compaction = java.util.Objects.requireNonNull(compaction, "compaction");
    }

    /** Feature 486 (FR-007): whether the trees this backend returns are compacted. */
    AstCompaction.Mode compactionMode() {
        return compaction.mode();
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public ParsedUnit parse(Path file, LanguageLevel level) throws IOException {
        return parse(file, level, ParseService.UNCACHE_MIN_BYTES);
    }

    /**
     * Feature 347 (FR-014): files at or above {@code uncacheMinBytes} are parsed without comment
     * attribution. Comments carry no extracted fact ({@code AstCommentConsumerGuardTest}) and
     * detaching them does not move a single node range ({@code CommentAttributionRangeTest}), so this
     * is a pure cost saving.
     *
     * <p><b>The language-level processor is deliberately NOT stripped, and that is a correction to
     * the source branch.</b> The branch removed it in the same band to avoid a validator walk over an
     * attached token chain. It is not output-neutral: that processor carries
     * {@code Java10PostProcessor.varNodeCreator}, which rewrites {@code ClassOrInterfaceType("var")}
     * into {@code VarType}, and {@code JavaCallLinkExtractor} branches on {@code isVarType()} —
     * without it a {@code var} local is recorded with the literal type {@code "var"}, which shadows a
     * same-named field and never resolves. That silently changes {@code calls} edges in files the run
     * does NOT refuse, so nothing reports it. Measured directly: with the processor
     * {@code isVarType=true}, without it {@code isVarType=false}. The heap motivation is also gone:
     * the sources that made the validator walk expensive are megabyte-scale generated files, and
     * those are now refused outright by the size cap rather than parsed in this band.
     *
     * <p>{@link #stripLanguageLevelProcessor} is retained, unused by the parse path, purely so
     * {@code ParserProcessorOrderPinTest} keeps pinning which processor index 3 IS — if a JavaParser
     * upgrade reorders that list, the pin fails loudly instead of a future change stripping something
     * else by the same index.
     */
    ParsedUnit parse(Path file, LanguageLevel level, long uncacheMinBytes) throws IOException {
        ParserConfiguration configuration = new ParserConfiguration().setLanguageLevel(level);
        if (uncacheMinBytes > 0 && Files.size(file) >= uncacheMinBytes) {
            // Comment attribution only. The language-level processor is NOT stripped — see below.
            configuration.setAttributeComments(false);
        }
        ParseResult<CompilationUnit> result = new JavaParser(configuration).parse(file);
        if (!result.isSuccessful() || result.getResult().isEmpty()) {
            return ParsedUnit.failure(file, result.getProblems());
        }
        CompilationUnit unit = result.getResult().orElseThrow();
        // Feature 347 (FR-005/FR-006): tokens stayed ENABLED for the parse, so every node received a
        // Range; the chain is dropped now that it has served its purpose. setStoreTokens(false) is
        // the cheaper mechanism and is rejected: it never populates the ranges evidence needs.
        LexerStateReleaser.release(unit, compaction);
        return ParsedUnit.success(file, unit);
    }

    /**
     * JavaParser 3.28.2 {@code ParserConfiguration} constructor order: unicode escapes, line endings,
     * comment attribution, language level (validator + post-processor), symbol resolver, lexical
     * preservation. Index 3 is the language-level processor, pinned by
     * {@code ParserProcessorOrderPinTest} — a version bump that reorders the list fails there rather
     * than silently stripping a different processor.
     */
    static void stripLanguageLevelProcessor(ParserConfiguration configuration) {
        var processors = configuration.getProcessors();
        if (processors.size() >= 4) {
            processors.remove(3);
        }
    }
}
