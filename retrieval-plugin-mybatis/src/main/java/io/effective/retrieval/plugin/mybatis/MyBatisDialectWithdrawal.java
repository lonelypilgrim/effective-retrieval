package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Feature 457 (FR-006): proves that a lost 0.2.4 fallback role was a dialect keyword read as a table, on statement
 * text that did not change. It never claims a parser-produced role, a quoted or qualified target, or a word that
 * also occurs outside the dialect construct. The six eligible names need no list of their own: a word qualifies only
 * through {@link MyBatisSqlAnalyzer#dialectToken}, so any other target fails the text witness.
 */
final class MyBatisDialectWithdrawal {
    private static final Pattern BIND_PARAMETER = Pattern.compile("(?<!\\\\)#\\{[^{}]*}");

    private MyBatisDialectWithdrawal() {
    }

    static boolean proves(Artifact old, Artifact replacement, Link link) {
        DatabaseTableIdentity target;
        try {
            target = DatabaseTableIdentity.parse(link.targetId(), "sql");
        } catch (IllegalArgumentException ex) {
            return false;
        }
        String word = target.table().normalized();
        if (!target.catalog().isMissing() || !target.schema().isMissing() || target.table().quoted()
                || !fallbackOnly(link) || replacement == null
                || !(old.fields().get("sql") instanceof String sql) || !sql.equals(replacement.fields().get("sql"))
                || !old.sourceLocation().equals(replacement.sourceLocation())
                || !(replacement.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> analysis)
                || !"INCOMPLETE".equals(analysis.get("coverage"))) {
            return false;
        }
        // The analyzer saw each #{...} bind parameter rendered as '?' (MyBatisShapeExpander.renderText); the stored
        // text keeps the raw token, whose '#' the neutral scanner refuses. A parameter is a value, never a name.
        String rendered = BIND_PARAMETER.matcher(sql).replaceAll("?");
        MyBatisSqlTokens.Scan scan = MyBatisSqlTokens.scan(rendered);
        if (scan.reason() != null || scan.firstHole() < rendered.length()) {
            return false;
        }
        List<MyBatisSqlTokens.Lexeme> tokens = scan.tokens();
        int occurrences = 0;
        for (int i = 0; i < tokens.size(); i++) {
            if (!tokens.get(i).is(word)) {
                continue;
            }
            if (tokens.get(i).depth() != 0
                    || !MyBatisSqlAnalyzer.dialectToken(tokens, tokens.size(), i, link.type())) {
                return false;
            }
            occurrences++;
        }
        return occurrences > 0;
    }

    private static boolean fallbackOnly(Link link) {
        // A role that drew on another file (a cross-file <include>, a Java constant) is outside the stored text this
        // proof reads: the extractor drops what it cannot inline, so that text cannot witness it.
        return link.fields().get(MyBatisAnalysis.FIELD) instanceof Map<?, ?> dependency
                && !dependency.containsKey("sourceInputs")
                && dependency.get("omittedSupportCount") instanceof Number omitted && omitted.intValue() == 0
                && dependency.get("support") instanceof List<?> support && !support.isEmpty()
                && support.stream().allMatch(sample -> sample instanceof Map<?, ?> witness
                && "REGEX_FALLBACK".equals(witness.get("provenance")));
    }
}
