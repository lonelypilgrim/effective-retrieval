package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.context.RelatedIntent;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Function;

/**
 * Feature 395 — the ONE definition of every golden case, shared by the capture {@link #main} and by
 * {@code PacketPromptNoOpTest}.
 *
 * <p><b>Why one definition and not two.</b> Feature 394 established the failure this prevents: a golden
 * captured from one page shape and asserted against another is a comparison of two different things
 * that reads as a pass. Here the case list, the corpus, the request shape and the serializer are all
 * declared once; the capture and the assertion differ only in what they do with the bytes.
 *
 * <p><b>Two kinds.</b> {@link Kind#IDENTITY} cases MUST be byte-identical before and after this feature
 * — every one of their prompts is at most {@link #IDENTITY_MAX_CODE_POINTS} code points, the smallest
 * candidate in the spec's SC-005 set, so no golden can straddle a ceiling whose value did not exist when
 * they were captured. {@link Kind#REFUSED} cases are above EVERY candidate and must change: after the
 * feature they are refusals. Capturing both is what lets the no-op test assert that the change reached
 * exactly the rows it should and no others.
 */
final class PacketPromptGoldens {

    /**
     * No identity golden's prompt may exceed this. It is the SMALLEST candidate in SC-005's set, so an
     * identity claim captured here holds whichever candidate the decision rule selects.
     */
    static final int IDENTITY_MAX_CODE_POINTS = 2_000;

    /**
     * Every {@link Kind#REFUSED} golden's prompt is longer than this — the LARGEST candidate in SC-005's
     * set. A case just over the smallest candidate would still be served by a tree that already refuses
     * at a larger one, so it could not tell the two trees apart.
     */
    static final int REFUSED_MIN_CODE_POINTS = 50_000;

    enum Kind { IDENTITY, REFUSED }

    record Case(String name, Kind kind, Function<RetrievalService, RelatedContextResponse> call) {
    }

    private PacketPromptGoldens() {
    }

    /** Every case, in capture order. */
    static List<Case> cases() {
        List<Case> cases = new ArrayList<>();

        // --- identity: the shapes a caller actually sends, all under the smallest candidate ----------
        identity(cases, "tiny-50", 50);
        identity(cases, "at-384-threshold-1000", 1_000);
        identity(cases, "just-over-384-threshold-1001", 1_001);
        identity(cases, "at-smallest-candidate-2000", IDENTITY_MAX_CODE_POINTS);
        identity(cases, "short-two-chars", 2);
        cases.add(new Case("no-match-1000", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(unmatchable(1_000)).build())));
        // 1,000 code points that occupy 2,000 char units: the case where the two length units differ.
        cases.add(new Case("astral-1000", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.astralPrompt(1_000)).build())));
        cases.add(new Case("explicit-intent-modify", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(1_500))
                        .intent(RelatedIntent.MODIFY).build())));
        cases.add(new Case("resolvable-seed", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(1_500))
                        .seedArtifactIds(List.of(SEED_ID)).build())));
        cases.add(new Case("unresolvable-seed", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(1_500))
                        .seedArtifactIds(List.of("java.method:com.x.Nope#gone()")).build())));
        cases.add(new Case("allowed-kinds", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(1_000))
                        .allowedKinds(List.of("java.method")).build())));
        cases.add(new Case("excluded-kinds", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(1_000))
                        .excludedKinds(List.of("java.method")).build())));
        // maxArtifacts(1), not a larger value: the fixture yields three seeds, so any cap at or above
        // three is byte-identical to the default case and would be a golden that asserts nothing.
        cases.add(new Case("max-artifacts-1", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(1_000))
                        .maxArtifacts(1).build())));
        cases.add(new Case("source-snippets-on", Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(1_000))
                        .includeSourceSnippets(true).build())));

        // --- refused: above EVERY candidate, so these change once a ceiling ships -------------------
        cases.add(new Case("over-every-candidate-60000", Kind.REFUSED, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(60_000)).build())));
        cases.add(new Case("over-every-candidate-208007", Kind.REFUSED, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(208_007)).build())));
        cases.add(new Case("over-every-candidate-with-seed", Kind.REFUSED,
                svc -> svc.assembleRelatedContext(
                        RelatedContextRequest.builder(PacketPromptFixtures.prompt(60_000))
                                .seedArtifactIds(List.of(SEED_ID)).build())));

        return List.copyOf(cases);
    }

    static final String SEED_ID = "java.method:com.x.Alpha7#handlePayload()";

    private static void identity(List<Case> cases, String name, int codePoints) {
        cases.add(new Case(name, Kind.IDENTITY, svc -> svc.assembleRelatedContext(
                RelatedContextRequest.builder(PacketPromptFixtures.prompt(codePoints)).build())));
    }

    /** Text of a given length that matches nothing in the fixture corpus. */
    private static String unmatchable(int codePoints) {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < codePoints) {
            sb.append("qzzlrx vurbanth omicroniser plexadyne ");
        }
        sb.setLength(codePoints);
        return sb.toString();
    }

    /** The serialized packet for one case, against a freshly wired service under {@code root}. */
    static String serialize(Case c, Path root) {
        return ResponseJson.toJson(
                c.call().apply(PacketPromptFixtures.wiredService(root, PacketPromptFixtures.corpus())));
    }

    static String sha256(String json) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * Captures {@code head-goldens.tsv}. Run ONCE, on the pre-feature tree.
     *
     * <p><b>It refuses to run on a tree that already refuses.</b> Re-capturing there would rewrite the
     * {@link Kind#REFUSED} rows into post-feature observations and turn three "the head served this"
     * assertions into tautologies — which is how a golden suite quietly stops being evidence. The probe
     * uses a prompt above the LARGEST candidate and checks two independent signals: that the packet does
     * not carry the refusal code, and that the packet echoes the prompt back (which the refusal, by
     * construction, does not).
     */
    public static void main(String[] args) throws IOException {
        Path out = Path.of(args.length > 0 ? args[0]
                : "retrieval-core-runtime/src/test/resources/public-inputs/head-goldens.tsv");
        Path work = Files.createTempDirectory("packet-prompt-goldens");
        Files.createDirectories(work.resolve("probe"));
        String probePrompt = PacketPromptFixtures.prompt(REFUSED_MIN_CODE_POINTS + 1);
        RelatedContextResponse probe = PacketPromptFixtures
                .wiredService(work.resolve("probe"), PacketPromptFixtures.corpus())
                .assembleRelatedContext(RelatedContextRequest.builder(probePrompt).build());
        if (ResponseJson.toJson(probe).contains("prompt_ceiling_exceeded")
                || !probePrompt.equals(probe.prompt())) {
            throw new IllegalStateException("REFUSING TO CAPTURE: this tree already refuses an "
                    + (REFUSED_MIN_CODE_POINTS + 1) + "-code-point prompt. These goldens record the "
                    + "PRE-feature head and must be captured on a tree with no src/main modification.");
        }

        List<String> lines = new ArrayList<>();
        lines.add("# feature 395 — packet bytes at the pre-feature head; one row per PacketPromptGoldens case");
        lines.add("# name\tkind\tbytes\tresources\tpromptEchoed\tsha256");
        int i = 0;
        for (Case c : cases()) {
            Path root = work.resolve("case-" + (i++));
            Files.createDirectories(root);
            RelatedContextResponse r =
                    c.call().apply(PacketPromptFixtures.wiredService(root, PacketPromptFixtures.corpus()));
            String json = ResponseJson.toJson(r);
            lines.add(String.join("\t", c.name(), c.kind().name().toLowerCase(java.util.Locale.ROOT),
                    String.valueOf(json.getBytes(StandardCharsets.UTF_8).length),
                    String.valueOf(r.rankedResources().size()),
                    String.valueOf(r.prompt() != null && r.prompt().length() > 0),
                    sha256(json)));
        }
        Files.write(out, String.join("\n", lines).concat("\n").getBytes(StandardCharsets.UTF_8));
        System.out.println("wrote " + out + " (" + (lines.size() - 2) + " cases)");
    }
}
