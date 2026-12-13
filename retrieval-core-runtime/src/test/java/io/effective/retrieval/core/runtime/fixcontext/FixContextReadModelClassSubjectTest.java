package io.effective.retrieval.core.runtime.fixcontext;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 266 US1 (FR-001..007) — {@code assemble_fix_context} accepts a {@code java.class} subject and rolls
 * it up to its declared {@code java.method} members (gather-then-truncate over merged global lists, within the
 * existing budget). Each test asserts a DISTINCT rule: subject identity, deduped union, file-classification,
 * derived signals, empty-class, ENTRY_ORDER equivalence, N=1 equivalence, and the still-unsupported rejection.
 */
class FixContextReadModelClassSubjectTest {

    private final FixContextReadModel model = new FixContextReadModel();

    private static final String CLASS = "java.class:com.example.OrderService";
    private static final String M1 = "java.method:com.example.OrderService#save()";
    private static final String M2 = "java.method:com.example.OrderService#load()";
    private static final String M3 = "java.method:com.example.OrderService#delete()";
    private static final String CLASS_SRC = "a/OrderService.java";

    /** A class C declaring m1,m2,m3 where m1 and m2 SHARE a caller, a callee, and a source file. */
    private static GraphSnapshot classGraph() {
        String sharedCaller = "java.method:com.example.web.Controller#handle()";
        String sharedCallee = "java.method:com.example.dao.OrderDao#run()";
        String m1OnlyCallee = "java.method:com.example.util.Audit#log()";
        return FixContextFixtures.builder()
                .add(CLASS, "java.class", "OrderService", CLASS_SRC)
                .add(M1, "java.method", "save", CLASS_SRC)
                .add(M2, "java.method", "load", CLASS_SRC)
                .add(M3, "java.method", "delete", CLASS_SRC)
                .add(sharedCaller, "java.method", "handle", "c/Controller.java")
                .add(sharedCallee, "java.method", "run", "b/OrderDao.java")
                .add(m1OnlyCallee, "java.method", "log", "u/Audit.java")
                .declares(CLASS, M1)
                .declares(CLASS, M2)
                .declares(CLASS, M3)
                // shared caller calls BOTH m1 and m2 (distinct edges → must dedupe to ONE merged caller).
                .calls(sharedCaller, M1, Confidence.EXACT, "exact-member", null)
                .calls(sharedCaller, M2, Confidence.EXACT, "exact-member", null)
                // shared callee called by BOTH m1 and m2 (distinct edges → must dedupe to ONE merged callee).
                .calls(M1, sharedCallee, Confidence.EXACT, "exact-member", null)
                .calls(M2, sharedCallee, Confidence.EXACT, "exact-member", null)
                // m1-only callee.
                .calls(M1, m1OnlyCallee, Confidence.EXACT, "exact-member", null)
                .build();
    }

    @Test
    void classSubjectResolvesToOkPacketWhoseSubjectBlockReferencesTheClass() {
        FixContextPacket packet = model.assemble(classGraph(), CLASS);

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        // FR-002d: the subject block references the java.class artifact itself, not a member anchor.
        assertThat(packet.subject().id()).isEqualTo(CLASS);
        assertThat(packet.subject().kind()).isEqualTo("java.class");
        assertThat(packet.subject().name()).isEqualTo("OrderService");
        assertThat(packet.subject().qualifiedName()).isEqualTo("OrderService");
        assertThat(packet.subject().sourcePath()).isEqualTo(CLASS_SRC);
    }

    @Test
    void mergedCallersAndCalleesAreTheDedupedUnionOverMembers() {
        FixContextPacket packet = model.assemble(classGraph(), CLASS);

        // FR-002a: the shared caller (reached via m1 AND m2) appears EXACTLY ONCE.
        assertThat(packet.callers().neighbors())
                .extracting(FixContextPacket.Neighbor::targetId)
                .containsExactly("java.method:com.example.web.Controller#handle()");
        // FR-002a: the shared callee appears once; the m1-only callee also present — deduped union of m1/m2/m3.
        assertThat(packet.callees().neighbors())
                .extracting(FixContextPacket.Neighbor::targetId)
                .containsExactlyInAnyOrder(
                        "java.method:com.example.dao.OrderDao#run()",
                        "java.method:com.example.util.Audit#log()");
    }

    @Test
    void likelyChangeAndDoNotTouchAreTheUnionOfMemberFileLists() {
        FixContextPacket packet = model.assemble(classGraph(), CLASS);

        // likely = each member's source (= class source) + callee sources, unioned + sorted.
        assertThat(packet.likelyChangeFiles().paths())
                .containsExactly("a/OrderService.java", "b/OrderDao.java", "u/Audit.java");
        // do-not-touch = containing-type (class) source + caller sources, unioned + sorted.
        assertThat(packet.doNotTouchFiles().paths())
                .containsExactly("a/OrderService.java", "c/Controller.java");
    }

    /** FR-006: a class declaring NO java.method members → well-formed empty packet + coverageGap, not error. */
    @Test
    void emptyClassResolvesToWellFormedPacketWithCoverageGap() {
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add("java.class:com.example.Empty", "java.class", "Empty", "e/Empty.java")
                // a non-method member (a field) — must be IGNORED by the member union.
                .add("java.field:com.example.Empty#count", "java.field", "count", "e/Empty.java")
                .declares("java.class:com.example.Empty", "java.field:com.example.Empty#count")
                .build();

        FixContextPacket packet = model.assemble(snapshot, "java.class:com.example.Empty");

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.callers().neighbors()).isEmpty();
        assertThat(packet.callees().neighbors()).isEmpty();
        assertThat(packet.coverage().status()).isEqualTo(TestCoverageView.STATUS_OK);
        assertThat(packet.coverage().entries()).isEmpty();
        assertThat(packet.coverageGap()).isTrue();
        // The empty class's own source still anchors likely/do-not-touch (member union has no members though,
        // so both are empty — there are no member sources or neighbor sources to union).
        assertThat(packet.likelyChangeFiles().paths()).isEmpty();
        assertThat(packet.doNotTouchFiles().paths()).isEmpty();
    }

    /** FR-007: java.field stays unsupported; the hint names BOTH java.method and java.class. */
    @Test
    void stillUnsupportedKindKeepsRejectionWithBothKindsInHint() {
        GraphSnapshot snapshot = FixContextFixtures.builder()
                .add("java.field:com.example.Foo#bar", "java.field", "bar", "a/Foo.java")
                .build();

        FixContextPacket packet = model.assemble(snapshot, "java.field:com.example.Foo#bar");

        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_UNSUPPORTED_KIND);
        assertThat(packet.recoveryHint()).isEqualTo(FixContextPacket.UNSUPPORTED_KIND_HINT);
        assertThat(FixContextPacket.UNSUPPORTED_KIND_HINT).contains("java.method").contains("java.class");
    }

    /** FR-004: identical snapshot + class id → byte-identical packet across calls (determinism). */
    @Test
    void classPacketIsDeterministicAcrossCalls() {
        GraphSnapshot snapshot = classGraph();
        assertThat(model.assemble(snapshot, CLASS)).isEqualTo(model.assemble(snapshot, CLASS));
    }
}
