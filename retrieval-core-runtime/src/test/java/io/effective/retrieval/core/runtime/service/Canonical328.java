package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 328 (ROADMAP #144, stage (b) fourth slice) — the canonical deterministic serializer for a
 * {@code loadStoredIndex} {@link RetrievalStatus} envelope: EVERY field, maps KEY-SORTED, explicit
 * {@code null} markers. It is the byte-compare referee for the committed {@code golden328/} corpus.
 *
 * <h2>Why this one cannot be literal, unlike {@link Canonical326} and {@code Canonical197}</h2>
 *
 * A generation id is minted as {@code "generation-" + UUID.randomUUID()}
 * ({@code IndexingCoordinator.java:1468-1470}), so it is <b>different on every capture</b>. It
 * reaches the envelope through three routes: the two {@code RetrievalStatus} id fields, each
 * {@link Diagnostic}'s {@code generationId}, and — the one that is easy to miss — <b>the diagnostic
 * message text</b>, which interpolates both ids ({@code RetrievalService.java:614-616}). A literal
 * serializer would therefore produce a corpus that cannot pass twice. That is the same class of
 * defect {@code Canonical326} records for {@code Map.of} iteration order, arriving by a different
 * route.
 *
 * <h2>The rule: relationship-preserving, not literal</h2>
 *
 * Every string matching a <b>minted</b> id ({@link #MINTED_ID} — {@code generation-<uuid>} or
 * {@code unknown-<uuid>}, the two shapes {@code IndexingCoordinator} produces) is replaced by a
 * symbol assigned in first-appearance order over the rendered field order below:
 * {@code <gen:A>}, {@code <gen:B>}, … The same substitution runs inside diagnostic {@code message},
 * {@code recommendedAction} and {@code generationId}, so an id that appears in two places renders as
 * the same symbol in both.
 *
 * <p>Values that are <b>stable by construction</b> — {@code "forced-drift"} in the drift fixture, an
 * empty string, {@code null} — are NOT symbolized. Symbolizing them would discard real signal for no
 * determinism gain.
 *
 * <p>Absolute paths render as {@code <tmp>} / {@code <tmp>/<rel>} against the roots the caller
 * supplies, so a corpus captured under one {@code @TempDir} matches one captured under another.
 *
 * <h2>What this corpus proves — and what it does not</h2>
 *
 * <b>Proves:</b> field presence and order; the freshness/state vocabulary; diagnostic
 * code / severity / producer / details; and whether the two generation ids are <b>equal, different,
 * or absent</b> — which is precisely the drift predicate at {@code RetrievalService.java:610-611}.
 *
 * <p><b>Does not prove:</b> literal id values. It also cannot separate the two arm pairs that emit
 * identical bytes by construction — arms 2 and 4 (absent manifest vs empty manifest, same
 * {@code NOT_INDEXED} and same message) and arms 7 and 10 (already-loaded vs success-clear, both
 * {@code return status()}). Those limits are stated on
 * {@link LoadStoredIndexEnvelopeByteIdentityTest} and are the reason the corpus has eleven cells
 * covering nine distinguishable shapes rather than "eleven arm proofs".
 */
final class Canonical328 {

    /**
     * The two id shapes {@code IndexingCoordinator} mints — {@code generation-<uuid>} at
     * {@code :1468-1470} and {@code unknown-<uuid>} at {@code :311,318,320}. Anything else is a
     * fixture-chosen literal and stays literal.
     */
    private static final Pattern MINTED_ID = Pattern.compile(
            "(?:generation|unknown)-[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"
                    + "-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private Canonical328() {
    }

    /**
     * Renders one {@code loadStoredIndex} envelope.
     *
     * @param roots temp roots whose absolute prefixes render as {@code <tmp>}; may be empty
     */
    static String status(RetrievalStatus status, Path... roots) {
        if (status == null) {
            return "status=null\n";
        }
        Symbols symbols = new Symbols(roots);
        // First pass assigns symbols in the SAME order the fields are emitted below, so the
        // assignment is a function of the envelope alone and not of iteration accidents.
        symbols.scan(status.artifactGenerationId());
        symbols.scan(status.graphGenerationId());
        // The scan set must be a SUPERSET of what render() touches, or an id arriving only through
        // an unscanned field would render literally and flake per run — and SC-010 could not catch
        // it, because no such value exists today. So: everything render() is applied to below.
        for (Diagnostic d : nullSafe(status.diagnostics())) {
            symbols.scan(d.message());
            symbols.scan(d.sourceLocation());
            symbols.scan(d.recommendedAction());
            symbols.scan(d.generationId());
            if (d.details() != null) {
                for (Map.Entry<String, Object> e : new TreeMap<>(d.details()).entrySet()) {
                    symbols.scan(String.valueOf(e.getValue()));
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("artifactGenerationId=").append(symbols.render(status.artifactGenerationId())).append('\n');
        sb.append("graphGenerationId=").append(symbols.render(status.graphGenerationId())).append('\n');
        sb.append("freshness=").append(status.freshness()).append('\n');
        List<Diagnostic> diagnostics = nullSafe(status.diagnostics());
        sb.append("diagnostics.size=").append(diagnostics.size()).append('\n');
        for (int i = 0; i < diagnostics.size(); i++) {
            diagnostic(sb, "diagnostics[" + i + "].", diagnostics.get(i), symbols);
        }
        sb.append("state=").append(symbols.render(status.state())).append('\n');
        sb.append("projectRoot=").append(symbols.render(status.projectRoot())).append('\n');
        sb.append("jobId=").append(symbols.render(status.jobId())).append('\n');
        sb.append("requestedAt=").append(status.requestedAt()).append('\n');
        sb.append("startedAt=").append(status.startedAt()).append('\n');
        sb.append("completedAt=").append(status.completedAt()).append('\n');
        sb.append("queuePosition=").append(status.queuePosition()).append('\n');
        sb.append("timeInStateSeconds=").append(status.timeInStateSeconds()).append('\n');
        // Emitted as a presence marker rather than a full rendering: the load path's short
        // constructors always pass null here (RetrievalStatus.java:21-38), so a non-null value would
        // itself be the regression worth seeing.
        sb.append("validationSummary=").append(status.validationSummary() == null ? "null" : "PRESENT")
                .append('\n');
        return sb.toString();
    }

    private static void diagnostic(StringBuilder sb, String prefix, Diagnostic d, Symbols symbols) {
        if (d == null) {
            sb.append(prefix).append("=null\n");
            return;
        }
        sb.append(prefix).append("code=").append(d.code()).append('\n');
        sb.append(prefix).append("severity=").append(d.severity()).append('\n');
        sb.append(prefix).append("message=").append(symbols.render(d.message())).append('\n');
        sb.append(prefix).append("affectedArtifactIds=").append(d.affectedArtifactIds()).append('\n');
        sb.append(prefix).append("sourceLocation=").append(symbols.render(d.sourceLocation())).append('\n');
        sb.append(prefix).append("evidence.size=")
                .append(d.evidence() == null ? 0 : d.evidence().size()).append('\n');
        sb.append(prefix).append("recommendedAction=").append(symbols.render(d.recommendedAction())).append('\n');
        sb.append(prefix).append("generationId=").append(symbols.render(d.generationId())).append('\n');
        sb.append(prefix).append("producer=").append(d.producer()).append('\n');
        // TreeMap for the Canonical197/326 reason: details are built as Map.of(...) whose iteration
        // order re-seeds per JVM (SALT32L), so raw rendering would flake the committed goldens.
        Map<String, Object> details = d.details();
        sb.append(prefix).append("details.size=").append(details == null ? 0 : details.size()).append('\n');
        if (details != null && !details.isEmpty()) {
            for (Map.Entry<String, Object> e : new TreeMap<>(details).entrySet()) {
                sb.append(prefix).append("details[").append(e.getKey()).append("]=")
                        .append(symbols.render(String.valueOf(e.getValue()))).append('\n');
            }
        }
    }

    private static List<Diagnostic> nullSafe(List<Diagnostic> diagnostics) {
        return diagnostics == null ? List.of() : diagnostics;
    }

    /** First-appearance symbol table for minted ids, plus temp-root path folding. */
    private static final class Symbols {
        private final Map<String, String> assigned = new LinkedHashMap<>();
        private final List<String> roots = new ArrayList<>();

        private Symbols(Path... tempRoots) {
            for (Path root : tempRoots) {
                if (root != null) {
                    roots.add(root.toAbsolutePath().toString());
                }
            }
            // Longest first so a nested root never gets folded by its parent's prefix.
            roots.sort((a, b) -> Integer.compare(b.length(), a.length()));
        }

        /** Assigns symbols to every minted id in {@code text}, in order of appearance. */
        private void scan(String text) {
            if (text == null) {
                return;
            }
            Matcher m = MINTED_ID.matcher(text);
            while (m.find()) {
                assigned.computeIfAbsent(m.group(), ignored -> "<gen:" + nextSymbol() + ">");
            }
        }

        private String nextSymbol() {
            int index = assigned.size();
            // A, B, … Z, then AA, AB, … — the corpus never comes close, but the wrap must not
            // silently collide two distinct ids onto one symbol.
            StringBuilder name = new StringBuilder();
            do {
                name.insert(0, (char) ('A' + index % 26));
                index = index / 26 - 1;
            } while (index >= 0);
            return name.toString();
        }

        private String render(String text) {
            if (text == null) {
                return "null";
            }
            String rendered = text;
            for (Map.Entry<String, String> e : assigned.entrySet()) {
                rendered = rendered.replace(e.getKey(), e.getValue());
            }
            for (String root : roots) {
                rendered = rendered.replace(root, "<tmp>");
            }
            return rendered;
        }
    }
}
