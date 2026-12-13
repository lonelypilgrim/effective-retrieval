package io.effective.retrieval.cli.sexpr;

import java.util.ArrayList;
import java.util.List;

/**
 * Feature 184: recursive-descent parser for the FLAT frozen grammar
 * {@code form = "(" op [ target ] { keyvalue } ")"} (contract {@code sexpr-grammar.md}).
 *
 * <p>Structural errors only (op/key vocabulary + per-op rules are the {@link SExprValidator}'s job):
 * {@code empty_input}, {@code unbalanced_parens}, {@code nested_form}, {@code trailing_input},
 * {@code missing_value}. (The tokenizer raises {@code unterminated_string} / {@code bad_delimiter}.)
 */
public final class SExprParser {

    private SExprParser() {
    }

    /** Parses {@code input} into a {@link SExprForm}. Throws {@link SExprParseException} on failure. */
    public static SExprForm parse(String input) {
        if (input == null || input.isBlank()) {
            throw new SExprParseException(ErrorCode.EMPTY_INPUT, 1,
                    "provide an S-expression, e.g. `(find PatientService)`");
        }
        List<SExprToken> tokens = SExprTokenizer.tokenize(input);
        int endPos = input.length() + 1;
        int idx = 0;

        // Opening paren.
        SExprToken first = tokens.get(idx);
        if (first.type() != SExprToken.Type.LPAREN) {
            throw new SExprParseException(ErrorCode.UNBALANCED_PARENS, first.startCol(),
                    "wrap in `( … )`");
        }
        idx++;

        // Op token — an ATOM.
        SExprToken opTok = tokens.get(idx);
        if (opTok.type() == SExprToken.Type.EOF || opTok.type() == SExprToken.Type.RPAREN) {
            throw new SExprParseException(ErrorCode.UNBALANCED_PARENS, endPos,
                    "supply an operation, e.g. `(find PatientService)`");
        }
        if (opTok.type() == SExprToken.Type.LPAREN) {
            throw new SExprParseException(ErrorCode.NESTED_FORM, opTok.startCol(),
                    "the grammar is flat: `(op target :key value …)` — no nested forms");
        }
        if (opTok.type() == SExprToken.Type.KEY) {
            // An op must be a bare atom, not a :key. Treat a leading :key as a missing op / unbalanced form.
            throw new SExprParseException(ErrorCode.UNKNOWN_OP, opTok.startCol(),
                    "the first token must be an operation, e.g. `(find …)`");
        }
        String op = opTok.text();
        int opCol = opTok.startCol();
        idx++;

        // Optional target — the first non-key, non-paren token — then an optional second positional
        // (the `to` endpoint for trace/explain). At most two leading bare atoms/strings.
        String target = null;
        Integer targetCol = null;
        String secondTarget = null;
        Integer secondTargetCol = null;
        SExprToken peek = tokens.get(idx);
        if (peek.type() == SExprToken.Type.LPAREN) {
            throw new SExprParseException(ErrorCode.NESTED_FORM, peek.startCol(),
                    "the grammar is flat: `(op target :key value …)` — no nested forms");
        }
        if (peek.type() == SExprToken.Type.ATOM || peek.type() == SExprToken.Type.STRING) {
            target = peek.text();
            targetCol = peek.startCol();
            idx++;
            SExprToken peek2 = tokens.get(idx);
            if (peek2.type() == SExprToken.Type.ATOM || peek2.type() == SExprToken.Type.STRING) {
                secondTarget = peek2.text();
                secondTargetCol = peek2.startCol();
                idx++;
            }
        }

        // Key/value pairs.
        List<SExprForm.KeyValue> keyValues = new ArrayList<>();
        while (true) {
            SExprToken t = tokens.get(idx);
            if (t.type() == SExprToken.Type.RPAREN) {
                idx++;
                break;
            }
            if (t.type() == SExprToken.Type.EOF) {
                throw new SExprParseException(ErrorCode.UNBALANCED_PARENS, endPos, "add the missing `)`");
            }
            if (t.type() == SExprToken.Type.LPAREN) {
                throw new SExprParseException(ErrorCode.NESTED_FORM, t.startCol(),
                        "the grammar is flat: `(op target :key value …)` — no nested forms");
            }
            if (t.type() == SExprToken.Type.ATOM || t.type() == SExprToken.Type.STRING) {
                // A second bare value where a :key was expected — treat as trailing/structure error.
                throw new SExprParseException(ErrorCode.TRAILING_INPUT, t.startCol(),
                        "expected a `:key value` pair or `)`; found a bare value");
            }
            // t is a KEY.
            String key = t.text();
            int keyCol = t.startCol();
            SExprToken valueTok = tokens.get(idx + 1);
            if (valueTok.type() != SExprToken.Type.ATOM && valueTok.type() != SExprToken.Type.STRING) {
                int at = valueTok.type() == SExprToken.Type.EOF ? endPos : valueTok.startCol();
                throw new SExprParseException(ErrorCode.MISSING_VALUE, at, "supply a value after `:" + key + "`");
            }
            keyValues.add(new SExprForm.KeyValue(key, keyCol, valueTok.text(), valueTok.startCol()));
            idx += 2;
        }

        // Trailing tokens after the closing paren.
        SExprToken afterClose = tokens.get(idx);
        if (afterClose.type() != SExprToken.Type.EOF) {
            throw new SExprParseException(ErrorCode.TRAILING_INPUT, afterClose.startCol(),
                    "remove input after the closing `)`");
        }

        return new SExprForm(op, opCol, target, targetCol, secondTarget, secondTargetCol, keyValues);
    }
}
