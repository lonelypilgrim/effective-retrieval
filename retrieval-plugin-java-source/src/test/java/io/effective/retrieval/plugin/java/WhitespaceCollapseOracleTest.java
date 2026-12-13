package io.effective.retrieval.plugin.java;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 494 (contract C1/C2, TQ-006): both {@code normalizeType} helpers equal their pre-494 literal
 * code on every input class that can reach them. Each helper keeps its own guard, so each has its own
 * reference: the index helper returns {@code ""} for any {@link String#isBlank()} input, the factory helper
 * only for {@code null}.
 */
class WhitespaceCollapseOracleTest {

    /** Pre-494 {@code JavaCallProjectIndex.normalizeType}, verbatim. */
    private static String indexReference(String type) {
        if (type == null || type.isBlank()) {
            return "";
        }
        return type.trim().replaceAll("\\s+", " ");
    }

    /** Pre-494 {@code JavaDeclarationArtifactFactory.normalizeType}, verbatim. */
    private static String factoryReference(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    private static final String REGEX_WHITESPACE = " \t\n\u000B\f\r";

    private static String codePoints(String s) {
        if (s == null) {
            return "null";
        }
        return s.chars().mapToObj(c -> String.format("U+%04X", c)).collect(Collectors.joining(" ", "[", "]"));
    }

    private static List<String> shapes(String c) {
        return List.of("A" + c + "B", c + "A", "A" + c, "A" + c + c + "B", c + "" + c);
    }

    /** Counts every input checked so T004 can record the case totals. */
    private static int check(List<String> inputs) {
        int failures = 0;
        List<String> messages = new ArrayList<>();
        for (String input : inputs) {
            String index = JavaCallProjectIndex.normalizeType(input);
            String indexExpected = indexReference(input);
            if (!indexExpected.equals(index)) {
                failures++;
                if (messages.size() < 20) {
                    messages.add("index " + codePoints(input) + " -> " + codePoints(index)
                            + " expected " + codePoints(indexExpected));
                }
            }
            String factory = JavaDeclarationArtifactFactory.normalizeType(input);
            String factoryExpected = factoryReference(input);
            if (!factoryExpected.equals(factory)) {
                failures++;
                if (messages.size() < 20) {
                    messages.add("factory " + codePoints(input) + " -> " + codePoints(factory)
                            + " expected " + codePoints(factoryExpected));
                }
            }
        }
        assertThat(messages).as("%d disagreements", failures).isEmpty();
        return inputs.size();
    }

    @Test
    void exhaustiveBmpSweepMatchesBothReferences() {
        List<String> inputs = new ArrayList<>(5 * 0x10000);
        for (int c = 0; c <= 0xFFFF; c++) {
            inputs.addAll(shapes(String.valueOf((char) c)));
        }
        assertThat(check(inputs)).isEqualTo(327_680);
    }

    @Test
    void supplementaryCodePointsAndLoneSurrogatesMatchBothReferences() {
        List<String> inputs = new ArrayList<>();
        for (int cp = 0x10000; cp <= 0x10FFFF; cp += 256) {
            inputs.addAll(shapes(Character.toString(cp)));
        }
        inputs.addAll(shapes(Character.toString(0x1F600)));
        inputs.addAll(shapes("\uD83D"));
        inputs.addAll(shapes("\uDE00"));
        assertThat(check(inputs)).isEqualTo(5 * (4096 + 1 + 2));
    }

    @Test
    void edgeClassesHaveTheDocumentedOutputs() {
        assertThat(JavaCallProjectIndex.normalizeType(null)).isEqualTo("");
        assertThat(JavaDeclarationArtifactFactory.normalizeType(null)).isEqualTo("");

        assertThat(JavaCallProjectIndex.normalizeType(" ")).isEqualTo("");
        assertThat(JavaDeclarationArtifactFactory.normalizeType(" ")).isEqualTo("");

        // U+2003 EM SPACE: isBlank() is true (Character.isWhitespace), trim() and \s do not touch it.
        assertThat(JavaCallProjectIndex.normalizeType(" ")).isEqualTo("");
        assertThat(JavaDeclarationArtifactFactory.normalizeType(" ")).isEqualTo(" ");

        assertThat(JavaCallProjectIndex.normalizeType(" a\t\n b ")).isEqualTo("a b");
        assertThat(JavaDeclarationArtifactFactory.normalizeType(" a\t\n b ")).isEqualTo("a b");

        // U+00A0 NO-BREAK SPACE: not trimmed, not \s, not isWhitespace.
        assertThat(JavaCallProjectIndex.normalizeType(" a ")).isEqualTo(" a ");
        assertThat(JavaDeclarationArtifactFactory.normalizeType(" a ")).isEqualTo(" a ");

        // A Unicode space inside a \s run is not part of the run: the regex arm runs, and U+00A0 / U+2003
        // survive between two collapsed runs. (UNICODE_CHARACTER_CLASS would merge all three.)
        assertThat(JavaCallProjectIndex.normalizeType("A  \tB")).isEqualTo("A   B");
        assertThat(JavaDeclarationArtifactFactory.normalizeType("A\t  B")).isEqualTo("A   B");

        // U+001F is trimmed (<= U+0020) at the ends but is not \s, so the inner one survives.
        assertThat(JavaCallProjectIndex.normalizeType("\u001Fa\u001Fb\u001F")).isEqualTo("a\u001Fb");
        assertThat(JavaDeclarationArtifactFactory.normalizeType("\u001Fa\u001Fb\u001F")).isEqualTo("a\u001Fb");

        assertThat(JavaCallProjectIndex.normalizeType("Map<K,\n V>")).isEqualTo("Map<K, V>");
        assertThat(JavaDeclarationArtifactFactory.normalizeType("Map<K,\n V>")).isEqualTo("Map<K, V>");

        assertThat(JavaCallProjectIndex.normalizeType("A 😀\t\tB")).isEqualTo("A 😀 B");
        assertThat(JavaDeclarationArtifactFactory.normalizeType("A 😀\t\tB"))
                .isEqualTo("A 😀 B");

        // Lone surrogates flanked by whitespace runs: the surrogate is kept, the runs collapse.
        assertThat(JavaCallProjectIndex.normalizeType("A \t\uD83D\n\n\uDE00\f B"))
                .isEqualTo("A \uD83D \uDE00 B");
        assertThat(JavaDeclarationArtifactFactory.normalizeType("A \t\uD83D\n\n\uDE00\f B"))
                .isEqualTo("A \uD83D \uDE00 B");
    }

    @Test
    void seededRandomStringsMatchBothReferences() {
        String regexSpaces = REGEX_WHITESPACE;
        String unicodeSpacesAndControls = "  　 \u0085\u001F\u0000\u001C​﻿";
        String plain = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789.<>,?[]@$_";
        Random random = new Random(494_2026_11_23L);
        List<String> inputs = new ArrayList<>(100_000);
        for (int i = 0; i < 100_000; i++) {
            int length = random.nextInt(41);
            StringBuilder sb = new StringBuilder(length);
            for (int j = 0; j < length; j++) {
                int roll = random.nextInt(100);
                String pool = roll < 40 ? regexSpaces : roll < 50 ? unicodeSpacesAndControls : plain;
                sb.append(pool.charAt(random.nextInt(pool.length())));
            }
            inputs.add(sb.toString());
        }
        assertThat(check(inputs)).isEqualTo(100_000);
    }

    // ---- T007: the shared collapse step directly ------------------------------------------------------

    private static final UnaryOperator<String> COLLAPSE_REFERENCE = s -> s.replaceAll("\\s+", " ");

    @Test
    void collapseWhitespaceHandlesEachRegexWhitespaceCharacter() {
        for (char c : REGEX_WHITESPACE.toCharArray()) {
            assertThat(JavaCallProjectIndex.collapseWhitespace("a" + c + "b"))
                    .as("char %s", codePoints(String.valueOf(c))).isEqualTo("a b");
        }
        assertThat(JavaCallProjectIndex.collapseWhitespace("a" + REGEX_WHITESPACE + "b")).isEqualTo("a b");
        assertThat(JavaCallProjectIndex.collapseWhitespace("a\u000Bb")).isEqualTo("a b");
    }

    @Test
    void collapseWhitespaceWithoutRegexWhitespaceReturnsAnEqualString() {
        String input = "Map<K, V> \u001F";
        assertThat(JavaCallProjectIndex.collapseWhitespace(input)).isEqualTo(input);
        assertThat(JavaCallProjectIndex.collapseWhitespace("")).isEqualTo("");
    }

    @Test
    void collapseWhitespaceMatchesTheRegexOverTheBmpSweep() {
        int checked = 0;
        List<String> messages = new ArrayList<>();
        for (int c = 0; c <= 0xFFFF; c++) {
            for (String input : shapes(String.valueOf((char) c))) {
                String expected = COLLAPSE_REFERENCE.apply(input);
                String actual = JavaCallProjectIndex.collapseWhitespace(input);
                checked++;
                if (!expected.equals(actual) && messages.size() < 20) {
                    messages.add(codePoints(input) + " -> " + codePoints(actual) + " expected " + codePoints(expected));
                }
            }
        }
        assertThat(messages).isEmpty();
        assertThat(checked).isEqualTo(327_680);
    }
}
