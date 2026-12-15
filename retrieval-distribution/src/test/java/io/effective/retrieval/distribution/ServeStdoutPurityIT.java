package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 368 — SC-006(b) / M4, at the process level, on the literal {@code java -jar … serve} path. No
 * test-only entry point and no disable switch: the two arms differ ONLY in the JVM flags on the command
 * line.
 *
 * <p><b>Both digests must also equal the Phase-1 baseline</b> taken on the UNMODIFIED jar at
 * {@code a07f132a1}. Arm-against-arm comparison alone is blind to an UNCONDITIONAL extra byte: it appears
 * on both arms, so the two still match and the criterion passes while stdout is corrupted on every
 * launch. The baseline is the only reading in this feature taken from a tree with no gate in it.
 *
 * <p>Because FR-019/SC-012 hold the served tool catalog and the {@code initialize} frame byte-identical
 * to that tree, this equality is a REQUIREMENT, not a coincidence: a difference is either a gate write to
 * stdout or an unintended change to the served bytes, and both are defects of this feature. It is never
 * waived, and the baseline is never re-taken to make it agree.
 *
 * <p><b>Feature 384 moved the baseline, and the rule above is why it had to prove the move first.</b>
 * 384 declares two new blocks on {@code search_artifacts}: the {@code queryMode} INPUT property and the
 * {@code queryReduction} OUTPUT property. The canned exchange is {@code initialize} +
 * {@code tools/list}, which serves BOTH schemas, so the served bytes change by construction. That ends
 * the precondition the paragraph above rests on: the tool catalog is deliberately no longer
 * byte-identical to {@code a07f132a1}.
 *
 * <p>The move was VERIFIED, not asserted, and the demonstration is repeatable. With the whole feature
 * built, both 384 schema blocks — and only those — were removed, the distribution rebuilt, and this IT
 * re-run: the served stdout hashed to {@code 610cb4a0f5b58762eee0a474b8a4e5ddd16a107b79e851bced848a7e3cc19cb0},
 * the ORIGINAL feature-368 Phase-1 value, exactly. So the entire stdout delta of feature 384 is those two
 * declared blocks: no gate write, no unintended catalog change, nothing the paragraph above asks this
 * baseline to detect. The digest below is the same exchange with both blocks restored. Anything less
 * than that demonstration is a waiver, and a waiver is still forbidden.
 *
 * <p><b>Feature 389 moved it a second time, by the same proof.</b> 389 declares {@code maxResults}'s
 * served default on {@code search_artifacts} (a {@code default} of 30 plus a description) and appends the
 * paging clause to the tool sentence; both reach {@code tools/list}. With the whole feature built, those
 * two served-byte changes — and only those; the constant, both fallbacks and every test stayed — were
 * removed on a scratch worktree (with this constant set back to 384's value), the distribution rebuilt, and this IT
 * re-run: it PASSED against the
 * feature-384 value {@code ef2c98b2a2cd7ae172662d796836f4c7294c1e5947c7866b85b273cdc95231f4} exactly, so
 * the entire stdout delta of 389 is the declared default and the sentence clause
 * ({@code specs/389-search-page-size-default/measurement/stdout-purity.md}). The digest below is the same
 * exchange with both restored.
 *
 * <p><b>Feature 398 moved it a fourth time, by the same proof -- after first talking itself out of
 * it on a stale build.</b> 398 edits four served schema documents; the exchange serves them, so the
 * digest changes by construction. On a CLEAN FULL BUILD of the feature head the digest is
 * {@code efc43cfe...}; on a clean full build of a scratch worktree with those four documents -- and
 * only those, plus the 8 tool-docs goldens that mirror them -- reverted to {@code master}, this IT
 * PASSES against {@code a519ac4f...}. Both halves measured the same way: the delta EXISTS, and it
 * disappears with the four documents.
 *
 * <p><b>The trap it fell into first, recorded because it will catch the next feature too.</b>
 * Measured through {@code ./mvnw -pl retrieval-distribution -am package} instead of a clean build,
 * this digest reads {@code a519ac4f...} -- the {@code master} value -- <b>even though the shaded jar
 * on disk demonstrably contains the edited schemas</b>. 398 read that, ran it three times, got the
 * same answer three times, and concluded the feature did not move the baseline at all. Three runs
 * against one stale artifact is one measurement repeated, not three measurements. <b>Take this
 * digest only from {@code clean install} / {@code clean verify}.</b>
 *
 * <p>The rule the file already states is nonetheless strengthened: a move must be shown to EXIST on
 * a clean full build before "revert the cause and watch the effect disappear" means anything --
 * otherwise the revert-proof passes in a world where the effect was never there, which is exactly
 * what 398's first (partial-build) proof did.
 *
 * <p><b>Feature 392 moved it a third time, by the same proof.</b> 392 declares the caller-query ceiling
 * on {@code search_artifacts}: {@code query} gains {@code maxLength} 25000 plus a description, and the tool
 * sentence gains the refusal clause (and, under the 220-character description gate, a shorter paging
 * clause); both reach {@code tools/list}. On a scratch worktree of the feature head {@code c4711014a} those
 * two served-byte changes -- and only those (2 files, +3/-6: the sentence restored to 389's text, the
 * {@code query} block to {@code {"type": "string"}}; the constant, the check, the page builder and every
 * test stayed) -- were reverted, the whole reactor rebuilt there, and this IT re-run: it PASSED against the
 * feature-389 value {@code 6a079e6601b8742306b1c2fe2885e166d9eeb3fc8666b1dc25023dbd1841cfd0} exactly
 * ({@code specs/392-caller-query-hard-ceiling/measurement/stdout-purity.md}; the same proof had been run
 * once before at {@code 4fb031a3f}, and was repeated when the sentence changed rather than carried across).
 * The digest below is the same exchange with both restored.
 *
 * <p><b>Feature 395 moved it a fourth time, by the same proof.</b> 395 declares the context-packet
 * prompt ceiling on {@code assemble_related_context}: {@code prompt} gains {@code maxLength} 25000 plus
 * a description naming the refusal, and the tool sentence gains the refusal clause; both reach
 * {@code tools/list}. On a scratch worktree of the feature head {@code 456b432d9} those two served-byte
 * changes -- and only those (2 files, +3/-7: the sentence restored to feature 180's text, the
 * {@code prompt} block to {@code maxLength} 8192 with its original description; the constant, the check,
 * the refusal factory and every test stayed) -- were reverted, the whole reactor rebuilt there, and this
 * IT re-run: it PASSED against the feature-392 value
 * {@code 4974eb35245087bbbd28692d13e2241399adf273b64ddbe74b07c12705348f69} exactly
 * ({@code specs/395-packet-prompt-ceiling/measurement/stdout-purity.md}). The digest below is the same
 * exchange with both restored.
 *
 * <p><b>Feature 402 moved it a fifth time, proved on the bytes.</b> 402 declares one input property,
 * {@code "subjectAnchor":{"type":"boolean","default":false}}, on {@code search_artifacts}; the tool
 * sentence is unchanged. The served stream of the feature head was captured with the same unbound setup
 * and hashed to the new value; deleting exactly that 51-byte fragment (one occurrence, with its trailing
 * comma) from the captured stream hashes to the feature-395 value
 * {@code efc43cfe56a3bf0d6d6acb58ce0e564d2ba13a4f85ca7abe608c445a19b24772} exactly
 * ({@code specs/402-subject-anchor-promotion/evidence/stdout-purity.md}). A byte-level deletion is a
 * stronger proof than a rebuild here because the property is the only change to {@code tools/list}: it
 * shows the delta IS those bytes, not merely that reverting a file restores the digest.
 *
 * <p>Both arms reproduce T008's UNBOUND-root setup — {@code EFFECTIVE_RETRIEVAL_ROOT} removed from the
 * child, a fresh working directory with no {@code .effective-retrieval/} — because failsafe's default
 * working directory can bind a local index and inject a freshness string into the {@code initialize}
 * frame ({@code AgentInstructions} enumerates it among the only four inputs that reach the text), under
 * which equality with the Phase-1 digest stops being a deterministic oracle.
 */
class ServeStdoutPurityIT {

    /**
     * Recorded in measurements/stdout-purity.md at Phase 1, before any production line moved, and moved
     * exactly six times since — by feature 384 (the declared {@code queryMode} input property), by feature
     * 389 (the declared {@code maxResults} default and the paging clause in the tool sentence), by
     * feature 392 (the declared {@code query} ceiling and the refusal clause) and by feature 395 (the
     * declared {@code prompt} ceiling on {@code assemble_related_context} and its refusal clause) and by
     * feature 402 (the declared {@code subjectAnchor} input property on {@code search_artifacts}) and by
     * feature 407 (the declared {@code groupBy} input property on {@code search_artifacts}), each
     * change to the {@code tools/list} bytes proved to be the whole delta. See the class javadoc.
     *
     * <p>Feature 368 Phase-1 value, for the record: {@code 610cb4a0f5b58762eee0a474b8a4e5ddd16a107b79e851bced848a7e3cc19cb0};
     * feature 384's value: {@code ef2c98b2a2cd7ae172662d796836f4c7294c1e5947c7866b85b273cdc95231f4};
     * feature 389's: {@code 6a079e6601b8742306b1c2fe2885e166d9eeb3fc8666b1dc25023dbd1841cfd0}; feature
     * 392's: {@code 4974eb35245087bbbd28692d13e2241399adf273b64ddbe74b07c12705348f69}; feature 395's:
     * {@code efc43cfe56a3bf0d6d6acb58ce0e564d2ba13a4f85ca7abe608c445a19b24772}; feature 402's:
     * {@code 38a1edc0145df4a7ad66c2d137c623abb3f4b9b179c343b6cb56b170802f9223}. Feature 407's move is the
     * 68-byte {@code "groupBy":{"type":"string","enum":["none","file"],"default":"none"}} property and
     * nothing else: swapping master's {@code search_artifacts.schema.json} back into the 407 jar restores
     * 402's digest exactly ({@code specs/407-search-page-group-by-file/evidence/stdout-purity.md}).
     * Feature 416 adds one 462-byte encoded guidance line to {@code initialize.instructions}. Removing
     * just those bytes from a clean shaded build restores 407's stdout exactly; that value is
     * {@code 3dfebf2de8e51d3f86d098d7e63256b2e48555a5dc9c0e124d4280c0ef58d9ad}. Feature 446 changes the
     * {@code search_artifacts} tool sentence's paging clause from "continue with pageInfo.cursor" to
     * "repeat the call with pageInfo.cursor" (+7 bytes, one occurrence in the served stream). Replacing
     * that one occurrence back in the stream captured from the clean-verify shaded jar restores the
     * previous value exactly ({@code specs/446-search-continuation-replay/evidence/stdout-purity.md}).
     * Feature 490 declares one input property on {@code impact},
     * {@code "includeImportOnly":{"type":"boolean","default":false}} (+55 bytes with its comma; the served
     * catalog strips descriptions, so the two edited descriptions do not reach the stream). Swapping the
     * merge-base {@code impact.schema.json} into the clean-build shaded jar restores the previous value,
     * {@code f38fad4506c402a30546e085cb3a23ec7f7412c9f852e454af367dc5190c6e9f}, exactly
     * ({@code specs/490-references-type-link/evidence/stdout-purity.md}).
     * Feature 496 (check_facts v2) changes the {@code check_facts} element of {@code tools/list} only: the tool
     * sentence (+ witness path, nearest real names) and the {@code exists} predicate token (+14 bytes net). The
     * stream captured from the clean-verify shaded jar equals the merge-base jar's stream outside that one element,
     * and splicing the merge-base element back in restores the previous value,
     * {@code 68a634bd34dca602b8ef442ab5b7ed41770ce2cbf72a3c61323000a9616d62bd}, exactly
     * ({@code specs/496-check-facts-witness-candidates/evidence/stdout-purity.md}).
     * Feature 483 Stage 2 flips {@code search_artifacts.subjectAnchor}'s declared default: the one
     * occurrence of {@code "subjectAnchor":{"type":"boolean","default":true}} in the served stream,
     * replaced by its {@code false} form, hashes to the previous value
     * {@code 3b35f6b471f086248b3216fd455e59f3ad4f982e8af6fa6e556ba04f57085b6e} exactly
     * ({@code specs/483-named-subject-anchor/evidence/stdout-purity.md}).
     * Feature 506 declares one input property on {@code search_artifacts},
     * {@code ,"docSink":{"type":"boolean","default":false}} (+45 bytes; descriptions are stripped). Removing that
     * one fragment from the stream of the clean-build shaded jar restores the previous value
     * {@code 92ec4fc1248a92c73478be152fc5da83757767fbee2ce794d425e547519c79a4} exactly
     * ({@code specs/506-doc-sink-below-code/evidence/stdout-purity.md}).
     * Feature 508 declares one input property on {@code search_artifacts},
     * {@code ,"bm25Tail":{"type":"boolean","default":false}} (+46 bytes). Removing that one fragment restores
     * the previous value {@code 2a86a6e001759104ee3aee319995e65d8a9a789d4168a2446e3b1247c9ae3985} exactly
     * ({@code specs/508-multi-token-bm25-tail/evidence/stdout-purity.md}).
     * Feature 531 declares five input properties on {@code impact} (artifactIds, seedsFromDiff, baseRef, headRef,
     * diffPaths; +193 bytes). The clean-verify jar's stream equals the merge-base jar's outside the {@code impact}
     * element, and splicing the merge-base element back in restores the previous value
     * {@code 149add0cb7507dd46e3ac8422e198f83d0c1dc12c51ecb3d862b18ea80f371c2} exactly
     * ({@code specs/531-impact-from-diff/evidence/stdout-purity.md}).
     * Feature 547 declares {@code callerTargets} on resolve_symbol (+35 bytes). Removing the sole
     * {@code ,"callerTargets":{"type":"boolean"}} from the unbound exchange restores
     * {@code 2cd70e6e913e3c7243ea6856e34e4dabc706bc083d31e8656ebb13dd1b6c1f08} exactly
     * ({@code specs/547-caller-target-disambiguation/quickstart.md}).
     * Feature 553 adds the bounded callerPage string (+47 bytes). Removing that sole property
     * restores the previous SHA-256 6359efc2561ae8a747932a46fc4e52dfbc6a183fd185ea7b2ffda193f4b7522e
     * exactly. See specs/553-caller-declaration-pagination/quickstart.md.
     */
    private static final String PHASE_1_BASELINE_STDOUT_SHA256 =
            "e33161169cb4d9e4daf3930679686d99dadf21d8aec7d6c0863d9dd7c565b1b2";

    @TempDir
    Path tmp;

    private static String sha256(String content) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private static Path cannedInput() throws IOException {
        Path input = DistributionTestRepository.repoRoot()
                .resolve("retrieval-distribution/src/test/resources/public-inputs/canned-serve-input.txt");
        assertThat(Files.isRegularFile(input)).as("the canned exchange: %s", input).isTrue();
        return input;
    }

    private SubprocessRunner.Result serve(List<String> jvmFlags, String label) throws Exception {
        Path workingDir = Files.createDirectories(tmp.resolve("unbound-" + label));
        assertThat(Files.list(workingDir).toList())
                .as("M1: the working directory must be fresh and carry no .effective-retrieval/").isEmpty();
        return SubprocessRunner.run(
                SubprocessRunner.resolveJavaLauncher(),
                SubprocessRunner.resolveShadedJar(Path.of(System.getProperty("distribution.target.dir"))),
                jvmFlags, Map.of(), cannedInput(), workingDir,
                tmp.resolve(label + ".out"), tmp.resolve(label + ".err"), "serve");
    }

    @Test
    void bothServeArmsAreByteIdenticalToEachOtherAndToThePhase1Baseline() throws Exception {
        SubprocessRunner.Result unflagged = serve(List.of(), "unflagged");
        SubprocessRunner.Result flagged = serve(
                List.of("-XX:+UseCompactObjectHeaders", "-XX:+UseStringDeduplication"), "flagged");

        assertThat(unflagged.exitCode()).isZero();
        assertThat(flagged.exitCode()).isZero();
        assertThat(sha256(flagged.stdout()))
                .as("SC-006(b): the two arms' stdout byte streams are identical")
                .isEqualTo(sha256(unflagged.stdout()));
        assertThat(sha256(unflagged.stdout()))
                .as("M4: and BOTH equal the Phase-1 baseline taken on the gate-free tree — the only "
                        + "comparand that can see an UNCONDITIONAL stdout write")
                .isEqualTo(PHASE_1_BASELINE_STDOUT_SHA256);
        assertThat(unflagged.stdout().length())
                .as("and the exchange actually happened: two empty streams are also identical")
                .isGreaterThan(1000);
    }

    @Test
    void theUnflaggedArmSpeaksOnStderrAndTheFlaggedArmDoesNot() throws Exception {
        SubprocessRunner.Result unflagged = serve(List.of(), "speaks");
        // -Xmx5g is REQUIRED, not decoration: this arm asserts the ABSENCE of every er.jvm. line, and
        // `subprocess.jvm.args` carries no heap term, so without it the child inherits the host's
        // ergonomic heap and the advisory fires on any machine or container under 16 GiB (measured:
        // -XX:MaxRAM=8g -> MaxHeapSize 2 GiB -> FAIL; -XX:MaxRAM=16g -> exactly 4 GiB -> passes only
        // because the compare is strictly <). JvmLaunchMatrixIT's javadoc already states the rule and its
        // cells (v)/(vi) pin -Xmx; this arm was the one place inside the feature that did not.
        SubprocessRunner.Result flagged = serve(
                List.of("-XX:+UseCompactObjectHeaders", "-XX:+UseStringDeduplication", "-Xmx5g"), "silent");

        assertThat(unflagged.stderr())
                .as("SC-006(b): the gate speaks on the arm whose flags are missing — otherwise the digest "
                        + "equality above would be passing on a gate that never ran")
                .contains("er.jvm.flag-absent")
                .contains("UseCompactObjectHeaders")
                .contains("UseStringDeduplication");
        assertThat(unflagged.stderr())
                .as("SERVE's remedy text names the MCP client config, not index.sh (sabotage x)")
                .contains("MCP client config").doesNotContain("./index.sh");
        assertThat(flagged.stderr())
                .as("FR-006 / G6: and it is silent when both flags are satisfied at VM_CREATION")
                .doesNotContain("er.jvm.");
    }
}
