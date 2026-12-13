package io.effective.retrieval.core.runtime.context;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 340 (ROADMAP #171) — cap-binding synthetic graphs for the metamorphic relations.
 *
 * <p>Helpers here are deliberately this class's own. {@code RelatedContextAssemblerBoundaryTest}'s
 * {@code art} / {@code calls} / {@code assembler} are {@code private}, so a sibling cannot call them
 * and a subclass cannot inherit them; {@code RelatedContextAssemblerTest} likewise carries its own
 * copies. Duplicating the shape is this package's convention and costs zero production LOC
 * (plan D-HELPERS).
 *
 * <p><b>The cap arithmetic, which every relation depends on.</b> {@code java.method} has a per-kind
 * cap of 12 ({@code RelatedExpansionPolicy:126}); seeds are inserted into {@code byId} before
 * {@code perKindCount} exists ({@code RelatedContextAssembler:280-284}), so they consume none of it.
 * Seed A contributes 8 callees and seed B another 8 — 16 eligible for 12 slots, so the cap binds and
 * the surviving membership depends on which seed is expanded first
 * ({@code RelatedContextAssembler:284-286}, {@code :383-388}).
 *
 * <p><b>Ids are the ordering lever.</b> {@code canonicalLinks} sorts a seed's outgoing links by
 * {@code (type, targetId)} ({@code :406-419}), so a {@code GraphSnapshot} double that merely
 * reorders {@code linksFrom} is re-sorted and would be a no-op sabotage. Arrival order is therefore
 * controlled by choosing target ids that sort early or late (plan D-ARRIVAL).
 *
 * <p><b>Injections hang off the overflow seed (B), never seed A.</b> With 8 + 8 against a cap of 12,
 * a "late-sorting" id on seed A is still admitted, because the cap has not filled while A is being
 * expanded. Injecting there would silently make the noise and monotonicity arms vacuous.
 */
final class MetamorphicFixtures {

    private MetamorphicFixtures() {
    }

    static final String GEN = "gen-340";

    /** The kind whose cap binds in every fixture here. Cap = 12. */
    static final String BOUND_KIND = "java.method";

    static final String SEED_A = "java.method:a.SeedA#run()";
    static final String SEED_B = "java.method:a.SeedB#run()";

    /**
     * Prompt for the assemble calls. Tokenised to {@code {trace, exactmatch, behaviour}} — tokens
     * shorter than 3 characters are dropped ({@code RelatedContextAssembler:674-684}). Only the
     * injected exact-match artifact's name contains one of these, so it is the only candidate that
     * gains a lexical contribution ({@code matchesToken}, {@code :535-539}).
     */
    static final String PROMPT = "trace exactmatch behaviour";

    /** Sorts before every {@code b1x} id, so it is admitted while cap slots remain. */
    static final String EXACT_MATCH_ADMITTED = "java.method:a.b05exactmatch#m()";

    /** Sorts after every {@code b1x} id, so the cap is full before it is reached. */
    static final String EXACT_MATCH_DELAYED = "java.method:a.bzzexactmatch#m()";

    /** Sorts after every {@code b1x} id — rejected at baseline. */
    static final String NOISE_REJECTED = "java.method:a.bzznoise#m()";

    /** Sorts before every {@code b1x} id — admitted, which is what {@code admitNoiseFirst} shows. */
    static final String NOISE_ADMITTED_FIRST = "java.method:a.b00noise#m()";

    /**
     * The base cap-binding graph: two seeds, 8 disjoint {@code java.method} callees each.
     *
     * @param extraOnSeedB optional additional callees hung off seed B (the overflow seed)
     */
    static GraphSnapshot capBindingGraph(String... extraOnSeedB) {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        artifacts.add(artifact(SEED_A, BOUND_KIND));
        artifacts.add(artifact(SEED_B, BOUND_KIND));
        int linkId = 0;
        for (String callee : seedACallees()) {
            artifacts.add(artifact(callee, BOUND_KIND));
            links.add(calls("l" + linkId++, SEED_A, callee));
        }
        for (String callee : seedBCallees()) {
            artifacts.add(artifact(callee, BOUND_KIND));
            links.add(calls("l" + linkId++, SEED_B, callee));
        }
        for (String extra : extraOnSeedB) {
            artifacts.add(artifact(extra, BOUND_KIND));
            links.add(calls("l" + linkId++, SEED_B, extra));
        }
        return new GraphSnapshotStore().build(GEN, GEN, artifacts, links);
    }

    /** Eight callees of seed A, ids chosen so they sort together and before seed B's. */
    static List<String> seedACallees() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            ids.add("java.method:a.a1" + i + "#m()");
        }
        return ids;
    }

    /** Eight callees of seed B, disjoint from seed A's — clause (ii) for MR-SEED-PERM. */
    static List<String> seedBCallees() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            ids.add("java.method:a.b1" + i + "#m()");
        }
        return ids;
    }

    /**
     * An assembler over {@code snapshot}. The seed-search port returns nothing on purpose: every
     * fixture supplies seeds through {@code RelatedContextRequest.seedArtifactIds}, which resolves
     * them by exact id in list order and skips search entirely
     * ({@code RelatedContextAssembler:171-180}). That is what makes seed permutation a pure
     * request-level input rather than a test double (plan D-SEEDS).
     */
    static RelatedContextAssembler assembler(GraphSnapshot snapshot) {
        return new RelatedContextAssembler(
                (q, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(List.of()),
                snapshot, null, new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH");
    }

    static Artifact artifact(String id, String kind) {
        Evidence ev = new Evidence("java-source", "src/x.java", 1, 2, "c", "declaration", Confidence.EXACT);
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, id, "summary", "", "src/x.java", Map.of(),
                "java-source", GEN, List.of(ev));
    }

    static Link calls(String n, String from, String to) {
        return new Link(n, from, to, "calls", Confidence.EXACT, "calls", Map.of(), "java-source", GEN,
                List.of(new Evidence("java-source", "src/x.java", 1, 1, "e", "calls", Confidence.EXACT)));
    }
}
