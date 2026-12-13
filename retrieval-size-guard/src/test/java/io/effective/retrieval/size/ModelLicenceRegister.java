package io.effective.retrieval.size;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The model-licence register and the ranked-surface detector (feature 360, ROADMAP #226).
 *
 * <p><strong>What this exists to stop.</strong> The board ranked {@code G4 SPLADE-Code} and then
 * rejected it on licence, and carries {@code C2LLM} as the best CoREB performer in its table with
 * its licence recorded as the string {@code "open (HF)"} — which is not a licence name. Ranking is
 * effort spent on options that may not be shippable, and a rule written only as prose is a rule
 * that recurs.
 *
 * <p><strong>The vocabulary is closed and was frozen before the register was populated</strong>
 * ({@code contracts/model-licence-register.md}). A set chosen after seeing which model would
 * otherwise fail is not a screen. The two rejection modes are kept distinct on purpose: a value
 * outside the vocabulary fails as <em>not a licence name</em>; a value in
 * {@link #KNOWN_INCOMPATIBLE} is a licence name that disqualifies. Collapsing them would make
 * {@code open (HF)} and {@code CC-BY-NC-4.0} produce the same diagnostic, and the distinction the
 * row exists to draw would be invisible in the one place it is enforced.
 *
 * <p><strong>Scope.</strong> This vocabulary governs MODEL ARTIFACTS redistributed under an
 * Apache-2.0 downstream grant. It is not a statement about build dependencies: ROADMAP #74 records
 * a maintainer decision that EPL-2.0 is acceptable for a <em>dependency</em>, a different question
 * about a different kind of artifact, and nothing here overturns it.
 */
final class ModelLicenceRegister {

    static final String HEADER = "model\tlicence\tstatus\taliases\treportedAs\tevidence\tverified";

    /** The explicit empty marker. An actually-empty field is a parse failure, not a blank one. */
    static final String EMPTY = "-";

    static final Set<String> APACHE_COMPATIBLE = new LinkedHashSet<>(Arrays.asList(
            "Apache-2.0", "MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC", "CC0-1.0", "Unlicense"));

    static final Set<String> KNOWN_INCOMPATIBLE = new LinkedHashSet<>(Arrays.asList(
            "CC-BY-NC-SA-4.0", "CC-BY-NC-4.0", "CC-BY-SA-4.0", "CC-BY-NC-ND-4.0",
            "Gemma-Terms-of-Use", "Llama-Community-License", "OpenRAIL-M", "PROPRIETARY",
            "GPL-2.0", "GPL-3.0", "LGPL-2.1", "LGPL-3.0", "AGPL-3.0", "MPL-2.0",
            "EPL-1.0", "EPL-2.0"));

    static final String UNRESOLVED = "UNRESOLVED";

    /**
     * A name fused to a parameter count — how every model on the shortlist is written.
     *
     * <p>Applied to row IDs only. A detector loose enough to police 2,800 lines of narrative fires
     * on version strings ({@code 10.4.0}), heap sizes ({@code 6g}) and bare quantities ("eight
     * models from 1B to 72B"), and a gate that fires on {@code 10.4.0} is a gate that gets switched
     * off.
     */
    private static final Pattern MODEL_SHAPED =
            Pattern.compile("^[a-z][a-z0-9.-]*[0-9]+(\\.[0-9]+)?[bm]$");

    /** How many hyphen-separated segments a shaped token may span. */
    private static final int MAX_SHAPED_SEGMENTS = 3;

    private ModelLicenceRegister() {}

    enum Status { ELIGIBLE, DISQUALIFIED, UNRESOLVED }

    record Entry(String model, String licence, Status status, List<String> aliases,
                 String reportedAs, String evidence, String verified) {}

    /** Raised with a message that NAMES the offending row, model or string. */
    static final class RegisterError extends RuntimeException {
        RegisterError(String message) {
            super(message);
        }
    }

    /**
     * The derivation. Total over the vocabulary; the three sets are disjoint and exhaust it.
     *
     * @throws RegisterError when the value is not a licence name at all — a DIFFERENT failure from
     *     being a licence name that disqualifies, and the message says which.
     */
    static Status statusOf(String licence) {
        if (UNRESOLVED.equals(licence)) {
            return Status.UNRESOLVED;
        }
        if (APACHE_COMPATIBLE.contains(licence)) {
            return Status.ELIGIBLE;
        }
        if (KNOWN_INCOMPATIBLE.contains(licence)) {
            return Status.DISQUALIFIED;
        }
        throw new RegisterError("not a licence name: \"" + licence
                + "\" is outside the closed vocabulary. A model may not be ranked on a string that "
                + "is not a licence name (ROADMAP #226). Use UNRESOLVED and record the reported "
                + "string in reportedAs.");
    }

    /**
     * Parses the register, enforcing R1-R7. R8 and the roster (M8/M9) are the guard's business,
     * because they are claims about the register's CONTENTS rather than its shape.
     */
    static List<Entry> parse(String tsv) {
        List<Entry> entries = new ArrayList<>();
        Map<String, String> namespace = new LinkedHashMap<>();
        boolean headerSeen = false;
        int lineNo = 0;
        for (String raw : tsv.split("\n", -1)) {
            lineNo++;
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (!headerSeen) {
                if (!raw.strip().equals(HEADER)) {
                    throw new RegisterError("line " + lineNo + ": header must be exactly \""
                            + HEADER.replace("\t", "\\t") + "\", found \""
                            + raw.strip().replace("\t", "\\t") + "\"");
                }
                headerSeen = true;
                continue;
            }
            String[] f = raw.split("\t", -1);
            if (f.length != 7) {
                throw new RegisterError("line " + lineNo + ": expected 7 tab-separated fields, found "
                        + f.length + " in \"" + raw.strip().replace("\t", "\\t") + "\"");
            }
            for (int i = 0; i < f.length; i++) {
                if (f[i].isEmpty()) {
                    throw new RegisterError("line " + lineNo + ": field " + (i + 1)
                            + " is empty; write \"" + EMPTY + "\" so a truncated line cannot read as "
                            + "an intentionally blank one");
                }
            }
            String model = f[0].strip();
            String licence = f[1].strip();
            String declared = f[2].strip();
            Status derived;
            try {
                derived = statusOf(licence);
            } catch (RegisterError e) {
                // statusOf is a pure function of one string and cannot know whose row it is. The
                // spec's contract (US3.1) is that the failure names BOTH the model and the
                // offending string, so the row context is added here rather than left to a reader
                // to grep for.
                throw new RegisterError("line " + lineNo + ": " + model + ": " + e.getMessage());
            }
            if (!derived.name().equals(declared)) {
                throw new RegisterError("line " + lineNo + ": " + model + " declares status "
                        + declared + " but licence " + licence + " derives " + derived
                        + ". Status is derived, never asserted.");
            }
            List<String> aliases = EMPTY.equals(f[3].strip())
                    ? List.of()
                    : Arrays.stream(f[3].split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
            String reportedAs = f[4].strip();
            boolean hasReported = !EMPTY.equals(reportedAs);
            if (hasReported != (derived == Status.UNRESOLVED)) {
                throw new RegisterError("line " + lineNo + ": " + model + " has status " + derived
                        + " and reportedAs \"" + reportedAs + "\"; reportedAs must be non-\"" + EMPTY
                        + "\" if and only if the status is UNRESOLVED — normalising the reported "
                        + "string away erases the only visible trace of the defect");
            }
            for (String key : concat(model, aliases)) {
                String previous = namespace.putIfAbsent(normalise(key), model);
                if (previous != null) {
                    throw new RegisterError("line " + lineNo + ": \"" + key
                            + "\" is already claimed by " + previous
                            + "; keys and aliases share one namespace and must be unique");
                }
            }
            entries.add(new Entry(model, licence, derived, aliases, reportedAs,
                    f[5].strip(), f[6].strip()));
        }
        if (!headerSeen) {
            throw new RegisterError("register has no header line");
        }
        return entries;
    }

    /** The render M5 compares the posture document's table against, byte for byte. */
    static String renderTable(List<Entry> entries) {
        StringBuilder out = new StringBuilder();
        out.append("| model | licence | status | reported as |\n");
        out.append("|---|---|---|---|\n");
        for (Entry e : entries) {
            out.append("| `").append(e.model()).append("` | `").append(e.licence())
                    .append("` | ").append(e.status()).append(" | ")
                    .append(EMPTY.equals(e.reportedAs()) ? "—" : "`" + e.reportedAs() + "`")
                    .append(" |\n");
        }
        return out.toString();
    }

    /** Register keys and aliases named by a roadmap row ID, per FR-024a. */
    static Set<String> namesModel(String rowId, List<Entry> entries) {
        Set<String> known = new LinkedHashSet<>();
        Map<String, String> canonical = new LinkedHashMap<>();
        for (Entry e : entries) {
            for (String key : concat(e.model(), e.aliases())) {
                known.add(normalise(key));
                canonical.put(normalise(key), e.model());
            }
        }
        Set<String> hits = new LinkedHashSet<>();
        for (Run run : runs(rowId, Integer.MAX_VALUE)) {
            if (known.contains(run.text())) {
                hits.add(canonical.get(run.text()));
            }
        }
        return hits;
    }

    /** Model-shaped tokens in a roadmap row ID, per FR-024a. */
    static Set<String> modelShapedTokens(String rowId) {
        Set<String> hits = new LinkedHashSet<>();
        for (Run run : runs(rowId, MAX_SHAPED_SEGMENTS)) {
            if (MODEL_SHAPED.matcher(run.text()).matches()) {
                hits.add(run.text());
            }
        }
        return hits;
    }

    /**
     * Model-shaped tokens in a row ID that no register entry accounts for.
     *
     * <p><strong>This is the leg, and the first version got it wrong.</strong> M7 originally
     * skipped the shape check entirely whenever the row named ANY registered model, so
     * {@code qwen3-embedding-0.6b-frobnicator-7b} passed both legs: M6 saw an ELIGIBLE name and
     * waved it through, and M7 never ran. That is precisely the failure ROADMAP #226 was filed for
     * — a new model ranked before its licence is resolved — wearing an eligible model's name as
     * cover. Found by the diff gate.
     *
     * <p>A shaped token is accounted for only if it is itself a register key or alias.
     */
    static Set<String> unregisteredShapedTokens(String rowId, List<Entry> entries) {
        Set<String> known = new LinkedHashSet<>();
        for (Entry e : entries) {
            for (String key : concat(e.model(), e.aliases())) {
                known.add(normalise(key));
            }
        }

        // The segment RANGES a registered key or alias occupies in this id. Membership alone is not
        // enough, and the first version of this method was wrong for it: a registered checkpoint
        // such as `qwen3-embedding-0.6b` contains the shaped SUB-RUN `embedding-0.6b`, which is not
        // itself an alias — so a legitimate row naming a registered model reported a violation. A
        // gate that cries wolf on correct rows is a gate that gets switched off, which is the same
        // failure as one that misses violations, in the other direction.
        List<Run> covered = new ArrayList<>();
        for (Run run : runs(rowId, Integer.MAX_VALUE)) {
            if (known.contains(run.text())) {
                covered.add(run);
            }
        }

        Set<String> unaccounted = new LinkedHashSet<>();
        for (Run shaped : runs(rowId, MAX_SHAPED_SEGMENTS)) {
            if (!MODEL_SHAPED.matcher(shaped.text()).matches()) {
                continue;
            }
            boolean inside = covered.stream()
                    .anyMatch(c -> c.start() <= shaped.start() && shaped.end() <= c.end());
            if (!inside) {
                unaccounted.add(shaped.text());
            }
        }
        return unaccounted;
    }

    /** One contiguous run of hyphen-separated segments, with the half-open range it occupies. */
    private record Run(int start, int end, String text) {}

    private static List<Run> runs(String rowId, int maxSegments) {
        String[] segments = normalise(rowId).split("-");
        List<Run> out = new ArrayList<>();
        for (int i = 0; i < segments.length; i++) {
            for (int j = i + 1; j <= segments.length && j - i <= maxSegments; j++) {
                if (segments[i].isEmpty()) {
                    continue;
                }
                out.add(new Run(i, j, String.join("-", Arrays.copyOfRange(segments, i, j))));
            }
        }
        return out;
    }

    private static List<String> concat(String head, List<String> tail) {
        List<String> out = new ArrayList<>();
        out.add(head);
        out.addAll(tail);
        return out;
    }

    static String normalise(String token) {
        return token.strip().toLowerCase(Locale.ROOT);
    }
}
