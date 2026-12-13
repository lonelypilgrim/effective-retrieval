package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 509 (FR-001, plan D1): classifies one masked SQL statement as {@code ALTER TABLE},
 * {@code CREATE INDEX} or {@code MERGE}, and names its target and referenced tables.
 *
 * <p>The input is the extractor's statement text: comments and string literals already blanked, leading
 * whitespace removed, owner variables already stripped. Every pattern is anchored at the start, so a verb
 * in a string, a comment or the middle of a statement is never read. Inside a procedure body, the statements
 * after its first {@code ;} are statements of their own and are read (spec Edge Cases). {@code CREATE TABLE}
 * is not classified here; the extractor's existing match keeps producing it.
 *
 * <p>Every table name these patterns read is a whole name: {@link #TABLE} reads the longest qualified name and
 * then requires that no identifier character follows. Without that, {@code ALTER TABLE ACME_ORDER$HIST} would
 * read {@code ACME_ORDER}, and a {@code script.references_table} link could land on a different, real table.
 * Such a statement is {@link Unparsed}; such a foreign-key target is not read. The keyword groups before a
 * name ({@code IF EXISTS}, {@code ONLY}, {@code TABLE}) are possessive, so a name that fails the check is
 * never retried as the keyword itself ({@code ALTER TABLE IF EXISTS ACME_ORDER$HIST} does not name {@code IF}).
 */
final class SqlScriptStatements {

    static final String CREATE_TABLE = "create_table";
    static final String ALTER_TABLE = "alter_table";
    static final String CREATE_INDEX = "create_index";
    static final String MERGE = "merge";

    /** The spec's fixed verb order, used for {@code statementCounts} and the evidence snippet. */
    static final List<String> VERBS = List.of(CREATE_TABLE, ALTER_TABLE, CREATE_INDEX, MERGE);

    static final String IDENTIFIER = "(?:\"[^\"]+\"|`[^`]+`|\\[[^\\]]+\\]|[A-Za-z0-9_]+)";

    /** One to three dotted name components, each in its own group: three groups in all. */
    static final String QUALIFIED = "(" + IDENTIFIER + ")(?:\\s*\\.\\s*(" + IDENTIFIER
            + "))?(?:\\s*\\.\\s*(" + IDENTIFIER + "))?";

    /**
     * A whole table name: the longest {@link #QUALIFIED} match, taken atomically so it never backs off to a
     * prefix ({@code ACME.ORDER$X} is not {@code ACME}). A bare last component must be followed by no
     * identifier character ({@code $}, {@code #}, {@code @}, a letter or digit of any script); a quoted one
     * ends at its closing delimiter, so {@code "Order Line"ADD} is read. The groups are QUALIFIED's three.
     */
    static final String TABLE = "(?>" + QUALIFIED + ")(?:(?<=[\"`\\]])|(?![\\w$#@\\p{L}\\p{N}]))";

    private static final String INDEX_MODIFIERS = "CREATE\\s+(?:(?:UNIQUE|BITMAP|CLUSTERED|NONCLUSTERED)\\s+)*INDEX";
    private static final int FLAGS = Pattern.CASE_INSENSITIVE;

    private static final Pattern ALTER_PREFIX = Pattern.compile("ALTER\\s+TABLE\\b", FLAGS);
    private static final Pattern ALTER = Pattern.compile(
            "ALTER\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?+(?:ONLY\\s+)?+" + TABLE, FLAGS);
    /** A foreign-key target: only after a closing parenthesis, so a column named {@code references} is not one. */
    private static final Pattern FOREIGN_KEY = Pattern.compile("\\)\\s*REFERENCES\\s+" + TABLE, FLAGS);

    private static final Pattern INDEX_PREFIX = Pattern.compile(INDEX_MODIFIERS + "\\b", FLAGS);
    /** Group 1 is the optional index name; groups 2–4 the table. */
    private static final Pattern INDEX = Pattern.compile(INDEX_MODIFIERS
            + "\\s+(?:CONCURRENTLY\\s+)?(?:IF\\s+NOT\\s+EXISTS\\s+)?(?:(?!ON\\b)(" + IDENTIFIER
            + "(?:\\s*\\.\\s*" + IDENTIFIER + ")?)\\s+)?ON\\s+(?:ONLY\\s+)?+(?:TABLE\\s+)?+" + TABLE, FLAGS);

    private static final Pattern MERGE_PREFIX = Pattern.compile("MERGE\\b", FLAGS);
    /**
     * Groups 1–3 are the target; group 4 is a subquery's opening parenthesis; groups 5–7 a named source.
     * The lookahead keeps {@code INTO} and {@code USING} from being read as the target when {@code INTO}
     * is omitted, and {@code USING} from being read as an alias.
     */
    private static final Pattern MERGE_STATEMENT = Pattern.compile(
            "MERGE\\s+(?:INTO\\s+)?(?!(?:INTO|USING)\\b)" + TABLE + "(?:\\s+(?:AS\\s+)?(?!USING\\b)"
                    + IDENTIFIER + ")?\\s+USING(?:\\s*(\\()|\\s+" + TABLE + ")", FLAGS);

    private SqlScriptStatements() {
    }

    sealed interface Outcome permits Recognised, Unparsed {
    }

    /** A statement whose verb and target were read. {@code indexName} is the raw index name, or null. */
    record Recognised(String verb, DatabaseTableIdentity target, List<DatabaseTableIdentity> references,
            String indexName) implements Outcome {
        Recognised {
            references = List.copyOf(references);
        }
    }

    /** A statement that opens with a recognised verb but whose target could not be read (FR-006). */
    record Unparsed(String verb) implements Outcome {
    }

    /** Empty when the statement is none of the three verbs. */
    static Optional<Outcome> classify(String maskedStatement) {
        if (ALTER_PREFIX.matcher(maskedStatement).lookingAt()) {
            Matcher m = ALTER.matcher(maskedStatement);
            if (!m.lookingAt()) {
                return Optional.of(new Unparsed(ALTER_TABLE));
            }
            List<DatabaseTableIdentity> references = new ArrayList<>();
            Matcher fk = FOREIGN_KEY.matcher(maskedStatement);
            fk.region(m.end(), maskedStatement.length());
            while (fk.find()) {
                references.add(identity(fk, 1));
            }
            return Optional.of(new Recognised(ALTER_TABLE, identity(m, 1), references, null));
        }
        if (INDEX_PREFIX.matcher(maskedStatement).lookingAt()) {
            Matcher m = INDEX.matcher(maskedStatement);
            if (!m.lookingAt()) {
                return Optional.of(new Unparsed(CREATE_INDEX));
            }
            return Optional.of(new Recognised(CREATE_INDEX, identity(m, 2), List.of(), m.group(1)));
        }
        if (MERGE_PREFIX.matcher(maskedStatement).lookingAt()) {
            Matcher m = MERGE_STATEMENT.matcher(maskedStatement);
            if (!m.lookingAt()) {
                return Optional.of(new Unparsed(MERGE));
            }
            List<DatabaseTableIdentity> references = m.group(4) != null ? List.of() : List.of(identity(m, 5));
            return Optional.of(new Recognised(MERGE, identity(m, 1), references, null));
        }
        return Optional.empty();
    }

    /**
     * The identity of the three name groups starting at {@code first}, read exactly as the extractor reads a
     * {@code CREATE TABLE} name, so a script's table id equals the id of the table it names.
     */
    static DatabaseTableIdentity identity(Matcher matcher, int first) {
        String a = matcher.group(first);
        String b = matcher.group(first + 1);
        String c = matcher.group(first + 2);
        if (c != null) {
            return DatabaseTableIdentity.qualified(a, b, c, "sql.ddl");
        }
        if (b != null) {
            return DatabaseTableIdentity.qualified(null, a, b, "sql.ddl");
        }
        return DatabaseTableIdentity.unqualified(a, "sql.ddl");
    }
}
