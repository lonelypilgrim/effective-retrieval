package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.ResolvedSubject;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 483 (FR-001, FR-002): the subjects {@link SubjectAnchorPromotion} may anchor on. A resolved
 * subject is a <em>named type subject</em> when its kind is one of {@link SubjectMemberSeedExpander#TYPE_KINDS}
 * and its stored simple {@code name} occurs in the executed query as a whole identifier, with exact case.
 *
 * <p>Whole means the code point before the occurrence and the one after it, where present, are not
 * identifier characters: a Unicode letter, a Unicode digit, or {@code _}. So {@code TokenType} does not
 * name {@code Token}, and {@code Token$Type}, {@code CSVParser#parse} and {@code (CSVParser)} do. A scan,
 * not a regex: the name is data, and the boundary rule is stated once, here.
 *
 * <p>Nothing else is consulted: not the file path, not the qualified name, not the token the resolver
 * matched. The resolver itself is untouched (FR-008), so {@code subjectSeed} sees every subject it saw.
 */
final class NamedSubjects {

    private NamedSubjects() {
    }

    /** FR-001: the kind is a type kind, the set member seeding uses (reused, not copied). */
    static boolean isTypeSubject(ResolvedSubject subject) {
        return subject != null && SubjectMemberSeedExpander.TYPE_KINDS.contains(subject.kind());
    }

    /** FR-001 and FR-002 together. */
    static boolean isNamedTypeSubject(ResolvedSubject subject, String executedQuery) {
        return isTypeSubject(subject) && namedIn(subject.name(), executedQuery);
    }

    /** The named type subjects among {@code subjects}, in the resolver's order. */
    static List<ResolvedSubject> named(List<ResolvedSubject> subjects, String executedQuery) {
        List<ResolvedSubject> named = new ArrayList<>();
        for (ResolvedSubject subject : subjects) {
            if (isNamedTypeSubject(subject, executedQuery)) {
                named.add(subject);
            }
        }
        return named;
    }

    /** FR-002: {@code name} occurs in {@code query} as a whole identifier, compared code point for code point. */
    static boolean namedIn(String name, String query) {
        if (name == null || name.isBlank() || query == null || query.isEmpty()) {
            return false;
        }
        for (int start = query.indexOf(name); start >= 0; start = query.indexOf(name, start + 1)) {
            int end = start + name.length();
            boolean wholeBefore = start == 0 || !isIdentifierCodePoint(query.codePointBefore(start));
            boolean wholeAfter = end == query.length() || !isIdentifierCodePoint(query.codePointAt(end));
            if (wholeBefore && wholeAfter) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIdentifierCodePoint(int codePoint) {
        return Character.isLetter(codePoint) || Character.isDigit(codePoint) || codePoint == '_';
    }
}
