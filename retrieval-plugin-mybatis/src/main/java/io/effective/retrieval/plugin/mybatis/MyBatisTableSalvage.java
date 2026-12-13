package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 247 — the SINGLE source of truth for MyBatis persistence-sink table salvage (D6/H-2).
 *
 * <p>Runs over a {@code mybatis.statement} artifact's persisted, tag-stripped, include-inlined
 * {@code sql} field and returns the per-reference salvaged table refs plus the unresolved residue.
 * BOTH the artifact-phase {@link MyBatisTableArtifactFactory} (mints {@code db.table} nodes) and the
 * link-phase {@link MyBatisTableLinkExtractor} (emits {@code reads}/{@code writes} links) call this
 * helper, so node id and link target id are byte-identical by construction (INV-1).
 *
 * <p>Per the C-1 fix (FR-006a): the upstream-stamped {@code unsupportedReason="unsupported_statement_shape"}
 * is IGNORED here — salvage runs anyway. Only the table-name-level stamped reasons
 * ({@code dynamic_include}/{@code missing_include}/{@code cross_file_include}/{@code dynamic_table_substitution})
 * bail the whole statement.
 */
final class MyBatisTableSalvage {

    /** A salvaged literal table reference. */
    record SalvagedRef(DatabaseTableIdentity identity, String linkType, Confidence confidence,
            String fragment) {
    }

    /** An unresolved table-position residue (a {@code ${}} macro) or a whole-statement bail reason. */
    record Residue(String reason, String token) {
    }

    /** The outcome of salvaging one statement. */
    record Result(List<SalvagedRef> refs, List<Residue> residues) {
        boolean isEmpty() {
            return refs.isEmpty() && residues.isEmpty();
        }
    }

    static final String STAMP_DYNAMIC_XML = "unsupported_statement_shape";
    private static final Set<String> WHOLE_STATEMENT_BAIL_REASONS = Set.of(
            "dynamic_include", "missing_include", "cross_file_include", "dynamic_table_substitution");
    // H1: known pseudo-tables that occupy a FROM/JOIN slot but name no real table. `dual` carries no
    // parens (so the function-call guard does not catch it) yet must never mint a `db.table:DUAL`.
    private static final Set<String> PSEUDO_TABLES = Set.of("dual");

    private static final String IDENTIFIER = "(?:\"[^\"]+\"|`[^`]+`|\\[[^\\]]+\\]|[A-Za-z0-9_]+)";
    private static final String QUALIFIED_IDENTIFIER = "(" + IDENTIFIER + ")(?:\\s*\\.\\s*(" + IDENTIFIER
            + "))?(?:\\s*\\.\\s*(" + IDENTIFIER + "))?";
    // Keyword anchors that introduce a table-position reference.
    private static final Pattern FROM_TABLE = Pattern.compile("\\bFROM\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern JOIN_TABLE = Pattern.compile("\\b(?:(?:INNER|CROSS)\\s+|(?:LEFT|RIGHT|FULL)"
            + "(?:\\s+OUTER)?\\s+)?JOIN\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern UPDATE_TABLE = Pattern.compile("\\bUPDATE\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern INSERT_TABLE = Pattern.compile("\\bINSERT\\s+INTO\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern DELETE_TABLE = Pattern.compile("\\bDELETE\\s+FROM\\s+", Pattern.CASE_INSENSITIVE);
    // A qualified identifier anchored at the start of a (whitespace-trimmed) reference candidate.
    private static final Pattern LEADING_IDENTIFIER = Pattern.compile("^" + QUALIFIED_IDENTIFIER);
    private static final Pattern INCLUDE = Pattern.compile("<include\\b([^>]*)/?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile("([A-Za-z_:][-A-Za-z0-9_:.]*)\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern DYNAMIC_XML = Pattern.compile(
            "<\\s*(if|choose|when|otherwise|foreach|trim|where|set)\\b", Pattern.CASE_INSENSITIVE);
    // A comma immediately separating a FROM table list (old-style comma-join). Conservative: a comma
    // that follows the FROM keyword and is not inside parentheses.
    private static final Pattern COMMA_JOIN = Pattern.compile("\\bFROM\\b[^;()]*,", Pattern.CASE_INSENSITIVE);
    private static final String QUALIFIER_SOURCE = "mybatis.sql";

    private MyBatisTableSalvage() {
    }

    static Result salvage(Artifact statement) {
        Object reason = statement.fields().get("unsupportedReason");
        if (reason != null) {
            String text = String.valueOf(reason);
            if (WHOLE_STATEMENT_BAIL_REASONS.contains(text)) {
                return new Result(List.of(), List.of(new Residue(text, null)));
            }
            // unsupported_statement_shape (C-1) is ignored — fall through to salvage.
        }

        String sql = stripSqlComments(sql(statement));

        // Include residue in the persisted sql (or a ${}-in-refid): all-or-nothing bail (M-3).
        String includeReason = includeResidueReason(sql);
        if (includeReason != null) {
            return new Result(List.of(), List.of(new Residue(includeReason, null)));
        }

        String scanSql = stripCteDefinitions(sql);
        boolean dynamicShaped = isDynamicShaped(statement, sql);

        String kind = statementKind(statement, scanSql);
        List<SalvagedRef> refs = new ArrayList<>();
        List<Residue> residues = new ArrayList<>();
        Set<String> seenRefKeys = new LinkedHashSet<>();
        Set<String> seenResidueTokens = new LinkedHashSet<>();

        switch (kind) {
            // M1: a <select> never writes a table. Scanning write anchors (UPDATE/INSERT INTO/
            // DELETE FROM) over a SELECT body mints phantoms on select-embedded DML keywords
            // (e.g. MERGE ... WHEN MATCHED THEN UPDATE SET ... mints SET). Reads-only here.
            case "select" -> scan(statement, scanSql, List.of(FROM_TABLE, JOIN_TABLE), "reads",
                    dynamicShaped, refs, residues, seenRefKeys, seenResidueTokens);
            case "update" -> scan(statement, scanSql, List.of(UPDATE_TABLE), "writes", dynamicShaped,
                    refs, residues, seenRefKeys, seenResidueTokens);
            case "insert" -> scan(statement, scanSql, List.of(INSERT_TABLE), "writes", dynamicShaped,
                    refs, residues, seenRefKeys, seenResidueTokens);
            case "delete" -> scan(statement, scanSql, List.of(DELETE_TABLE), "writes", dynamicShaped,
                    refs, residues, seenRefKeys, seenResidueTokens);
            default -> {
                scan(statement, scanSql, List.of(FROM_TABLE, JOIN_TABLE), "reads", dynamicShaped,
                        refs, residues, seenRefKeys, seenResidueTokens);
                scan(statement, scanSql, List.of(UPDATE_TABLE, INSERT_TABLE, DELETE_TABLE), "writes",
                        dynamicShaped, refs, residues, seenRefKeys, seenResidueTokens);
            }
        }
        return new Result(List.copyOf(refs), List.copyOf(residues));
    }

    private static void scan(Artifact statement, String sql, List<Pattern> anchors, String linkType,
            boolean dynamicShaped, List<SalvagedRef> refs, List<Residue> residues,
            Set<String> seenRefKeys, Set<String> seenResidueTokens) {
        for (Pattern anchor : anchors) {
            Matcher matcher = anchor.matcher(sql);
            while (matcher.find()) {
                int pos = matcher.end();
                processReference(statement, sql, pos, anchor, linkType, dynamicShaped, refs, residues,
                        seenRefKeys, seenResidueTokens);
            }
        }
    }

    private static void processReference(Artifact statement, String sql, int start, Pattern anchor,
            String linkType, boolean dynamicShaped, List<SalvagedRef> refs, List<Residue> residues,
            Set<String> seenRefKeys, Set<String> seenResidueTokens) {
        String rest = sql.substring(start);
        String trimmed = rest.stripLeading();
        // A parenthesized derived table is not a table reference (existing (?!\() guard).
        if (trimmed.startsWith("(")) {
            return;
        }
        // Table-position ${} macro -> unresolvable residue (D5/FR-003). Only when the macro is the
        // first non-space token after the anchor.
        if (trimmed.startsWith("${")) {
            String token = residueToken(trimmed);
            if (seenResidueTokens.add(token)) {
                residues.add(new Residue("dynamic_table_substitution", token));
            }
            return;
        }
        Matcher identifier = LEADING_IDENTIFIER.matcher(trimmed);
        if (!identifier.find()) {
            return;
        }
        // LATERAL/APPLY derived-table aliases are reduced-precision residue, not tables (M-2).
        if (isReservedTableKeyword(identifier.group(1))) {
            return;
        }
        // H1: only relevant in FROM/JOIN (read) position. In write anchors (INSERT INTO account
        // (cols), etc.) a following "(" is the column list, not a function call.
        if (anchor == FROM_TABLE || anchor == JOIN_TABLE) {
            // A table-valued / set-returning function call in FROM/JOIN position
            // (e.g. unnest(...), generate_series(...), schema.func(...)) is NOT a table -> skip.
            if (isFunctionCall(trimmed, identifier.end())) {
                return;
            }
            // A bare pseudo-table (e.g. FROM dual) names no real table -> skip.
            if (isPseudoTable(identifier)) {
                return;
            }
        }
        DatabaseTableIdentity identity = identity(identifier);
        String targetId = io.effective.retrieval.core.api.model.ArtifactIds.databaseTable(identity);
        String refKey = linkType + ":" + targetId;
        if (seenRefKeys.add(refKey)) {
            Confidence confidence = dynamicShaped ? Confidence.HEURISTIC : Confidence.INFERRED;
            refs.add(new SalvagedRef(identity, linkType, confidence, fragment(anchor, identifier)));
        }
        // For FROM/JOIN, also handle an old-style comma-listed table immediately after this one.
        if (anchor == FROM_TABLE || anchor == JOIN_TABLE) {
            scanCommaList(statement, trimmed.substring(identifier.end()), linkType, dynamicShaped, refs,
                    residues, seenRefKeys, seenResidueTokens);
        }
    }

    private static void scanCommaList(Artifact statement, String afterFirst, String linkType,
            boolean dynamicShaped, List<SalvagedRef> refs, List<Residue> residues, Set<String> seenRefKeys,
            Set<String> seenResidueTokens) {
        // afterFirst begins right after the first table token (possibly an alias then a comma).
        // Walk comma-separated entries until a clause keyword or end. Stop at JOIN/WHERE/etc.
        String remaining = afterFirst;
        while (true) {
            int comma = remaining.indexOf(',');
            if (comma < 0) {
                return;
            }
            String head = remaining.substring(0, comma);
            // A non-table clause before the comma (e.g. a column list) means this is not a FROM-list comma.
            if (head.matches("(?is).*\\b(WHERE|JOIN|ON|GROUP|ORDER|HAVING|UNION|SET|VALUES)\\b.*")
                    || head.contains("(")) {
                return;
            }
            String candidate = remaining.substring(comma + 1).stripLeading();
            if (candidate.startsWith("${")) {
                String token = residueToken(candidate);
                if (seenResidueTokens.add(token)) {
                    residues.add(new Residue("dynamic_table_substitution", token));
                }
            } else {
                Matcher identifier = LEADING_IDENTIFIER.matcher(candidate);
                if (identifier.find() && !isReservedTableKeyword(identifier.group(1))
                        && !isFunctionCall(candidate, identifier.end()) && !isPseudoTable(identifier)) {
                    DatabaseTableIdentity identity = identity(identifier);
                    String targetId =
                            io.effective.retrieval.core.api.model.ArtifactIds.databaseTable(identity);
                    String refKey = linkType + ":" + targetId;
                    if (seenRefKeys.add(refKey)) {
                        Confidence confidence = dynamicShaped ? Confidence.HEURISTIC : Confidence.INFERRED;
                        refs.add(new SalvagedRef(identity, linkType, confidence, identifier.group()));
                    }
                    remaining = candidate.substring(identifier.end());
                    continue;
                }
            }
            remaining = candidate;
        }
    }

    private static boolean isDynamicShaped(Artifact statement, String sql) {
        Object reason = statement.fields().get("unsupportedReason");
        if (reason != null && STAMP_DYNAMIC_XML.equals(String.valueOf(reason))) {
            return true;
        }
        if (DYNAMIC_XML.matcher(sql).find()) {
            return true;
        }
        return COMMA_JOIN.matcher(sql).find();
    }

    /** A leading {@code WITH … AS ( … )} CTE-definition block is stripped (balanced-paren) so the CTE
     * name is not in table position (M-2/FR-006b). Repeated for chained CTEs. */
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
            // Blank out the parenthesized CTE body so its inner FROM/tables are not scanned and the
            // CTE name (before AS) is followed by a blanked block + comma/SELECT.
            for (int i = open; i <= close; i++) {
                out.setCharAt(i, ' ');
            }
            as = asParen.matcher(out);
        }
        // Blank the CTE alias names: each "<name> <blank-as-paren>" and "WITH"/commas up to SELECT.
        // Simpler+safe: remove everything from the leading WITH up to the top-level SELECT that follows
        // the stripped CTE definitions.
        Matcher withMatcher = withStart.matcher(out);
        if (withMatcher.find()) {
            Pattern selectAfter = Pattern.compile("\\bSELECT\\b", Pattern.CASE_INSENSITIVE);
            Matcher select = selectAfter.matcher(out);
            if (select.find(withMatcher.end())) {
                for (int i = withMatcher.start(); i < select.start(); i++) {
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

    private static String includeResidueReason(String sql) {
        Matcher include = INCLUDE.matcher(sql);
        if (include.find()) {
            String refid = attribute(include.group(1), "refid");
            if (refid == null || refid.isBlank()) {
                return "missing_include";
            }
            if (refid.contains("${")) {
                return "dynamic_include";
            }
            if (refid.contains(".")) {
                return "cross_file_include";
            }
            return "missing_include";
        }
        return null;
    }

    private static String residueToken(String trimmedFromMacro) {
        // trimmedFromMacro starts with "${". Capture up to the next whitespace/punctuation boundary so
        // a repeated macro dedups but two distinct macros do not.
        int end = 0;
        while (end < trimmedFromMacro.length()) {
            char c = trimmedFromMacro.charAt(end);
            if (Character.isWhitespace(c) || c == ',' || c == ')' || c == ';') {
                break;
            }
            end++;
        }
        return trimmedFromMacro.substring(0, end);
    }

    private static boolean isReservedTableKeyword(String token) {
        String unquoted = token.replaceAll("^[\"`\\[]|[\"`\\]]$", "");
        return unquoted.equalsIgnoreCase("LATERAL") || unquoted.equalsIgnoreCase("APPLY");
    }

    /** H1: the matched identifier is immediately (modulo whitespace) followed by {@code (} -> a
     * table-valued / set-returning function call, not a table reference. */
    private static boolean isFunctionCall(String reference, int afterIdentifier) {
        int i = afterIdentifier;
        while (i < reference.length() && Character.isWhitespace(reference.charAt(i))) {
            i++;
        }
        return i < reference.length() && reference.charAt(i) == '(';
    }

    /** H1: a known parenless pseudo-table (e.g. {@code dual}) names no real table. Only an
     * unqualified, non-delimited identifier can be a pseudo-table. */
    private static boolean isPseudoTable(Matcher identifier) {
        if (identifier.group(2) != null) {
            return false;
        }
        return PSEUDO_TABLES.contains(identifier.group(1).toLowerCase());
    }

    private static DatabaseTableIdentity identity(Matcher matcher) {
        if (matcher.group(3) != null) {
            return DatabaseTableIdentity.qualified(matcher.group(1), matcher.group(2), matcher.group(3),
                    QUALIFIER_SOURCE);
        }
        if (matcher.group(2) != null) {
            return DatabaseTableIdentity.qualified(null, matcher.group(1), matcher.group(2), QUALIFIER_SOURCE);
        }
        // Route the single (unqualified) table component through qualified(...) so a delimited name
        // ("X" / `X` / [X]) is detected and encoded q: (matching the qualified path + the
        // MyBatisTableLinkExtractorIdentityContractTest quoted-id contract), NOT treated as a literal
        // unquoted token. qualified(null,null,table,...) yields the same @missing catalog/schema.
        return DatabaseTableIdentity.qualified(null, null, matcher.group(1), QUALIFIER_SOURCE);
    }

    private static String fragment(Pattern anchor, Matcher identifier) {
        String keyword;
        if (anchor == FROM_TABLE) {
            keyword = "FROM ";
        } else if (anchor == JOIN_TABLE) {
            keyword = "JOIN ";
        } else if (anchor == UPDATE_TABLE) {
            keyword = "UPDATE ";
        } else if (anchor == INSERT_TABLE) {
            keyword = "INSERT INTO ";
        } else {
            keyword = "DELETE FROM ";
        }
        return keyword + identifier.group();
    }

    static String statementKind(Artifact statement, String sql) {
        Object field = statement.fields().get("statementKind");
        if (field != null) {
            return String.valueOf(field);
        }
        String normalized = sql.stripLeading().toLowerCase();
        if (normalized.startsWith("select")) {
            return "select";
        }
        if (normalized.startsWith("insert")) {
            return "insert";
        }
        if (normalized.startsWith("update")) {
            return "update";
        }
        if (normalized.startsWith("delete")) {
            return "delete";
        }
        return "unknown";
    }

    static String sql(Artifact statement) {
        return String.valueOf(statement.fields().getOrDefault("sql", statement.searchableText()));
    }

    private static String attribute(String attributes, String name) {
        Matcher matcher = ATTRIBUTE.matcher(attributes);
        while (matcher.find()) {
            if (matcher.group(1).equals(name)) {
                return matcher.group(2);
            }
        }
        return null;
    }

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
                index++;
                while (index < sql.length()) {
                    if (sql.charAt(index) == '\'' && index + 1 < sql.length() && sql.charAt(index + 1) == '\'') {
                        index += 2;
                        continue;
                    }
                    if (sql.charAt(index) == '\'') {
                        break;
                    }
                    index++;
                }
            }
        }
        return stripped.toString();
    }
}
