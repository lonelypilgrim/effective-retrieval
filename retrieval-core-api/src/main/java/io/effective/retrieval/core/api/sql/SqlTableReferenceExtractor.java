package io.effective.retrieval.core.api.sql;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 288 — the SHARED, pure-static SQL table-reference salvage utility. Runs over a raw
 * SQL-shaped string (a {@code config.property} value) and returns the salvaged {@code reads}/
 * {@code writes} table references, plus any unresolved residue (a table-position placeholder or a
 * truncation-boundary drop).
 *
 * <p>BOTH the artifact-phase mint and the link-phase emission call {@link #salvage(String)} over the
 * SAME string, so the minted {@code db.table} node id equals the emitted link's target id
 * byte-identically (INV-1 — no dangling-link drop).
 *
 * <p>This is a generic ANSI-SQL FROM/JOIN/INSERT/UPDATE/DELETE/MERGE/REPLACE tokenizer mapping onto the
 * EXISTING core-api {@code db.table} identity model ({@link DatabaseTableIdentity}/{@link ArtifactIds}).
 * It is distilled from a sibling persistence-sink table-salvage tool (feature 247) used by another
 * plugin, minus that tool's markup-specific residue handling (its include/dynamic-tag resolution and
 * its artifact-typed accessors). This utility operates on a raw {@link String} ONLY and carries no
 * config-file-format, markup-language, or corpus-specific knowledge (Principle I — no framework/DSL
 * parser; the genericity guard asserts this directly).
 *
 * <p>Adopts every table-position guard the sibling tool has (function-call / pseudo-table / derived-table
 * / reserved-keyword skip, comma-join split, CTE strip, comment + string-literal strip, confidence
 * banding) and ADDS: the {@code SELECT/INSERT/UPDATE/DELETE/MERGE/REPLACE/WITH} word-anchored
 * SQL-detection gate (the sibling tool assumes it already has SQL); {@code MERGE INTO}/
 * {@code REPLACE INTO} write anchors; {@code #{...}} as a second table-position residue and
 * dynamic-shape signal (alongside {@code ${...}}); {@code ||}-concatenation as a dynamic-shape signal;
 * and the {@code value_truncated} boundary guard (the sibling tool has no length cap to guard against).
 */
public final class SqlTableReferenceExtractor {

    /** A salvaged literal table reference. */
    public record SalvagedRef(DatabaseTableIdentity identity, String linkType, Confidence confidence,
            String fragment) {
    }

    /** An unresolved table-position residue: a placeholder macro, or a truncation-boundary drop. */
    public record Residue(String code, String token) {
    }

    /** The outcome of salvaging one value. A non-SQL value yields an empty result (no refs, no residues). */
    public record Result(List<SalvagedRef> refs, List<Residue> residues) {
        public boolean isEmpty() {
            return refs.isEmpty() && residues.isEmpty();
        }
    }

    /** Table position is a {@code ${...}}/{@code #{...}} placeholder, or otherwise unparseable. */
    public static final String RESIDUE_DYNAMIC_UNRESOLVED = "sqlconfig.dynamic_sql_unresolved";
    /** The value sits at the upstream length cap and its last salvaged token abuts the boundary. */
    public static final String RESIDUE_VALUE_TRUNCATED = "sqlconfig.value_truncated";

    private static final Result EMPTY = new Result(List.of(), List.of());

    /**
     * Mirrors the upstream config-value length cap (feature 282's {@code MAX_VALUE_LENGTH}). Restated
     * here because this utility lives in core-api while the cap is declared in the properties-plugin
     * extractor; sharing it as one constant (or a contract test pinning the two together) is a
     * documented hardening follow-up so a future cap change cannot silently desync this guard.
     */
    static final int MAX_VALUE_LENGTH = 2_000;

    private static final Set<String> PSEUDO_TABLES = Set.of("dual");
    private static final String IDENTIFIER = "(?:\"[^\"]+\"|`[^`]+`|\\[[^\\]]+\\]|[A-Za-z0-9_]+)";
    private static final String QUALIFIED_IDENTIFIER = "(" + IDENTIFIER + ")(?:\\s*\\.\\s*(" + IDENTIFIER
            + "))?(?:\\s*\\.\\s*(" + IDENTIFIER + "))?";

    private static final Pattern SQL_LEAD = Pattern.compile(
            "^(SELECT|INSERT|UPDATE|DELETE|MERGE|REPLACE|WITH)\\b", Pattern.CASE_INSENSITIVE);
    // Feature 290 (T008/FR-004): a BROADER "is this a SQL statement" gate than SQL_LEAD — the same
    // DML/CTE alphabet UNION the DDL alphabet (CREATE/ALTER/DROP/TRUNCATE/GRANT). Used ONLY by
    // looksLikeSql (the role classifier's question); salvage/SQL_LEAD/table-minting are unaffected —
    // DDL still mints no db.table, which is correct (a CREATE TABLE statement names no reads/writes ref).
    private static final Pattern SQL_LEAD_BROAD = Pattern.compile(
            "^(SELECT|INSERT|UPDATE|DELETE|MERGE|REPLACE|WITH|CREATE|ALTER|DROP|TRUNCATE|GRANT)\\b",
            Pattern.CASE_INSENSITIVE);
    // Searched (not prefix-matched) over the CTE-stripped text: a WITH-prefix's CTE body is already
    // blanked, but the leftover "WITH <name> AS" literal (when no trailing bare SELECT follows to blank
    // it too — see stripCteDefinitions) is NOT blanked, so a strict "starts with" check would misclassify
    // `WITH c AS (...) DELETE FROM T` as "unknown" and fall through to the dual-scan default, whose
    // FROM_TABLE anchor would then spuriously also match the "FROM" inside "DELETE FROM" (FR-001a).
    // Leftmost-match avoids that: it finds the genuine effective verb regardless of CTE leftovers.
    private static final Pattern VERB_ANYWHERE = Pattern.compile(
            "\\b(SELECT|INSERT|UPDATE|DELETE|MERGE|REPLACE)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FROM_TABLE = Pattern.compile("\\bFROM\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern JOIN_TABLE = Pattern.compile(
            "\\b(?:(?:INNER|CROSS)\\s+|(?:LEFT|RIGHT|FULL)(?:\\s+OUTER)?\\s+)?JOIN\\s+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UPDATE_TABLE = Pattern.compile("\\bUPDATE\\s+", Pattern.CASE_INSENSITIVE);
    /**
     * Feature 355 (FR-006): what has to follow {@code UPDATE <table>} before that identifier is
     * believed to be a table — a {@code SET} clause with an ASSIGNMENT.
     *
     * <p>{@code UPDATE} is the only verb that can be fooled by prose. Every other one requires a
     * second keyword before the identifier ({@code FROM}, {@code INTO}), whereas real SQL puts the
     * table directly after {@code UPDATE} — so any config value beginning "Update &lt;noun&gt;" minted a
     * table. On {@code openmrs-core} that was five bogus tables from UI strings ({@code THE},
     * {@code INDEKS}, {@code PROPOSED}, {@code PENYIMPANAN}, {@code ELEMENT}) and, worse, two
     * {@code UPDATE CONCEPT} strings attaching their evidence to the REAL {@code concept} table.
     *
     * <p><b>The assignment is required, not just the {@code SET} keyword.</b> A bare-adjacency rule
     * still mints {@code THE} from {@code "Update the set of concepts"} — {@code set} genuinely is the
     * next token after {@code the}, case-insensitively. {@code = } is what separates a SQL assignment
     * from an English noun.
     */
    private static final Pattern SET_ASSIGNMENT = Pattern.compile(
            "\\s*"
                    // MySQL multi-table: UPDATE t, u SET t.a = u.b
                    + "(?:,\\s*" + QUALIFIED_IDENTIFIER + "\\s*)*"
                    // an alias, with or without AS: UPDATE t AS x SET …, UPDATE t x SET …
                    // The lookahead is required: without it `SET` itself matches as the alias and the
                    // pattern then demands a SECOND SET, rejecting every ordinary statement.
                    + "(?:(?:AS\\s+)?(?!SET\\b)" + IDENTIFIER + "\\s+)?"
                    + "\\bSET\\s+"
                    // either a column assignment, or the SQL-standard row form: SET (a,b) = (1,2)
                    + "(?:" + QUALIFIED_IDENTIFIER + "\\s*=|\\()",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INSERT_TABLE = Pattern.compile("\\bINSERT\\s+INTO\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern DELETE_TABLE = Pattern.compile("\\bDELETE\\s+FROM\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern MERGE_TABLE = Pattern.compile("\\bMERGE\\s+INTO\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern REPLACE_TABLE = Pattern.compile("\\bREPLACE\\s+INTO\\s+", Pattern.CASE_INSENSITIVE);
    // No leading ^: matched via Matcher.region(...) + lookingAt(), which anchors at the region start and
    // reports ABSOLUTE offsets — required so the truncation-boundary check (FR-009) can compare an
    // identifier's end offset against the ORIGINAL value's length.
    private static final Pattern LEADING_IDENTIFIER = Pattern.compile(QUALIFIED_IDENTIFIER);
    private static final String QUALIFIER_SOURCE = "config.sql";

    private SqlTableReferenceExtractor() {
    }

    /**
     * Feature 290 (T008/FR-004/data-model §2) — a generic, DDL-inclusive "is this value a SQL
     * statement" gate, distinct from and broader than {@link #salvage(String)}'s private DML/CTE-only
     * {@code SQL_LEAD}. Answers only "is this SQL-shaped"; it mints no table reference and does not
     * affect {@code salvage}. {@code null}/blank ⇒ {@code false}.
     */
    public static boolean looksLikeSql(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String noComments = stripSqlComments(value);
        return SQL_LEAD_BROAD.matcher(noComments.stripLeading()).find();
    }

    /**
     * Salvages table references from {@code value}. Deterministic: both the artifact-phase mint and the
     * link-phase emission call this method with the SAME string so refs/residues are identical, and the
     * minted node id equals the link target id by construction (INV-1/FR-013).
     */
    public static Result salvage(String value) {
        if (value == null || value.isBlank()) {
            return EMPTY;
        }
        String noComments = stripSqlComments(value);
        if (!SQL_LEAD.matcher(noComments.stripLeading()).find()) {
            return EMPTY;
        }
        boolean dynamicShaped = noComments.contains("${") || noComments.contains("#{")
                || noComments.contains("||");
        boolean truncationCandidate = value.length() == MAX_VALUE_LENGTH;
        String scanSql = stripCteDefinitions(noComments);
        String verb = effectiveVerb(scanSql);

        List<SalvagedRef> refs = new ArrayList<>();
        List<Residue> residues = new ArrayList<>();
        Set<String> seenRefKeys = new LinkedHashSet<>();
        Set<String> seenResidueTokens = new LinkedHashSet<>();
        ScanState state = new ScanState(scanSql, dynamicShaped, truncationCandidate, value.length(), refs,
                residues, seenRefKeys, seenResidueTokens);

        switch (verb) {
            case "select" -> scan(state, List.of(FROM_TABLE, JOIN_TABLE), "reads");
            case "update" -> scan(state, List.of(UPDATE_TABLE), "writes");
            case "insert" -> scan(state, List.of(INSERT_TABLE), "writes");
            case "delete" -> scan(state, List.of(DELETE_TABLE), "writes");
            case "merge" -> scan(state, List.of(MERGE_TABLE), "writes");
            case "replace" -> scan(state, List.of(REPLACE_TABLE), "writes");
            default -> {
                // A WITH-prefixed value whose CTE-stripped surviving text does not lead with a bare
                // SELECT (e.g. `WITH c AS (...) INSERT INTO t ...`) lands here. The CTE body (including
                // any inner FROM) was already blanked by stripCteDefinitions, so the read-anchor scan
                // below finds nothing spurious and the write-anchor scan finds the real target (FR-001a).
                scan(state, List.of(FROM_TABLE, JOIN_TABLE), "reads");
                scan(state, List.of(UPDATE_TABLE, INSERT_TABLE, DELETE_TABLE, MERGE_TABLE, REPLACE_TABLE),
                        "writes");
            }
        }
        return new Result(List.copyOf(refs), List.copyOf(residues));
    }

    /** Threads the fixed per-call parameters through the scan/process/comma-list helpers. */
    private record ScanState(String sql, boolean dynamicShaped, boolean truncationCandidate, int valueLength,
            List<SalvagedRef> refs, List<Residue> residues, Set<String> seenRefKeys,
            Set<String> seenResidueTokens) {
    }

    private static String effectiveVerb(String scanSql) {
        Matcher verb = VERB_ANYWHERE.matcher(scanSql);
        if (!verb.find()) {
            return "unknown";
        }
        return verb.group(1).toLowerCase(Locale.ROOT);
    }

    private static void scan(ScanState state, List<Pattern> anchors, String linkType) {
        for (Pattern anchor : anchors) {
            Matcher matcher = anchor.matcher(state.sql());
            while (matcher.find()) {
                processReference(state, matcher.end(), anchor, linkType);
            }
        }
    }

    private static void processReference(ScanState state, int anchorEnd, Pattern anchor, String linkType) {
        String sql = state.sql();
        int pos = skipLeadingWhitespace(sql, anchorEnd);
        if (pos >= sql.length() || sql.charAt(pos) == '(') {
            // End of input, or a parenthesized derived table/subquery — not a table reference.
            return;
        }
        if (sql.startsWith("${", pos) || sql.startsWith("#{", pos)) {
            String token = residueToken(sql, pos);
            if (state.seenResidueTokens().add(token)) {
                state.residues().add(new Residue(RESIDUE_DYNAMIC_UNRESOLVED, token));
            }
            return;
        }
        Matcher identifier = LEADING_IDENTIFIER.matcher(sql);
        identifier.region(pos, sql.length());
        if (!identifier.lookingAt()) {
            // A genuinely unparseable table position (garbage after the verb anchor, e.g.
            // `SELECT @@@ FROM ;` or `FROM @@@garbage`) is the SAME "no-fabrication" case as a
            // ${}/#{} macro (AC-008): mint nothing, but surface exactly one dynamic_sql_unresolved
            // residue (deduped by token) so the drop is visible to agents instead of silently vanishing.
            String token = garbageToken(sql, pos);
            if (state.seenResidueTokens().add(token)) {
                state.residues().add(new Residue(RESIDUE_DYNAMIC_UNRESOLVED, token));
            }
            return;
        }
        if (isReservedTableKeyword(identifier.group(1))) {
            // A LATERAL/APPLY derived-table alias is reduced-precision residue, not a table.
            return;
        }
        if (anchor == UPDATE_TABLE && !isUpdateTarget(state, sql, identifier.end())) {
            // Every other decline branch in this method surfaces a residue so the drop is visible to
            // an agent instead of vanishing (AC-008). This one must too: the overwhelmingly common
            // case is prose that merely begins with the word "Update", but the same branch also
            // catches an UPDATE form this pattern does not know, and silence would make the two
            // indistinguishable.
            String token = identifier.group();
            if (state.seenResidueTokens().add(token)) {
                state.residues().add(new Residue(RESIDUE_DYNAMIC_UNRESOLVED, token));
            }
            return;
        }
        boolean fromOrJoin = anchor == FROM_TABLE || anchor == JOIN_TABLE;
        if (fromOrJoin) {
            if (isFunctionCall(sql, identifier.end())) {
                return;
            }
            if (isPseudoTable(identifier)) {
                return;
            }
        }
        addRef(state, linkType, identifier, identifier.group(), identifier.end());
        if (fromOrJoin) {
            scanCommaList(state, identifier.end(), linkType);
        }
    }

    /**
     * Feature 355 (FR-006 / FR-006a): is the identifier at {@code identifierEnd} the target of a real
     * {@code UPDATE … SET … =} statement?
     *
     * <p>The truncation check comes FIRST and deliberately answers {@code true}. A value cut at the
     * {@value #MAX_VALUE_LENGTH}-character cap whose {@code SET} fell beyond the cut must reach
     * {@link #addRef}, which turns it into {@link #RESIDUE_VALUE_TRUNCATED} — visible residue rather
     * than silence. Tightening the positive rule must not manufacture a confident negative out of a
     * statement whose end we know we cannot see.
     */
    private static boolean isUpdateTarget(ScanState state, String sql, int identifierEnd) {
        if (state.truncationCandidate() && identifierEnd == state.valueLength()) {
            return true;
        }
        Matcher setClause = SET_ASSIGNMENT.matcher(sql);
        setClause.region(identifierEnd, sql.length());
        return setClause.lookingAt();
    }

    private static void addRef(ScanState state, String linkType, Matcher identifier, String fragment,
            int absoluteEnd) {
        if (state.truncationCandidate() && absoluteEnd == state.valueLength()) {
            if (state.seenResidueTokens().add(fragment)) {
                state.residues().add(new Residue(RESIDUE_VALUE_TRUNCATED, fragment));
            }
            return;
        }
        DatabaseTableIdentity identity = identity(identifier);
        String targetId = ArtifactIds.databaseTable(identity);
        String refKey = linkType + ":" + targetId;
        if (state.seenRefKeys().add(refKey)) {
            Confidence confidence = state.dynamicShaped() ? Confidence.HEURISTIC : Confidence.INFERRED;
            state.refs().add(new SalvagedRef(identity, linkType, confidence, fragment));
        }
    }

    /** Old-style comma-join list: `FROM a, b, c`. Walks comma-separated candidates from {@code start}
     * (absolute offset into {@code state.sql()}) until a clause keyword, a function/derived table, or
     * end of input. */
    private static void scanCommaList(ScanState state, int start, String linkType) {
        String sql = state.sql();
        int cursor = start;
        while (true) {
            int comma = sql.indexOf(',', cursor);
            if (comma < 0) {
                return;
            }
            String head = sql.substring(cursor, comma);
            if (head.matches("(?is).*\\b(WHERE|JOIN|ON|GROUP|ORDER|HAVING|UNION|SET|VALUES)\\b.*")
                    || head.contains("(")) {
                return;
            }
            int candidateStart = skipLeadingWhitespace(sql, comma + 1);
            if (candidateStart >= sql.length()) {
                return;
            }
            if (sql.startsWith("${", candidateStart) || sql.startsWith("#{", candidateStart)) {
                String token = residueToken(sql, candidateStart);
                if (state.seenResidueTokens().add(token)) {
                    state.residues().add(new Residue(RESIDUE_DYNAMIC_UNRESOLVED, token));
                }
                cursor = candidateStart + token.length();
                continue;
            }
            Matcher identifier = LEADING_IDENTIFIER.matcher(sql);
            identifier.region(candidateStart, sql.length());
            if (identifier.lookingAt() && !isReservedTableKeyword(identifier.group(1))
                    && !isFunctionCall(sql, identifier.end()) && !isPseudoTable(identifier)) {
                addRef(state, linkType, identifier, identifier.group(), identifier.end());
                cursor = identifier.end();
                continue;
            }
            cursor = candidateStart;
        }
    }

    private static int skipLeadingWhitespace(String sql, int from) {
        int i = from;
        while (i < sql.length() && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        return i;
    }

    private static String residueToken(String sql, int macroStart) {
        int end = macroStart;
        while (end < sql.length()) {
            char c = sql.charAt(end);
            if (Character.isWhitespace(c) || c == ',' || c == ')' || c == ';') {
                break;
            }
            end++;
        }
        return sql.substring(macroStart, end);
    }

    /** Captures a bounded "garbage" token at an unparseable table position: the run of non-whitespace
     * characters starting at {@code pos} (at least one character, so a lone stray delimiter like
     * {@code ;} still yields a non-empty residue token). */
    private static String garbageToken(String sql, int pos) {
        int end = pos;
        while (end < sql.length() && !Character.isWhitespace(sql.charAt(end))) {
            end++;
        }
        if (end == pos) {
            end = Math.min(pos + 1, sql.length());
        }
        return sql.substring(pos, end);
    }

    private static boolean isReservedTableKeyword(String token) {
        String unquoted = token.replaceAll("^[\"`\\[]|[\"`\\]]$", "");
        return unquoted.equalsIgnoreCase("LATERAL") || unquoted.equalsIgnoreCase("APPLY");
    }

    /** The matched identifier is immediately (modulo whitespace) followed by {@code (} — a table-valued /
     * set-returning function call, not a table reference. */
    private static boolean isFunctionCall(String sql, int afterIdentifier) {
        int i = afterIdentifier;
        while (i < sql.length() && Character.isWhitespace(sql.charAt(i))) {
            i++;
        }
        return i < sql.length() && sql.charAt(i) == '(';
    }

    /** A known parenless pseudo-table (e.g. {@code dual}) names no real table. Only an unqualified,
     * non-delimited identifier can be a pseudo-table. */
    private static boolean isPseudoTable(Matcher identifier) {
        if (identifier.group(2) != null) {
            return false;
        }
        return PSEUDO_TABLES.contains(identifier.group(1).toLowerCase(Locale.ROOT));
    }

    private static DatabaseTableIdentity identity(Matcher matcher) {
        if (matcher.group(3) != null) {
            return DatabaseTableIdentity.qualified(matcher.group(1), matcher.group(2), matcher.group(3),
                    QUALIFIER_SOURCE);
        }
        if (matcher.group(2) != null) {
            return DatabaseTableIdentity.qualified(null, matcher.group(1), matcher.group(2), QUALIFIER_SOURCE);
        }
        return DatabaseTableIdentity.qualified(null, null, matcher.group(1), QUALIFIER_SOURCE);
    }

    /** A leading {@code WITH ... AS ( ... )} CTE-definition block is stripped (balanced-paren) so the CTE
     * name is never in table position (FR-004). Repeated for chained CTEs. Blanks with spaces, preserving
     * string length/positions so offsets computed here stay valid against the original value. */
    static String stripCteDefinitions(String sql) {
        String result = sql;
        Pattern withStart = Pattern.compile("\\bWITH\\b", Pattern.CASE_INSENSITIVE);
        Pattern asParen = Pattern.compile("\\bAS\\s*\\(", Pattern.CASE_INSENSITIVE);
        if (!withStart.matcher(result).find()) {
            return result;
        }
        StringBuilder out = new StringBuilder(result);
        Matcher as = asParen.matcher(out);
        while (as.find()) {
            int open = out.indexOf("(", as.start());
            if (open < 0) {
                break;
            }
            int close = matchingParen(out, open);
            if (close < 0) {
                break;
            }
            for (int i = open; i <= close; i++) {
                out.setCharAt(i, ' ');
            }
            as = asParen.matcher(out);
        }
        Matcher withMatcher = withStart.matcher(out);
        if (withMatcher.find()) {
            // Blank the CTE-name-list connective text ("WITH c AS", ", c2 AS", ...) up to whichever
            // effective-verb keyword comes FIRST (VERB_ANYWHERE's own alphabet) — NOT specifically the
            // first SELECT. Searching for "the first surviving SELECT" alone is wrong when the real
            // statement is `INSERT INTO T SELECT ... FROM src`: that INSERT's own data-source SELECT
            // would be (wrongly) treated as "the surviving SELECT after WITH", blanking away "INSERT
            // INTO T" too and losing the write (FR-001a). Stopping at the leftmost verb instead — here
            // INSERT — leaves "INSERT INTO T SELECT ... FROM src" intact so effectiveVerb() finds INSERT.
            Matcher verbAfterWith = VERB_ANYWHERE.matcher(out);
            if (verbAfterWith.find(withMatcher.end())) {
                for (int i = withMatcher.start(); i < verbAfterWith.start(); i++) {
                    out.setCharAt(i, ' ');
                }
            }
        }
        return out.toString();
    }

    private static int matchingParen(CharSequence s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** Neutralizes SQL line comments ({@code -- ...}), block comments ({@code /* ... *}{@code /}), and
     * single-quoted string literals ({@code '...'}, with {@code ''} escape) by blanking them to spaces
     * (preserving length/positions), so a table-like token inside a comment or a string literal is never
     * mistaken for a live reference (FR-004a). */
    static String stripSqlComments(String sql) {
        StringBuilder stripped = new StringBuilder(sql);
        for (int index = 0; index < sql.length(); index++) {
            char current = sql.charAt(index);
            if (current == '-' && index + 1 < sql.length() && sql.charAt(index + 1) == '-') {
                stripped.setCharAt(index, ' ');
                stripped.setCharAt(index + 1, ' ');
                index += 2;
                while (index < sql.length() && sql.charAt(index) != '\n') {
                    stripped.setCharAt(index, ' ');
                    index++;
                }
                index--;
            } else if (current == '/' && index + 1 < sql.length() && sql.charAt(index + 1) == '*') {
                stripped.setCharAt(index, ' ');
                stripped.setCharAt(index + 1, ' ');
                index += 2;
                while (index < sql.length()) {
                    stripped.setCharAt(index, sql.charAt(index) == '\n' ? '\n' : ' ');
                    if (sql.charAt(index) == '*' && index + 1 < sql.length() && sql.charAt(index + 1) == '/') {
                        stripped.setCharAt(index + 1, ' ');
                        index++;
                        break;
                    }
                    index++;
                }
            } else if (current == '\'') {
                stripped.setCharAt(index, ' ');
                index++;
                while (index < sql.length()) {
                    if (sql.charAt(index) == '\'' && index + 1 < sql.length() && sql.charAt(index + 1) == '\'') {
                        stripped.setCharAt(index, ' ');
                        stripped.setCharAt(index + 1, ' ');
                        index += 2;
                        continue;
                    }
                    if (sql.charAt(index) == '\'') {
                        stripped.setCharAt(index, ' ');
                        break;
                    }
                    stripped.setCharAt(index, ' ');
                    index++;
                }
            }
        }
        return stripped.toString();
    }
}
