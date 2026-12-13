package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.AnnotatedClass;
import com.fasterxml.jackson.databind.introspect.JacksonAnnotationIntrospector;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Feature 498 T013 (TQ-008, plan D4, research R4). The packer measures candidates with the wire serializer, so 498's
 * smaller rows can change what it keeps. This test makes the change observable instead of assumed:
 *
 * <ul>
 *   <li><b>Head decisions</b> — the real packer and the real {@link RelatedPacketFinalizer}.</li>
 *   <li><b>Pre-498 decisions</b> — the SAME packer with a last finalizer step that pads each candidate with a
 *       diagnostic note to exactly the size the merge-base serializer gave it (records with no class-level
 *       inclusion, explicit nulls and empty lists, map components unserialized by {@code compact}; only
 *       {@code DiagnosticNote.omittedSurfaces} and {@code completeness} were NON_NULL at 741142174). The
 *       padding is stripped before comparing. The pre-498 size model is itself checked: projecting it through
 *       {@link Packet498Projection} must give the head bytes.</li>
 * </ul>
 *
 * <p>Over a byte sweep the fixtures must exhibit each decision flip the plan names — a primary reservation that
 * only head can afford, a reserved endpoint that sits at a different rank, rows kept at the expense of paths or
 * evidence — and every head packet at every limit must keep {@code summary}, {@code omitted} and the counted
 * {@code related.change_surface_omitted} note equal to its contents, within {@code maxResponseSize}.
 */
class RelatedContextPackerEconomyTest {

    private static final String PAD = "test.pre498_padding";

    /** The merge-base serializer: no class-level inclusion; only the two NON_NULL members that 741142174 had. */
    private static final ObjectMapper PRE_498 = new ObjectMapper().setAnnotationIntrospector(
            new JacksonAnnotationIntrospector() {
                @Override
                public JsonInclude.Value findPropertyInclusion(Annotated a) {
                    if (a instanceof AnnotatedClass) {
                        return JsonInclude.Value.empty();
                    }
                    return Set.of("omittedSurfaces", "completeness").contains(a.getName())
                            ? super.findPropertyInclusion(a) : JsonInclude.Value.empty();
                }

                @Override
                public Object findSerializer(Annotated a) {
                    Object s = super.findSerializer(a);
                    return s == CompactValueSerializer.class ? null : s;
                }
            });

    static int headBytes(RelatedContextResponse p) {
        return ResponseJson.toJson(p).getBytes(StandardCharsets.UTF_8).length;
    }

    static String preJson(RelatedContextResponse p) {
        try {
            return PRE_498.writeValueAsString(p);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static RelatedContextResponse withDiagnostics(RelatedContextResponse p, List<DiagnosticNote> d) {
        return new RelatedContextResponse(p.prompt(), p.interpretedIntent(), p.intentConfidence(), p.intentEvidence(),
                p.generationId(), p.snapshotId(), p.freshness(), p.summary(), p.completeness(), p.rankedResources(),
                p.relationshipPaths(), p.evidencePacket(), p.uncertainty(), p.followUpHints(), p.omitted(), d);
    }

    private static RelatedContextResponse padded(RelatedContextResponse p, int n) {
        List<DiagnosticNote> d = new ArrayList<>(p.diagnostics());
        d.add(DiagnosticNote.info(PAD, "x".repeat(n)));
        return withDiagnostics(p, d);
    }

    /** Pads a candidate so the packer's own measurement equals its pre-498 size. */
    static final UnaryOperator<RelatedContextResponse> TO_PRE_498_SIZE = p -> {
        int target = preJson(p).getBytes(StandardCharsets.UTF_8).length;
        int one = headBytes(padded(p, 1));
        int n = target - one + 1;
        if (n < 1) {
            throw new IllegalStateException("pre-498 size " + target + " is below the padding floor " + one);
        }
        RelatedContextResponse out = padded(p, n);
        if (headBytes(out) != target) {
            throw new IllegalStateException("padding missed: " + headBytes(out) + " != " + target);
        }
        return out;
    };

    static RelatedContextResponse unpad(RelatedContextResponse p) {
        return withDiagnostics(p, p.diagnostics().stream().filter(n -> !PAD.equals(n.code())).toList());
    }

    // ---- fixture: six method rows, sparse metadata (null qualifiedName/role, no source path), two paths ----

    private static RankedResource row(int rank, String id) {
        return new RankedResource(rank, id, "java.method", id, null, "root", "java-source", 1000 - rank,
                "secondary", null, List.of("why " + id), null, List.of("e-" + id), List.of(), null);
    }

    private static EvidenceRecord evidence(String id) {
        return new EvidenceRecord("e-" + id, id, null, null, null, "declares " + id, "EXACT", "java-source", null,
                null);
    }

    private static RelationshipPath path(String from, String to) {
        PathHop hop = new PathHop(from, "calls", to, "EXACT", List.of("e-" + to));
        return new RelationshipPath(from, to, List.of(hop), "calls " + from + "->" + to, 1, Map.of("EXACT", 1));
    }

    static RelatedContextResponse full(int rows, int endpoint) {
        List<RankedResource> rs = new ArrayList<>();
        List<EvidenceRecord> ev = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            rs.add(row(i + 1, "m" + i));
            ev.add(evidence("m" + i));
        }
        List<RelationshipPath> paths = List.of(path("m0", "m" + endpoint), path("m1", "m2"));
        return new RelatedContextResponse("safely change m0", "modify", "high", List.of("explicit:modify"),
                "graph-1", "index:artifacts-1:graph-1", "FRESH",
                RelatedContextSummary.compact("modify", rows, paths.size(), ev.size()), null, rs, paths, ev,
                List.of(), List.of(), OmittedAccount.none(), List.of());
    }

    static final RelatedPacketFinalizer FINALIZER =
            new RelatedPacketFinalizer(true, NegativeClaimPosture.OPEN, List.of(), List.of());

    @Test
    void thePre498SizeModelProjectsToTheHeadBytes() {
        for (int rows = 5; rows <= 8; rows++) {
            RelatedContextResponse p = FINALIZER.apply(full(rows, 4));
            assertThat(Packet498Projection.apply(preJson(p))).isEqualTo(ResponseJson.toJson(p));
            assertThat(preJson(p).length()).isGreaterThan(ResponseJson.toJson(p).length());
        }
    }

    /** One limit: the head packet and the packet the merge-base sizes would have produced. */
    record Pair(int limit, RelatedContextResponse head, RelatedContextResponse pre) {
        int headRank(String id) {
            return rank(head, id);
        }

        int preRank(String id) {
            return rank(pre, id);
        }

        private static int rank(RelatedContextResponse p, String id) {
            return p.rankedResources().stream().filter(r -> r.artifactId().equals(id)).mapToInt(RankedResource::rank)
                    .findFirst().orElse(-1);
        }

        boolean headHasPath(String from, String to) {
            return has(head, from, to);
        }

        boolean preHasPath(String from, String to) {
            return has(pre, from, to);
        }

        private static boolean has(RelatedContextResponse p, String from, String to) {
            return p.relationshipPaths().stream().anyMatch(x -> x.sourceId().equals(from) && x.targetId().equals(to));
        }
    }

    static final RelatedContextResponse FULL = full(6, 4);

    static List<Pair> sweep() {
        RelatedContextPacker packer = new RelatedContextPacker();
        int top = headBytes(FINALIZER.apply(FULL)) + 1;
        List<Pair> out = new ArrayList<>();
        for (int limit = 300; limit <= top; limit++) {
            out.add(new Pair(limit, packer.pack(FULL, limit, FINALIZER),
                    unpad(packer.pack(FULL, limit, FINALIZER.andThen(TO_PRE_498_SIZE)::apply))));
        }
        return out;
    }

    static final List<Pair> SWEEP = sweep();

    @Test
    void aPrimaryReservationOnlyTheSmallerRowsCanAffordIsTaken() {
        // e.g. 1,695 bytes: head serves {m0, m4} + the m0→m4 path (m4 repositioned to rank 2); pre-498 sizes leave
        // only the seed, no path.
        assertThat(SWEEP).anySatisfy(p -> {
            assertThat(p.headHasPath("m0", "m4")).isTrue();
            assertThat(p.preHasPath("m0", "m4")).isFalse();
            assertThat(p.pre.relationshipPaths()).isEmpty();
        });
        // and that only head CAN: wherever pre-498 reserved the path, head did too (no regression)
        assertThat(SWEEP).allSatisfy(p -> {
            if (p.preHasPath("m0", "m4")) {
                assertThat(p.headHasPath("m0", "m4")).as("limit %d", p.limit).isTrue();
            }
        });
    }

    @Test
    void theReservedEndpointSitsAtADifferentRankBecauseMoreRowsFitAheadOfIt() {
        // e.g. 2,580 bytes: head keeps m0..m4, so the endpoint m4 is at its own rank 5; pre-498 kept m0, m1 and
        // moved m4 up to rank 3 (RelatedContextPacker.select repositions a reserved endpoint past the cut).
        assertThat(SWEEP).anySatisfy(p -> {
            assertThat(p.headRank("m4")).isEqualTo(5);
            assertThat(p.preRank("m4")).isPositive().isLessThan(5);
            assertThat(p.headHasPath("m0", "m4")).isTrue();
            assertThat(p.preHasPath("m0", "m4")).isTrue();
        });
    }

    @Test
    void extraRowsCompeteWithTheSecondPathAndItsEvidence() {
        // e.g. 2,555 bytes: head prefers five rows and one path over four rows and two paths (row-first search);
        // pre-498 sizes afford neither — two rows. The rows the smaller serializer bought displaced a path.
        assertThat(SWEEP).anySatisfy(p -> {
            assertThat(p.head.rankedResources().size()).isGreaterThan(p.pre.rankedResources().size());
            assertThat(p.head.relationshipPaths().size()).isLessThan(FULL.relationshipPaths().size());
            assertThat(p.head.evidencePacket().size()).isGreaterThan(p.pre.evidencePacket().size());
        });
        // and a smaller limit (e.g. 2,480) holds the four-row, two-path packet: the trade is real, not a fixture
        // where the second path never fits
        assertThat(SWEEP).anySatisfy(p -> {
            assertThat(p.head.relationshipPaths()).hasSize(2);
            assertThat(p.head.rankedResources()).hasSize(4);
        });
    }

    @Test
    void everyHeadPacketsSummaryOmittedAndCountedNoteEqualItsContentsWithinTheLimit() {
        int floor = headBytes(FINALIZER.apply(new RelatedContextPacker().pack(FULL, 1, FINALIZER)));
        int fullHops = FULL.relationshipPaths().stream().mapToInt(x -> x.path().size()).sum();
        for (Pair pair : SWEEP) {
            RelatedContextResponse p = pair.head;
            int rows = p.rankedResources().size();
            int paths = p.relationshipPaths().size();
            int ev = p.evidencePacket().size();
            int hops = p.relationshipPaths().stream().mapToInt(x -> x.path().size()).sum();
            assertThat(p.summary().deterministic()).as("limit %d summary", pair.limit)
                    .isEqualTo(RelatedContextSummary.compact("modify", rows, paths, ev).deterministic());
            OmittedAccount o = p.omitted();
            assertThat(List.of(o.resources(), o.links(), o.evidence(), o.paths())).as("limit %d omitted", pair.limit)
                    .containsExactly(FULL.rankedResources().size() - rows, fullHops - hops,
                            FULL.evidencePacket().size() - ev, FULL.relationshipPaths().size() - paths);
            boolean cut = rows < FULL.rankedResources().size() || paths < FULL.relationshipPaths().size();
            assertThat(RelatedContextPacker.SIZE_BOUND.equals(o.reason())).as("limit %d reason", pair.limit)
                    .isEqualTo(cut);
            List<DiagnosticNote> counted = p.diagnostics().stream()
                    .filter(n -> RelatedContextAssembler.CHANGE_SURFACE_OMITTED.equals(n.code())).toList();
            assertThat(counted).as("limit %d counted note", pair.limit).hasSize(1);
            assertThat(counted.getFirst().omittedSurfaces()).as("limit %d count", pair.limit).isEqualTo(rows);
            assertThat(counted.getFirst().message()).startsWith(rows + " method resource(s)");
            assertThat(p.diagnostics()).noneMatch(n -> PAD.equals(n.code()));
            if (pair.limit >= floor) {
                assertThat(headBytes(p)).as("limit %d bytes", pair.limit).isLessThanOrEqualTo(pair.limit);
            }
        }
    }
}
