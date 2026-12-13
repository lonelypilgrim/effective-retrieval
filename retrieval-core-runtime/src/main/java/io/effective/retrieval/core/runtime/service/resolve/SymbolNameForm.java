package io.effective.retrieval.core.runtime.service.resolve;

import java.util.ArrayList;
import java.util.List;

/**
 * Feature 292 (FR-002) — pure, plugin-agnostic name-form classifier. Produces one or more interpretations
 * (unioned downstream on ambiguity).
 */
public final class SymbolNameForm {

    public enum FormKind {
        TYPE, MEMBER
    }

    /**
     * @param signature feature 456: the {@code name(params)} member part of a {@code #} signature form, or null
     *                  for every other form
     */
    public record Interpretation(
            FormKind formKind,
            String simpleName,
            String qualifiedName,
            String typePart,
            String signature
    ) {
        public Interpretation(FormKind formKind, String simpleName, String qualifiedName, String typePart) {
            this(formKind, simpleName, qualifiedName, typePart, null);
        }
    }

    private SymbolNameForm() {
    }

    /**
     * Feature 456 (FR-005): the bare name of a {@code name(params)} member part, or null when it is not a
     * signature form. A signature form has exactly one {@code (} after a non-empty name and exactly one
     * {@code )}, as its last character. Anything else keeps the literal pre-456 reading. Public since feature 496:
     * check_facts' candidate rule reads a member qualified name's segment through this same rule.
     */
    public static String signatureName(String memberPart) {
        int open = memberPart.indexOf('(');
        if (open <= 0 || memberPart.indexOf('(', open + 1) >= 0
                || memberPart.indexOf(')') != memberPart.length() - 1) {
            return null;
        }
        String bare = memberPart.substring(0, open).trim();
        return bare.isEmpty() ? null : bare;
    }

    /**
     * Feature 456 (FR-005): true when {@code qualifiedName}, with all whitespace removed, ends with {@code #}
     * plus {@code signature} with all whitespace removed. This is the one signature rule; resolve_symbol and
     * check_facts both apply it, so a signature form never falls back to a name-only match on either surface.
     * The comparison is case-sensitive on purpose: Java parameter types are, and the stored spelling is the
     * contract. This was already true of both surfaces before 456, so it is not an oversight to "fix".
     */
    public static boolean signatureMatches(String qualifiedName, String signature) {
        return qualifiedName != null && stripWhitespace(qualifiedName).endsWith("#" + stripWhitespace(signature));
    }

    /**
     * Feature 514 (FR-001, FR-002): true when the stored qualified name {@code stored} is the written dotted type
     * name {@code written}, or ends with it on a segment boundary ({@code "." + written}), both lowercased in the
     * root locale. Equality is what an FQN means; the suffix is how an agent writes a partly qualified name
     * ({@code billing.InvoiceService}) or a nested type ({@code Outer.Inner}, stored as
     * {@code com.acme.x.Outer.Inner}) under 292 FR-002. Case-insensitive because the Lucene
     * {@code QUALIFIED_NAME_NORMALIZED} clause resolve_symbol retrieves with already is, so no qualified-name
     * match that competed before 514 is lost. False when either side is null or blank. No trimming: both callers
     * pass a name that is already trimmed or must be compared as written (check_facts).
     *
     * <p>resolve_symbol's TYPE branch and check_facts' nested-type path both call this, so the two surfaces cannot
     * disagree on what a dotted type name names.
     */
    public static boolean qualifiedNameMatches(String stored, String written) {
        if (stored == null || stored.isBlank() || written == null || written.isBlank()) {
            return false;
        }
        String s = stored.toLowerCase(java.util.Locale.ROOT);
        String w = written.toLowerCase(java.util.Locale.ROOT);
        return s.equals(w) || s.endsWith("." + w);
    }

    static String stripWhitespace(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (!Character.isWhitespace(ch)) {
                out.append(ch);
            }
        }
        return out.toString();
    }

    public static List<Interpretation> classify(String rawName) {
        if (rawName == null) {
            return List.of();
        }
        String name = rawName.trim();
        if (name.isEmpty()) {
            return List.of();
        }

        int hash = name.indexOf('#');
        if (hash >= 0) {
            String typePart = name.substring(0, hash).trim();
            String memberPart = name.substring(hash + 1).trim();
            if (memberPart.isEmpty()) {
                return List.of();
            }
            String type = typePart.isEmpty() ? null : typePart;
            String signatureName = signatureName(memberPart);
            if (signatureName != null) {
                return List.of(new Interpretation(FormKind.MEMBER, signatureName, null, type, memberPart));
            }
            return List.of(new Interpretation(FormKind.MEMBER, memberPart, null, type));
        }

        int lastDot = name.lastIndexOf('.');
        if (lastDot >= 0) {
            String head = name.substring(0, lastDot);
            String tail = name.substring(lastDot + 1);
            if (tail.isEmpty()) {
                return List.of();
            }
            boolean tailCapitalized = startsWithUppercase(tail);
            boolean tailLower = startsWithLowercase(tail);
            if (tailCapitalized && !tailLower) {
                // FR-002(b): capitalized tail → type FQN (simple tail + full dotted qualifiedName).
                List<Interpretation> out = new ArrayList<>(2);
                out.add(new Interpretation(FormKind.TYPE, tail, name, null));
                if (isGenuinelyAmbiguousDotted(name, head, tail)) {
                    out.add(new Interpretation(FormKind.MEMBER, tail, null, head));
                }
                return List.copyOf(out);
            }
            if (tailLower) {
                // FR-002(c): lowercase tail → member (typePart = all but tail).
                return List.of(new Interpretation(FormKind.MEMBER, tail, null, head));
            }
            // Mixed-case tail: treat as ambiguous — try TYPE and MEMBER.
            return List.of(
                    new Interpretation(FormKind.TYPE, tail, name, null),
                    new Interpretation(FormKind.MEMBER, tail, null, head));
        }

        // Undotted.
        if (startsWithUppercase(name)) {
            List<Interpretation> out = new ArrayList<>(2);
            out.add(new Interpretation(FormKind.TYPE, name, null, null));
            if (isConstantCase(name)) {
                out.add(new Interpretation(FormKind.MEMBER, name, null, null));
            }
            return List.copyOf(out);
        }
        // FR-002(e): lowercase bare member.
        List<Interpretation> out = new ArrayList<>(2);
        out.add(new Interpretation(FormKind.MEMBER, name, null, null));
        if (isConstantCase(name)) {
            out.add(new Interpretation(FormKind.TYPE, name, null, null));
        }
        return List.copyOf(out);
    }

    private static boolean isGenuinelyAmbiguousDotted(String full, String head, String tail) {
        // CONSTANT_CASE dotted tokens (e.g. COM.EXAMPLE.FOO) may be type FQN or Outer.Inner member ref.
        return isConstantCase(full) || (isConstantCase(tail) && head.contains("."));
    }

    static boolean isConstantCase(String token) {
        if (token == null || token.isEmpty() || !token.contains("_")) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '.' || c == '_') {
                continue;
            }
            if (!Character.isUpperCase(c) && !Character.isDigit(c)) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWithUppercase(String s) {
        return !s.isEmpty() && Character.isUpperCase(s.charAt(0));
    }

    private static boolean startsWithLowercase(String s) {
        return !s.isEmpty() && Character.isLowerCase(s.charAt(0));
    }
}
