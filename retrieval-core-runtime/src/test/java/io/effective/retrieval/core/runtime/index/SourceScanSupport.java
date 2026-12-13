package io.effective.retrieval.core.runtime.index;

/**
 * Shared, package-visible source-scanning helpers for the {@code .../runtime/index} audit tests.
 *
 * <p>This is the SINGLE canonical home of the NORMATIVE {@code stripComments(String)} character
 * scanner so the swallow-audit guard ({@link SwallowedCatchAuditTest}) and the indexing/retrieval
 * decoupling guard ({@link IndexingRetrievalDecouplingAuditTest}) normalize Java source the SAME way
 * (no copy-paste duplication-drift). It removes {@code //} line and {@code /* *}{@code /} block
 * comments while preserving (and leaving intact, contents-and-all) string- and char-literal regions,
 * so a forbidden token confined to a comment is dropped. The sibling
 * {@link #stripCommentsAndLiterals(String)} additionally blanks the CONTENTS of string/char literals so
 * a forbidden token inside a literal is ALSO not structurally matched by an identifier/token-boundary
 * scan.
 */
final class SourceScanSupport {

    private SourceScanSupport() {
    }

    /**
     * NORMATIVE comment stripper: removes {@code //} line and {@code /* *}{@code /} block comments,
     * preserving string/char-literal regions verbatim. Used to normalize Java source BEFORE a
     * structural token scan so prose in comments cannot false-fail and literals are handled
     * deterministically.
     */
    static String stripComments(String src) {
        StringBuilder out = new StringBuilder();
        boolean inString = false;
        boolean inChar = false;
        boolean inLine = false;
        boolean inBlock = false;
        char prev = 0;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            char next = i + 1 < src.length() ? src.charAt(i + 1) : 0;
            if (inLine) {
                if (c == '\n') { inLine = false; out.append(c); }
            } else if (inBlock) {
                if (c == '*' && next == '/') { inBlock = false; i++; }
            } else if (inString) {
                out.append(c);
                if (c == '"' && prev != '\\') inString = false;
            } else if (inChar) {
                out.append(c);
                if (c == '\'' && prev != '\\') inChar = false;
            } else if (c == '/' && next == '/') {
                inLine = true; i++;
            } else if (c == '/' && next == '*') {
                inBlock = true; i++;
            } else if (c == '"') {
                inString = true; out.append(c);
            } else if (c == '\'') {
                inChar = true; out.append(c);
            } else {
                out.append(c);
            }
            prev = c;
        }
        return out.toString();
    }

    /**
     * Like {@link #stripComments(String)} but ALSO neutralizes the CONTENTS of string ({@code "..."})
     * and char ({@code '.'}) literals: the surrounding quotes and the overall character count are
     * preserved, but each inner character is replaced by a space so a forbidden token confined to a
     * literal cannot be structurally matched by an identifier/token-boundary scan. Comments are removed
     * exactly as in {@link #stripComments(String)}. Reuses the same {@code inString}/{@code inChar}/
     * {@code inLine}/{@code inBlock} state machine.
     *
     * <p>Use this (rather than {@link #stripComments(String)}) when the scan must treat tokens inside
     * BOTH comments AND literals as absent — e.g. the indexing/retrieval decoupling guard, where a
     * future {@code "rebuild("} or {@code "RetrievalService"} string literal must not false-fail.
     */
    static String stripCommentsAndLiterals(String src) {
        StringBuilder out = new StringBuilder();
        boolean inString = false;
        boolean inChar = false;
        boolean inLine = false;
        boolean inBlock = false;
        char prev = 0;
        for (int i = 0; i < src.length(); i++) {
            char c = src.charAt(i);
            char next = i + 1 < src.length() ? src.charAt(i + 1) : 0;
            if (inLine) {
                if (c == '\n') { inLine = false; out.append(c); }
            } else if (inBlock) {
                if (c == '*' && next == '/') { inBlock = false; i++; }
            } else if (inString) {
                if (c == '"' && prev != '\\') {
                    inString = false;
                    out.append(c); // closing quote preserved
                } else {
                    out.append(' '); // blank the literal content
                }
            } else if (inChar) {
                if (c == '\'' && prev != '\\') {
                    inChar = false;
                    out.append(c); // closing quote preserved
                } else {
                    out.append(' '); // blank the literal content
                }
            } else if (c == '/' && next == '/') {
                inLine = true; i++;
            } else if (c == '/' && next == '*') {
                inBlock = true; i++;
            } else if (c == '"') {
                inString = true; out.append(c); // opening quote preserved
            } else if (c == '\'') {
                inChar = true; out.append(c); // opening quote preserved
            } else {
                out.append(c);
            }
            prev = c;
        }
        return out.toString();
    }
}
