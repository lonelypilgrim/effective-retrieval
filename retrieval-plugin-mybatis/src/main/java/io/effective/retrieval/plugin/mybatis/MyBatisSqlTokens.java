package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Source token spans for preflight, name validation and guarded recovery. */
final class MyBatisSqlTokens {
    static final String HOLE = "__ER_MYBATIS_HOLE__";
    private static final int MAX_SQL_BYTES = 64 * 1024;
    private static final int MAX_TOKENS = 4_096;
    private static final int MAX_NESTING = 32;
    private static final int MAX_QUERY_DEPTH = 4;
    private static final int MAX_QUERY_BLOCKS = 24;
    private static final int MAX_JOINS = 32;
    private static final int MAX_SET_OPERATORS = 16;
    private static final Pattern HOLE_TOKEN = Pattern.compile(HOLE, Pattern.CASE_INSENSITIVE);
    private static final Pattern SIMPLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> SET_OPERATORS = Set.of("UNION", "INTERSECT", "EXCEPT", "MINUS");
    private static final Set<String> FROM_END = Set.of("WHERE", "GROUP", "ORDER", "HAVING", "QUALIFY",
            "LIMIT", "OFFSET", "FETCH", "WINDOW", "SET", "RETURNING", "FOR");

    private MyBatisSqlTokens() {
    }

    static Scan scan(String sql) {
        if (sql.length() > MAX_SQL_BYTES || sql.getBytes(StandardCharsets.UTF_8).length > MAX_SQL_BYTES) {
            return new Scan(List.of(), "primary_limit", false, sql.length(), false);
        }
        var holes = HOLE_TOKEN.matcher(sql);
        int hole = holes.find() ? holes.start() : sql.length();
        int macro = sql.indexOf("${");
        int firstHole = Math.min(hole, macro < 0 ? sql.length() : macro);
        // A leading CTE or a DML statement also consumes the outer query scope.
        int[] queryDepths = new int[MAX_QUERY_DEPTH + 1];
        boolean[] queryAtDepth = new boolean[MAX_NESTING + 1];
        boolean[] relationList = new boolean[MAX_NESTING + 1];
        int queryDepth = 1;
        int depth = 0;
        int caseDepth = 0;
        int queries = 0;
        int joins = 0;
        int setOperations = 0;
        boolean limit = false;
        boolean truncated = false;
        boolean terminated = false;
        List<Lexeme> tokens = new ArrayList<>();
        for (int i = 0; i < sql.length();) {
            char ch = sql.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
                continue;
            }
            if (sql.startsWith("--", i)) {
                i += 2;
                while (i < sql.length() && sql.charAt(i) != '\r' && sql.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (sql.startsWith("/*", i)) {
                int close = sql.indexOf("*/", i + 2);
                int nested = sql.indexOf("/*", i + 2);
                if (close < 0 || (nested >= 0 && nested < close) || sql.startsWith("/*!", i)
                        || sql.regionMatches(true, i, "/*M!", 0, 4)) {
                    return unsafe(firstHole);
                }
                i = close + 2;
                continue;
            }
            if (terminated) {
                return unsafe(firstHole);
            }
            int end = i + 1;
            Kind kind = Kind.SYMBOL;
            if (ch == '\'' || ch == '"' || ch == '`' || ch == '[') {
                end = quotedEnd(sql, i, ch == '[' ? ']' : ch);
                kind = ch == '\'' ? Kind.LITERAL : Kind.DELIMITED;
            } else if (sql.regionMatches(true, i, "q'", 0, 2)
                    || sql.regionMatches(true, i, "nq'", 0, 3)) {
                end = oracleLiteralEnd(sql, i + (ch == 'n' || ch == 'N' ? 1 : 0));
                kind = Kind.LITERAL;
            } else if (ch == '$') {
                int delimiterEnd = dollarDelimiterEnd(sql, i);
                if (delimiterEnd > i) {
                    int close = sql.indexOf(sql.substring(i, delimiterEnd), delimiterEnd);
                    end = close < 0 ? -1 : close + delimiterEnd - i;
                    kind = Kind.LITERAL;
                }
            } else if (Character.isLetterOrDigit(ch) || ch == '_') {
                while (end < sql.length() && isWordPart(sql.charAt(end))) {
                    end++;
                }
                kind = Kind.WORD;
            } else if (ch == '#' || ch == '\0') {
                // '#' can start a comment in a dialect the neutral lexer cannot identify.
                return unsafe(firstHole);
            }
            if (end < 0) {
                return unsafe(firstHole);
            }
            String image = sql.substring(i, end);
            String keyword = kind == Kind.WORD ? image.toUpperCase(Locale.ROOT) : image;
            if (kind == Kind.SYMBOL && ch == ')') {
                depth--;
                while (queryDepth > 1 && queryDepths[queryDepth - 1] > depth) {
                    queryDepth--;
                }
            }
            if (tokens.size() <= MAX_TOKENS) {
                tokens.add(new Lexeme(image, keyword, kind, i, end, depth));
            } else {
                truncated = true;
            }
            if (kind == Kind.SYMBOL && ch == '(') {
                depth++;
                if (depth <= MAX_NESTING) {
                    queryAtDepth[depth] = false;
                    relationList[depth] = false;
                }
            } else if (kind == Kind.SYMBOL && ch == ',' && depth >= 0 && depth <= MAX_NESTING
                    && relationList[depth]) {
                joins++;
            }
            if (kind == Kind.SYMBOL && ch == ';') {
                if (depth != 0) {
                    return unsafe(firstHole);
                }
                terminated = true;
            }
            if (kind == Kind.WORD) {
                if (depth >= 0 && depth <= MAX_NESTING) {
                    if (keyword.equals("SELECT") || keyword.equals("UPDATE") || keyword.equals("DELETE")) {
                        queryAtDepth[depth] = true;
                        relationList[depth] = keyword.equals("UPDATE");
                    } else if (queryAtDepth[depth] && keyword.equals("FROM")) {
                        relationList[depth] = true;
                    } else if (FROM_END.contains(keyword) || SET_OPERATORS.contains(keyword)) {
                        relationList[depth] = false;
                    }
                }
                switch (keyword) {
                    case "JOIN", "APPLY" -> joins++;
                    case "CASE" -> caseDepth++;
                    case "END" -> caseDepth = Math.max(0, caseDepth - 1);
                    case "SELECT" -> {
                        queries++;
                        if (depth > queryDepths[queryDepth - 1]) {
                            if (queryDepth <= MAX_QUERY_DEPTH) {
                                queryDepths[queryDepth++] = depth;
                            }
                        }
                    }
                    default -> {
                        if (SET_OPERATORS.contains(keyword)) {
                            setOperations++;
                        }
                    }
                }
            }
            limit |= tokens.size() > MAX_TOKENS || depth > MAX_NESTING || caseDepth > MAX_NESTING
                    || queryDepth > MAX_QUERY_DEPTH || queries > MAX_QUERY_BLOCKS || joins > MAX_JOINS
                    || setOperations > MAX_SET_OPERATORS;
            if (depth < 0) {
                return unsafe(firstHole);
            }
            i = end;
        }
        if (tokens.isEmpty() || depth != 0) {
            return unsafe(firstHole);
        }
        return new Scan(List.copyOf(tokens), limit ? "primary_limit" : null, true, firstHole, truncated);
    }

    private static Scan unsafe(int firstHole) {
        return new Scan(List.of(), "unsupported_sql", false, firstHole, false);
    }

    private static boolean isWordPart(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$';
    }

    private static int quotedEnd(String sql, int open, char quote) {
        for (int i = open + 1; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (ch == '\\' && i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                return -1;
            }
            if (ch == quote) {
                if (i + 1 == sql.length() || sql.charAt(i + 1) != quote) {
                    return i + 1;
                }
                i++;
            }
        }
        return -1;
    }

    private static int oracleLiteralEnd(String sql, int start) {
        if (start + 2 >= sql.length()) {
            return -1;
        }
        char open = sql.charAt(start + 2);
        char close = switch (open) {
            case '[' -> ']';
            case '{' -> '}';
            case '(' -> ')';
            case '<' -> '>';
            default -> open;
        };
        int end = sql.indexOf(String.valueOf(close) + '\'', start + 3);
        return end < 0 ? -1 : end + 2;
    }

    private static int dollarDelimiterEnd(String sql, int start) {
        int end = start + 1;
        if (end < sql.length() && sql.charAt(end) != '$'
                && !Character.isLetter(sql.charAt(end)) && sql.charAt(end) != '_') {
            return -1;
        }
        while (end < sql.length() && sql.charAt(end) != '$' && isWordPart(sql.charAt(end))) {
            end++;
        }
        return end < sql.length() && sql.charAt(end) == '$' ? end + 1 : -1;
    }

    enum Kind { WORD, DELIMITED, LITERAL, SYMBOL }

    record Lexeme(String image, String keyword, Kind kind, int start, int end, int depth) {
        boolean is(String wordOrSymbol) {
            return (kind == Kind.WORD || kind == Kind.SYMBOL) && keyword.equals(wordOrSymbol);
        }

        boolean isName() {
            if (kind == Kind.WORD) {
                return SIMPLE_NAME.matcher(image).matches();
            }
            if (kind == Kind.DELIMITED && image.length() > 2) {
                String name = image.substring(1, image.length() - 1);
                return !name.isBlank() && name.indexOf(image.charAt(image.length() - 1)) < 0;
            }
            return false;
        }
    }

    record Name(List<String> parts, int start, int end, int next) {
        DatabaseTableIdentity identity() {
            int size = parts.size();
            return DatabaseTableIdentity.qualified(size == 3 ? parts.get(0) : null,
                    size >= 2 ? parts.get(size - 2) : null, parts.getLast(), "mybatis.sql");
        }
    }

    record Scan(List<Lexeme> tokens, String reason, boolean recoverable, int firstHole, boolean truncated) {
        boolean atEnd(int index) {
            return index == tokens.size() && !truncated;
        }

        int tokenAt(int offset) {
            int low = 0;
            int high = tokens.size() - 1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                int start = tokens.get(mid).start();
                if (start == offset) {
                    return mid;
                }
                if (start < offset) {
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            return -1;
        }

        Name nameAt(int index) {
            if (index < 0 || index >= tokens.size() || !tokens.get(index).isName()) {
                return null;
            }
            Lexeme first = tokens.get(index);
            Lexeme last = first;
            List<String> parts = new ArrayList<>(3);
            parts.add(first.image());
            int next = index + 1;
            while (next < tokens.size() && tokens.get(next).is(".")) {
                next++;
                if (parts.size() == 3 || next == tokens.size() || !tokens.get(next).isName()) {
                    return null;
                }
                last = tokens.get(next++);
                parts.add(last.image());
            }
            if (next < tokens.size()) {
                Lexeme tail = tokens.get(next);
                if (tail.is(":") || tail.is("@") || tail.is("$") || tail.is(".")
                        || (tail.start() == last.end()
                            && (tail.kind() != Kind.SYMBOL
                                || !(tail.is("(") || tail.is(")") || tail.is(",") || tail.is(";")
                                    || tail.is("="))))) {
                    return null;
                }
            } else if (truncated) {
                // A following qualifier or function delimiter may sit past the retained prefix.
                return null;
            }
            return new Name(List.copyOf(parts), first.start(), last.end(), next);
        }

        boolean sourceBacked(Name name, int sqlLength) {
            if (firstHole == sqlLength) {
                return true;
            }
            // A following raw fragment may append a qualifier or turn a relation into a call.
            return name.end() <= firstHole && name.next() < tokens.size()
                    && tokens.get(name.next()).start() < firstHole;
        }
    }
}
