package io.effective.retrieval.javaparse;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import java.io.IOException;
import java.nio.file.Path;

/**
 * Feature 241 (contracts/parse-service.md): the parser-backend seam. The only implementation in this
 * feature is {@link JavaParserBackend} (JavaParser 3.28.2); OpenRewrite/JDT are designed-for but not
 * implemented. A profile {@code backend} value other than {@code javaparser} is rejected by
 * {@link JavaParseSettings} with {@code java.parse.unsupported_backend} (FR-015) rather than reaching
 * here.
 */
public interface ParserBackend {

    /** The stable backend id (the only supported value in this feature is {@code "javaparser"}). */
    String id();

    /**
     * Parse one Java source file at the given resolved language level. Syntax errors yield a failed
     * {@link ParsedUnit} (not an exception); an unreadable file propagates {@link IOException} exactly
     * as {@code JavaParser.parse(Path)} does, so callers keep their existing read-failure path.
     */
    ParsedUnit parse(Path file, LanguageLevel level) throws IOException;
}
