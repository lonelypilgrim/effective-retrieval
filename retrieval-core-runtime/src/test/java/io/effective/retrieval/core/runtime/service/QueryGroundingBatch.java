package io.effective.retrieval.core.runtime.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.index.lucene.IndexVocabularyEnumerator;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 369 (research D-9) — the batch input, and the ONE way both q369-gated classes reach the
 * served vocabulary.
 *
 * <p><strong>Both classes call {@link #vocabulary()} themselves.</strong> Surefire does not order
 * classes, so "reuses the oracle's {@code V}" must not be implementable as "the oracle must have run
 * first" — that would make the Phase-4c gate order-dependent. Each opens the served directory;
 * {@link IndexVocabularyEnumerator#openOnce(Path)} memoizes per JVM, so with one reused fork the two
 * share one object and cannot be computed over different populations.
 *
 * <p><strong>The input carries query strings only</strong> — {@code {probeId, query}} — so Python
 * cannot pre-empt the split (FR-006a). Deciding-ness is read off the {@code probeId} prefix: the 12
 * descriptive no-gold ids are the committed {@code nogold-*} ones, and everything else (the 400
 * {@code p1-*} and the 76 {@code moat-*}) is deciding. The oracle covers the deciding ids; the
 * channel is emitted for all 488, because the P3 records need per-token verdicts too (FR-014,
 * SC-003) and FR-006(a) forbids Python from computing them.
 */
final class QueryGroundingBatch {

    /** The descriptive cohort's committed id prefix. */
    private static final String DESCRIPTIVE_PREFIX = "nogold-";

    record Entry(String probeId, String query) {
        boolean deciding() {
            return !probeId.startsWith(DESCRIPTIVE_PREFIX);
        }
    }

    private QueryGroundingBatch() {
    }

    static Path requiredPath(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("input-absent:" + property
                    + " — a missing input is a refusal, never a green. FR-006(c) is satisfied only "
                    + "by a run against the SERVED vocabulary, so an unset property must fail here "
                    + "rather than let this class report an unearned pass.");
        }
        return Path.of(value);
    }

    static List<Entry> entries() {
        Path input = requiredPath("q369.queries");
        try {
            JsonNode root = new ObjectMapper().readTree(Files.readString(input));
            List<Entry> out = new ArrayList<>(root.size());
            for (JsonNode node : root) {
                out.add(new Entry(node.get("probeId").asText(), node.get("query").asText()));
            }
            return out;
        } catch (IOException ex) {
            throw new UncheckedIOException("batch-input-unreadable:" + input, ex);
        }
    }

    /** The served vocabulary at the stamped generation. Opened by EACH gated class, memoized once. */
    static IndexVocabularyEnumerator vocabulary() {
        IndexVocabularyEnumerator enumerator =
                IndexVocabularyEnumerator.openOnce(requiredPath("q369.index"));
        String expected = System.getProperty("q369.expectGeneration");
        return enumerator.requireGeneration(expected);
    }

    /**
     * FR-014 — {@code predicateVersion}, DERIVED from the source rather than transcribed into it.
     *
     * <p><strong>This feature's own ship broke the transcribed form.</strong> The
     * {@code identifierPresent} callback added eleven lines EARLIER in {@code RetrievalService.java},
     * which moved the equality branch from {@code :2281-2290} to {@code :2292-2301} without changing
     * one byte of it. {@code 369-probe.py}'s reader was taught that distinction; the WRITER was not,
     * so it kept stamping the pre-ship numbers and a fresh emit at this HEAD would have refused
     * <em>itself</em> for {@code predicate-version-drift}. Deriving the span from the construct's own
     * signature makes the stamp immune to edits elsewhere in the file, and leaves it correctly
     * sensitive to edits INSIDE the priced predicate — which is a real change and should refuse.
     *
     * <p>Each anchor is located by a signature line, extended by a fixed span, and then CHECKED to
     * contain the construct the range exists to pin. A body edit therefore fails loudly here, at emit
     * time, instead of producing records that refuse downstream for an unexplained reason.
     */
    static java.util.Map<String, String> predicateVersion() {
        java.util.LinkedHashMap<String, String> version = new java.util.LinkedHashMap<>();
        Path policy = moduleSource("Bm25SuppressionPolicy.java");
        Path service = moduleSource("RetrievalService.java");
        version.put("split", anchor(policy,
                "public Set<String> distinctiveQueryTokens(String query) {", 0, 5,
                "distinctiveQueryTokens"));
        version.put("stopSet", anchor(policy,
                "static final Set<String> GENERIC_TOKENS = Set.of(", 0, 2, "GENERIC_TOKENS"));
        version.put("equality", anchor(service,
                "private RankedResult match(Artifact artifact, String query) {", 0, 10,
                "MatchPhase.EXACT"));
        version.put("excluded", anchor(service,
                "private RankedResult match(Artifact artifact, String query) {", 10, 3, "0.85"));
        return version;
    }

    /** The production source of this package, relative to the module directory Surefire runs in. */
    static Path moduleSource(String fileName) {
        Path path = Path.of("src/main/java/io/effective/retrieval/core/runtime/service", fileName);
        if (!Files.isRegularFile(path)) {
            throw new IllegalStateException("predicate-source-absent:" + path.toAbsolutePath()
                    + " — the stamp is DERIVED from this file; a missing source is a refusal, never a "
                    + "fallback to a transcribed constant.");
        }
        return path;
    }

    /**
     * {@code File.java:S-E} for the {@code span} lines starting {@code offset} lines after the unique
     * line containing {@code signature}, having verified {@code required} occurs inside that range.
     */
    static String anchor(Path source, String signature, int offset, int span, String required) {
        List<String> lines;
        try {
            lines = Files.readAllLines(source);
        } catch (IOException ex) {
            throw new UncheckedIOException("predicate-source-unreadable:" + source, ex);
        }
        int found = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(signature)) {
                if (found >= 0) {
                    throw new IllegalStateException("predicate-signature-ambiguous:" + signature
                            + " occurs on lines " + (found + 1) + " and " + (i + 1) + " of " + source);
                }
                found = i;
            }
        }
        if (found < 0) {
            throw new IllegalStateException("predicate-signature-absent:" + signature + " in " + source);
        }
        int start = found + offset;
        int end = start + span;
        if (end > lines.size()) {
            throw new IllegalStateException("predicate-span-overruns-file:" + source);
        }
        if (!String.join("\n", lines.subList(start, end)).contains(required)) {
            throw new IllegalStateException("predicate-body-changed:" + required + " is no longer inside "
                    + source.getFileName() + ":" + (start + 1) + "-" + end + " — the PRICED predicate "
                    + "moved, which is a real change and must not be stamped as if it had not.");
        }
        return source.getFileName() + ":" + (start + 1) + "-" + end;
    }
}
