package io.effective.retrieval.core.api.plugin.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.sdk.RegexExtractorTemplate.NamedPattern;
import io.effective.retrieval.core.api.plugin.sdk.RegexExtractorTemplate.RegexMatch;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class RegexExtractorTemplateGoldenTest {

    private static final NamedPattern INCLUDE = new NamedPattern(
            "include", Pattern.compile("<#include\\s+\"([^\"]+)\""));
    private static final NamedPattern MACRO = new NamedPattern(
            "macro", Pattern.compile("<#macro\\s+(\\w+)"));

    @Test
    void singleMatchPerPatternYieldsExpectedLineNumberAndGroup() {
        String content = String.join("\n",
                "line 1",
                "<#include \"common.ftl\">",
                "line 3",
                "<#macro renderUser>",
                "</#macro>");

        List<RegexMatch> matches = RegexExtractorTemplate.apply(content, List.of(INCLUDE, MACRO));

        assertThat(matches).hasSize(2);
        RegexMatch include = matches.get(0);
        assertThat(include.patternName()).isEqualTo("include");
        assertThat(include.groups()).containsExactly("common.ftl");
        assertThat(include.lineNumber()).isEqualTo(2);
        RegexMatch macro = matches.get(1);
        assertThat(macro.patternName()).isEqualTo("macro");
        assertThat(macro.groups()).containsExactly("renderUser");
        assertThat(macro.lineNumber()).isEqualTo(4);
    }

    @Test
    void noMatchesReturnsEmptyList() {
        String content = "no patterns here\nnone\n";

        List<RegexMatch> matches = RegexExtractorTemplate.apply(content, List.of(INCLUDE, MACRO));

        assertThat(matches).isEmpty();
    }

    @Test
    void multipleMatchesOfSamePatternYieldedInSourceOrder() {
        String content = String.join("\n",
                "<#include \"a.ftl\">",
                "<#include \"b.ftl\">",
                "<#include \"c.ftl\">");

        List<RegexMatch> matches = RegexExtractorTemplate.apply(content, List.of(INCLUDE));

        assertThat(matches).hasSize(3);
        assertThat(matches).extracting(RegexMatch::lineNumber).containsExactly(1, 2, 3);
        assertThat(matches).extracting(m -> m.groups().get(0)).containsExactly("a.ftl", "b.ftl", "c.ftl");
    }

    @Test
    void multilineMatchUsesStartLine() {
        Pattern multi = Pattern.compile("<#macro\\s+(\\w+)\\s+(\\w+)", Pattern.DOTALL);
        String content = String.join("\n",
                "line 1",
                "<#macro renderUser",
                "  arg1>");

        List<RegexMatch> matches = RegexExtractorTemplate.apply(content, List.of(new NamedPattern("multi", multi)));

        assertThat(matches).hasSize(1);
        // Match starts on line 2 even though it spans into line 3.
        assertThat(matches.get(0).lineNumber()).isEqualTo(2);
        assertThat(matches.get(0).groups()).containsExactly("renderUser", "arg1");
    }

    @Test
    void mixedPatternResultsAreSortedBySourceOrder() {
        String content = String.join("\n",
                "<#macro firstMacro>",
                "<#include \"middle.ftl\">",
                "<#macro lastMacro>");

        List<RegexMatch> matches = RegexExtractorTemplate.apply(content, List.of(INCLUDE, MACRO));

        assertThat(matches).extracting(RegexMatch::patternName)
                .containsExactly("macro", "include", "macro");
        assertThat(matches).extracting(RegexMatch::lineNumber).containsExactly(1, 2, 3);
    }

    @Test
    void nonCapturingPatternProducesEmptyGroupsAndFullMatchText() {
        Pattern noCapture = Pattern.compile("(?:foo|bar)");

        List<RegexMatch> matches = RegexExtractorTemplate.apply("foo on line 1\nbar on line 2",
                List.of(new NamedPattern("alt", noCapture)));

        assertThat(matches).hasSize(2);
        assertThat(matches.get(0).groups()).isEmpty();
        assertThat(matches.get(0).matchText()).isEqualTo("foo");
        assertThat(matches.get(1).matchText()).isEqualTo("bar");
        assertThat(matches.get(1).lineNumber()).isEqualTo(2);
    }

    @Test
    void emptyContentReturnsEmptyList() {
        assertThat(RegexExtractorTemplate.apply("", List.of(INCLUDE))).isEmpty();
        assertThat(RegexExtractorTemplate.apply(null, List.of(INCLUDE))).isEmpty();
    }

    @Test
    void emptyPatternListReturnsEmptyList() {
        assertThat(RegexExtractorTemplate.apply("any content", List.of())).isEmpty();
        assertThat(RegexExtractorTemplate.apply("any content", null)).isEmpty();
    }

    @Test
    void firstLineMatchUsesLineNumberOne() {
        List<RegexMatch> matches = RegexExtractorTemplate.apply(
                "<#include \"first.ftl\">\nrest",
                List.of(INCLUDE));

        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).lineNumber()).isEqualTo(1);
        assertThat(matches.get(0).startOffset()).isEqualTo(0);
    }

    @Test
    void patternWithMultipleCapturingGroupsYieldsAllGroupsInOrder() {
        Pattern multi = Pattern.compile("<form\\s+action=\"([^\"]+)\"\\s+method=\"([^\"]+)\"");

        List<RegexMatch> matches = RegexExtractorTemplate.apply(
                "<form action=\"/save\" method=\"POST\">",
                List.of(new NamedPattern("form", multi)));

        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).groups()).containsExactly("/save", "POST");
    }

    @Test
    void optionalCapturingGroupYieldsNullWhenUnmatched() {
        // FR-026: null preserved for unmatched optional groups.
        Pattern optional = Pattern.compile("<tag\\s+name=\"([^\"]+)\"(?:\\s+type=\"([^\"]+)\")?");

        List<RegexMatch> matches = RegexExtractorTemplate.apply(
                "<tag name=\"only-name\">",
                List.of(new NamedPattern("tag", optional)));

        assertThat(matches).hasSize(1);
        assertThat(matches.get(0).groups()).hasSize(2);
        assertThat(matches.get(0).groups().get(0)).isEqualTo("only-name");
        assertThat(matches.get(0).groups().get(1)).isNull();
    }

    @Test
    void matchTextContainsFullMatchedTextBoundedByPattern() {
        // The INCLUDE pattern is `<#include\s+"([^"]+)"` — it does NOT include
        // the trailing `>`. So matchText is what the regex actually matched,
        // not "the include directive including the closing bracket".
        List<RegexMatch> matches = RegexExtractorTemplate.apply(
                "<#include \"x.ftl\">",
                List.of(INCLUDE));

        assertThat(matches.get(0).matchText()).isEqualTo("<#include \"x.ftl\"");
    }

    @Test
    void startOffsetMatchesPositionInContent() {
        // Match starts at offset 11 (after "prefix text").
        List<RegexMatch> matches = RegexExtractorTemplate.apply(
                "prefix text<#include \"x.ftl\">",
                List.of(INCLUDE));

        assertThat(matches.get(0).startOffset()).isEqualTo(11);
    }

    @Test
    void namedPatternRejectsNullName() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new NamedPattern(null, Pattern.compile("x")))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void namedPatternRejectsNullPattern() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new NamedPattern("name", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void regexMatchRejectsLineNumberZeroOrNegative() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new RegexMatch("p", "t", List.of(), 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
