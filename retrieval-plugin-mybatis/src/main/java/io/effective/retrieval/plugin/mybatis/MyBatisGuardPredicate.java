package io.effective.retrieval.plugin.mybatis;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Feature 458 (FR-003): a guard test in the simple OGNL subset, whose evaluations within one rendering agree: a
 * property path's truthiness ({@code p}, {@code !p}, {@code not p}) or its equality with one literal
 * ({@code p == L}, {@code p != L}, {@code eq}, {@code neq}, either operand order). Anything else is not simple.
 *
 * <p>{@code p == L} and {@code p != L} both go through {@code OgnlOps.equal}, so they are complements. {@code p} and
 * {@code !p} are not: MyBatis reads a top-level non-Boolean, non-Number value as {@code value != null}, while OGNL's
 * {@code !} reads a String with {@code Boolean.parseBoolean}, so {@code p = "N"} renders both arms. A negated
 * truthiness test therefore has a key of its own, and only repeats of the same spelling decide each other.
 */
final class MyBatisGuardPredicate {
    private static final Set<String> RESERVED = Set.of("and", "or", "not", "eq", "neq", "ne", "lt", "gt", "lte", "gte",
            "shl", "shr", "ushr", "band", "bor", "xor", "in", "instanceof", "new", "true", "false", "null");

    enum Kind { TRUTHY, EQUALS }

    /** A typed literal: {@code null}, {@code boolean}, {@code integer} (an unsigned decimal Long) or {@code string}. */
    record Literal(String type, Object value) {
    }

    record Key(String path, Kind kind, Literal literal) {
        String root() {
            int dot = path.indexOf('.');
            return dot < 0 ? path : path.substring(0, dot);
        }
    }

    record Predicate(String path, Kind kind, Literal literal, boolean negated) {
        Key key() {
            return new Key(path, kind, kind == Kind.TRUTHY ? new Literal("negated", negated) : literal);
        }

        String root() {
            return key().root();
        }

        /** This test's value when its key ({@code p == L}, or this truthiness test itself) has {@code keyValue}. */
        boolean outcome(boolean keyValue) {
            return kind == Kind.TRUTHY ? keyValue : keyValue != negated;
        }

        /** The key value recorded when this test came out {@code matched}; the inverse of {@link #outcome}. */
        boolean keyValue(boolean matched) {
            return kind == Kind.TRUTHY ? matched : matched != negated;
        }
    }

    private record Token(char kind, String text, Literal literal) {
        // kind: 'p' path, 'l' literal, '=' equals, '!' not-equals, 'n' negation
    }

    private MyBatisGuardPredicate() {
    }

    static Predicate parse(String test) {
        List<Token> tokens = tokens(test);
        if (tokens == null) {
            return null;
        }
        if (tokens.size() == 1 && tokens.getFirst().kind() == 'p') {
            return new Predicate(tokens.getFirst().text(), Kind.TRUTHY, null, false);
        }
        if (tokens.size() == 2 && tokens.get(0).kind() == 'n' && tokens.get(1).kind() == 'p') {
            return new Predicate(tokens.get(1).text(), Kind.TRUTHY, null, true);
        }
        if (tokens.size() != 3 || tokens.get(1).kind() != '=' && tokens.get(1).kind() != '!') {
            return null;
        }
        Token left = tokens.get(0);
        Token right = tokens.get(2);
        Token path = left.kind() == 'p' ? left : right;
        Token literal = left.kind() == 'p' ? right : left;
        if (path.kind() != 'p' || literal.kind() != 'l') {
            return null;
        }
        return new Predicate(path.text(), Kind.EQUALS, literal.literal(), tokens.get(1).kind() == '!');
    }

    private static List<Token> tokens(String test) {
        if (test == null) {
            return null;
        }
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        while (i < test.length()) {
            char ch = test.charAt(i);
            if (Character.isWhitespace(ch)) {
                i++;
            } else if (ch == '=' || ch == '!') {
                boolean pair = i + 1 < test.length() && test.charAt(i + 1) == '=';
                if (ch == '=' && !pair) {
                    return null;
                }
                tokens.add(new Token(pair ? (ch == '=' ? '=' : '!') : 'n', null, null));
                i += pair ? 2 : 1;
            } else if (ch == '\'' || ch == '"') {
                int end = test.indexOf(ch, i + 1);
                if (end < 0) {
                    return null;
                }
                String text = test.substring(i + 1, end);
                // A one-character single-quoted literal is an OGNL char; an escape or an empty string is not simple.
                if (text.isEmpty() || text.indexOf('\\') >= 0 || ch == '\'' && text.length() == 1) {
                    return null;
                }
                tokens.add(new Token('l', null, new Literal("string", text)));
                i = end + 1;
            } else if (Character.isJavaIdentifierPart(ch) || ch == '.') {
                int end = i;
                while (end < test.length() && (Character.isJavaIdentifierPart(test.charAt(end))
                        || test.charAt(end) == '.')) {
                    end++;
                }
                Token word = word(test.substring(i, end));
                if (word == null) {
                    return null;
                }
                tokens.add(word);
                i = end;
            } else {
                return null;
            }
        }
        return tokens.isEmpty() || tokens.size() > 3 ? null : tokens;
    }

    private static Token word(String word) {
        switch (word) {
            case "null" -> {
                return new Token('l', null, new Literal("null", null));
            }
            case "true", "false" -> {
                return new Token('l', null, new Literal("boolean", Boolean.parseBoolean(word)));
            }
            case "eq" -> {
                return new Token('=', null, null);
            }
            case "neq" -> {
                return new Token('!', null, null);
            }
            case "not" -> {
                return new Token('n', null, null);
            }
            default -> {
            }
        }
        if (Character.isDigit(word.charAt(0))) {
            if (!word.chars().allMatch(Character::isDigit) || word.length() > 1 && word.charAt(0) == '0') {
                return null;
            }
            try {
                return new Token('l', null, new Literal("integer", Long.parseLong(word)));
            } catch (NumberFormatException overflow) {
                return null;
            }
        }
        for (String segment : word.split("\\.", -1)) {
            if (segment.isEmpty() || !Character.isJavaIdentifierStart(segment.charAt(0))
                    || !segment.chars().allMatch(Character::isJavaIdentifierPart) || RESERVED.contains(segment)) {
                return null;
            }
        }
        return new Token('p', word, null);
    }
}
