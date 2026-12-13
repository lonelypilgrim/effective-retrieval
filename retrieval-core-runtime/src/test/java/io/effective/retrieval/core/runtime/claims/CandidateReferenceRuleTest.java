package io.effective.retrieval.core.runtime.claims;

import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.artifact;
import static io.effective.retrieval.core.runtime.claims.ClaimFixtures.graph;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.runtime.service.resolve.SymbolNameForm;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Feature 496 (T014, TQ-003): {@link ClaimCandidates} agrees with a reference implementation of the FR-008 rule
 * written here from the spec, by brute force over every artifact, with its own distance DP. The only production code
 * the reference shares is {@link SymbolNameForm}, which the spec names as the parser of written references.
 */
class CandidateReferenceRuleTest {

    private static final String[] KINDS = {"java.class", "java.method", "db.table", "java.field"};

    @Test
    void fiveHundredSeededReferencesMatchTheReferenceRuleExactly() {
        Random random = new Random(496);
        List<Artifact> artifacts = corpus(random);
        GraphSnapshot snapshot = graph(artifacts, List.of());
        ClaimCandidates production = new ClaimCandidates(snapshot);
        int nonEmpty = 0;
        int ruleOne = 0;
        for (int i = 0; i < 500; i++) {
            ClaimReference ref = reference(random, artifacts);
            List<ClaimCandidate> expected = reference(artifacts, ref);
            List<ClaimCandidate> actual = production.forRef(ref);
            assertThat(actual).as("ref %s", ref).containsExactlyElementsOf(expected);
            nonEmpty += expected.isEmpty() ? 0 : 1;
            ruleOne += ownerHasMembers(artifacts, ref) ? 1 : 0;
        }
        // The comparison is only as strong as the references: most must produce candidates, and both rules must run.
        assertThat(nonEmpty).as("references with candidates").isGreaterThan(300);
        assertThat(ruleOne).as("references on rule 1").isBetween(100, 400);
    }

    // ===== the reference rule, from spec FR-006/FR-008 =====

    private static List<ClaimCandidate> reference(List<Artifact> artifacts, ClaimReference ref) {
        List<SymbolNameForm.Interpretation> forms = SymbolNameForm.classify(ref.ref());
        if (forms.isEmpty()) {
            return List.of();
        }
        String written = forms.getFirst().simpleName().toLowerCase(Locale.ROOT);
        String ownerText = null;
        String qualifier = null;
        for (SymbolNameForm.Interpretation f : forms) {
            if (f.formKind() == SymbolNameForm.FormKind.MEMBER && f.typePart() != null) {
                if (qualifier == null) {
                    qualifier = f.typePart();
                }
                if (ownerText == null && hasMembers(artifacts, f.typePart())) {
                    ownerText = f.typePart();
                    written = f.simpleName().toLowerCase(Locale.ROOT);
                }
            }
        }
        if (qualifier == null && ref.ref().contains(".") && !ref.ref().contains("#")) {
            qualifier = ref.ref().trim().substring(0, ref.ref().trim().lastIndexOf('.'));
        }
        record Scored(Artifact a, int d, int q, int k) {
        }
        List<Scored> pool = new ArrayList<>();
        for (Artifact a : artifacts) {
            if (a.name() == null || a.name().isBlank()) {
                continue;
            }
            if (ownerText != null && !declaredOn(a, ownerText)) {
                continue;
            }
            int d = dp(a.name().toLowerCase(Locale.ROOT), written);
            if (ownerText != null) {
                // FR-008 rule 1: a member is also scored by its qualified-name member segment (a constructor's
                // `<init>`, whose name is its class's), for a signature-form qualified name only.
                // Only a signature form `O#name(params)`, ending at its single `)`, lends the segment.
                String member = a.qualifiedName().substring(a.qualifiedName().indexOf('#') + 1).trim();
                if (member.matches("[^()]*[^()\\s][^()]*\\([^()]*\\)")) { // a non-blank name, one ( and a final )
                    d = Math.min(d, dp(member.substring(0, member.indexOf('(')).trim().toLowerCase(Locale.ROOT), written));
                }
            }
            if (d > 2) {
                continue;
            }
            int q = qualifier != null && qualifierMatches(artifactQualifier(a.qualifiedName()), qualifier) ? 0 : 1;
            int k = ref.kind() != null && ref.kind().equals(a.kind()) ? 0 : 1;
            pool.add(new Scored(a, d, q, k));
        }
        pool.sort(Comparator.comparingInt(Scored::d).thenComparingInt(Scored::q).thenComparingInt(Scored::k)
                .thenComparing(s -> s.a().name().toLowerCase(Locale.ROOT)).thenComparing(s -> s.a().id()));
        return pool.stream().limit(3)
                .map(s -> new ClaimCandidate(s.a().id(), s.a().qualifiedName(), s.a().kind(), s.d())).toList();
    }

    private static boolean ownerHasMembers(List<Artifact> artifacts, ClaimReference ref) {
        for (SymbolNameForm.Interpretation f : SymbolNameForm.classify(ref.ref())) {
            if (f.formKind() == SymbolNameForm.FormKind.MEMBER && f.typePart() != null && hasMembers(artifacts, f.typePart())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMembers(List<Artifact> artifacts, String ownerText) {
        return artifacts.stream().anyMatch(a -> declaredOn(a, ownerText));
    }

    private static boolean declaredOn(Artifact a, String ownerText) {
        String qn = a.qualifiedName();
        if (qn == null || !qn.contains("#")) {
            return false;
        }
        String owner = qn.substring(0, qn.indexOf('#')).toLowerCase(Locale.ROOT);
        String t = ownerText.toLowerCase(Locale.ROOT);
        return owner.equals(t) || owner.endsWith("." + t);
    }

    private static String artifactQualifier(String qn) {
        if (qn == null) {
            return null;
        }
        if (qn.contains("#")) {
            return qn.substring(0, qn.indexOf('#'));
        }
        return qn.contains(".") ? qn.substring(0, qn.lastIndexOf('.')) : null;
    }

    private static boolean qualifierMatches(String artifactQualifier, String written) {
        if (artifactQualifier == null) {
            return false;
        }
        String a = artifactQualifier.toLowerCase(Locale.ROOT);
        String w = written.toLowerCase(Locale.ROOT);
        return a.equals(w) || a.endsWith("." + w);
    }

    /** Optimal string alignment, written out independently of production. */
    private static int dp(String s, String t) {
        int[][] m = new int[s.length() + 1][t.length() + 1];
        for (int i = 0; i <= s.length(); i++) {
            for (int j = 0; j <= t.length(); j++) {
                if (i == 0 || j == 0) {
                    m[i][j] = i + j;
                    continue;
                }
                int sub = m[i - 1][j - 1] + (s.charAt(i - 1) == t.charAt(j - 1) ? 0 : 1);
                int v = Math.min(sub, Math.min(m[i - 1][j], m[i][j - 1]) + 1);
                if (i >= 2 && j >= 2 && s.charAt(i - 1) == t.charAt(j - 2) && s.charAt(i - 2) == t.charAt(j - 1)) {
                    v = Math.min(v, m[i - 2][j - 2] + 1);
                }
                m[i][j] = v;
            }
        }
        return m[s.length()][t.length()];
    }

    // ===== the seeded corpus and references =====

    private static List<Artifact> corpus(Random random) {
        List<Artifact> out = new ArrayList<>();
        String[] stems = {"save", "load", "find", "patient", "visit", "order", "user", "role"};
        for (int t = 0; t < 30; t++) {
            String pkg = "p" + random.nextInt(4) + ".s" + random.nextInt(3);
            String type = capital(stems[random.nextInt(stems.length)]) + capital(stems[random.nextInt(stems.length)]);
            String typeQn = pkg + "." + type;
            out.add(artifact("java.class:" + typeQn + ":" + t, "java.class", type, typeQn));
            int members = random.nextInt(9);
            for (int m = 0; m < members; m++) {
                String name = stems[random.nextInt(stems.length)] + capital(stems[random.nextInt(stems.length)]);
                String sig = name + "(" + capital(stems[random.nextInt(stems.length)]) + ")";
                out.add(artifact("java.method:" + typeQn + "#" + sig + ":" + t + "." + m, "java.method", name,
                        typeQn + "#" + sig));
            }
            if (t % 3 == 0) {
                // java-source's constructor shape: named after the class, spelled `<init>` in the qualified name.
                for (String params : new String[] {"()", "(" + type + ")"}) {
                    out.add(artifact("java.constructor:" + typeQn + "#<init>" + params + ":" + t, "java.constructor",
                            type, typeQn + "#<init>" + params));
                }
                // Non-signature members (diff r2 I-3): a field, and a rule row embedding a member's text, which owns
                // the member by the `#` rule but must be scored by its name alone.
                String field = stems[t % stems.length] + "Id";
                out.add(artifact("java.field:" + typeQn + "#" + field + ":" + t, "java.field", field, typeQn + "#" + field));
                out.add(artifact("migration.risk:R:" + t, "migration.risk", "DEPRECATED_API",
                        "java.constructor:" + typeQn + "#<init>():java.deprecated-declaration"));
            }
        }
        while (out.size() < 300) {
            String name = stems[random.nextInt(stems.length)] + (random.nextBoolean() ? capital(stems[random.nextInt(stems.length)]) : "");
            String kind = KINDS[random.nextInt(KINDS.length)];
            String qn = random.nextBoolean() ? "q" + random.nextInt(3) + "." + name : name;
            out.add(artifact(kind + ":" + qn + ":" + out.size(), kind, name, qn));
        }
        return out;
    }

    private static ClaimReference reference(Random random, List<Artifact> artifacts) {
        Artifact a = artifacts.get(random.nextInt(artifacts.size()));
        String qn = a.qualifiedName();
        String name = mutate(random, a.name());
        String ref;
        int form = random.nextInt(5);
        if (qn.contains("#")) {
            String owner = qn.substring(0, qn.indexOf('#'));
            String ownerSimple = owner.substring(owner.lastIndexOf('.') + 1);
            ref = switch (form) {
                case 0 -> ownerSimple + "#" + name;
                case 1 -> ownerSimple + "." + decapital(name);
                case 2 -> ownerSimple + "#" + qn.substring(qn.indexOf('#') + 1).split("\\(", 2)[0] + "(Zz)"; // wrong signature, real member
                case 3 -> owner + "#" + name;
                default -> decapital(name);
            };
        } else if (qn.contains(".") && form < 3) {
            ref = qn.substring(0, qn.lastIndexOf('.') + 1) + capital(name);
        } else {
            ref = form == 3 ? capital(name) : name;
        }
        String hint = random.nextInt(4) == 0 ? KINDS[random.nextInt(KINDS.length)] : null;
        return hint == null ? ClaimReference.of(ref) : ClaimReference.of(ref, hint);
    }

    private static String mutate(Random random, String word) {
        StringBuilder s = new StringBuilder(word);
        int kind = random.nextInt(5);
        int n = s.length();
        int i = random.nextInt(Math.max(1, n - 1));
        switch (kind) {
            case 0 -> {
                if (n >= 2) {
                    char c = s.charAt(i);
                    s.setCharAt(i, s.charAt(i + 1));
                    s.setCharAt(i + 1, c);
                }
            }
            case 1 -> s.insert(i, (char) ('a' + random.nextInt(26)));
            case 2 -> s.deleteCharAt(i);
            case 3 -> s.setCharAt(i, (char) ('a' + random.nextInt(26)));
            default -> {
                // unchanged: an exact name still yields candidates (distance 0)
            }
        }
        return s.toString();
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String decapital(String s) {
        return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }
}
