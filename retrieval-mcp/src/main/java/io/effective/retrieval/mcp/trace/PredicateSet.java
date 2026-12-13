package io.effective.retrieval.mcp.trace;

/**
 * The four derived booleans recorded <em>instead of</em> an argument value (FR-002c).
 *
 * <p>This is a fixed, named list in the capture path — deliberately not a configurable expression,
 * so capture can never be widened by configuration. What IS configurable is <em>where</em> it
 * applies: the committed (tool, parameter) mapping of FR-016c.
 */
public record PredicateSet(
        boolean matchesIdentifierGrammar,
        boolean containsPathSeparator,
        boolean containsGlobOrRegexMetacharacter,
        boolean isFullyQualifiedName
) {
}
