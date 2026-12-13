package io.effective.retrieval.plugin.java;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 490 (T010, research R8): the tier refactor of {@link JavaCallResolver#resolveType} must not move a
 * single calls candidate or recorded key, and {@link JavaCallResolver#resolveTypeTiered} must name the tier
 * that decided. The candidate and key literals below were captured by resolving {@link TieredParityRows} through
 * {@code resolveType} on the merge-base build (274a804a8), before {@code resolveTypeTiered} existed; the
 * existing 468/471/476 resolver tests still pin their own fixtures unchanged.
 */
class JavaCallResolverTieredParityTest {

    private record Pin(List<String> candidates, List<String> keys) {
    }

    /** Merge-base output of {@code resolveType}, per body-mode row. */
    private static final Map<String, Pin> MERGE_BASE = Map.ofEntries(
            Map.entry("FQN",
                    new Pin(List.of("com.acme.a.Target"),
                            List.of("type:com.acme.a.Target"))),
            Map.entry("body: own member type is in scope",
                    new Pin(List.of("com.acme.a.Child.Own"),
                            List.of("type:com.acme.a.Child.Own", "type:com.acme.a.Own", "simpleName:Own"))),
            Map.entry("enclosing member type",
                    new Pin(List.of("com.acme.a.Outer.Inner"),
                            List.of("type:com.acme.a.Outer.Inner", "type:com.acme.a.Inner", "simpleName:Inner"))),
            Map.entry("external single import shadows a project homonym",
                    new Pin(List.of(),
                            List.of("type:com.acme.q.Caller.List", "type:java.util.List", "type:com.acme.q.List", "simpleName:List"))),
            Map.entry("external-looking FQN",
                    new Pin(List.of(),
                            List.of("type:java.util.Map"))),
            Map.entry("fallback by simple name",
                    new Pin(List.of("com.acme.z.Lonely"),
                            List.of("type:com.acme.q.Caller.Lonely", "type:com.acme.q.Lonely", "simpleName:Lonely"))),
            Map.entry("fallback with two homonyms",
                    new Pin(List.of("com.acme.b.Dup", "com.acme.c.Dup"),
                            List.of("type:com.acme.q.Caller.Dup", "type:com.acme.q.Dup", "simpleName:Dup"))),
            Map.entry("generic arguments are erased",
                    new Pin(List.of("com.acme.a.Target"),
                            List.of("type:com.acme.q.Caller.Target", "type:com.acme.a.Target", "type:com.acme.q.Target", "simpleName:Target"))),
            Map.entry("inherited member type",
                    new Pin(List.of("com.acme.a.Base.Nested"),
                            List.of("type:com.acme.a.Child.Nested", "supers:com.acme.a.Child=fa1c6b223a2386f0", "type:com.acme.a.Base", "simpleName:Base", "type:com.acme.a.Base.Nested", "tvis:com.acme.a.Base.Nested=public", "tkind:com.acme.a.Base=java.class", "type:com.acme.a.Nested", "simpleName:Nested"))),
            Map.entry("java.lang shadows a project homonym",
                    new Pin(List.of(),
                            List.of("type:com.acme.q.Caller.String", "type:com.acme.q.String", "simpleName:String"))),
            Map.entry("nothing",
                    new Pin(List.of(),
                            List.of("type:com.acme.q.Caller.Nowhere", "type:com.acme.q.Nowhere", "simpleName:Nowhere"))),
            Map.entry("on-demand x1",
                    new Pin(List.of("com.acme.a.Target"),
                            List.of("type:com.acme.q.Caller.Target", "type:com.acme.q.Target", "type:com.acme.a.Target", "simpleName:Target"))),
            Map.entry("on-demand x2",
                    new Pin(List.of("com.acme.b.Dup", "com.acme.c.Dup"),
                            List.of("type:com.acme.q.Caller.Dup", "type:com.acme.q.Dup", "type:com.acme.b.Dup", "type:com.acme.c.Dup", "simpleName:Dup"))),
            Map.entry("partial through a single import",
                    new Pin(List.of("com.acme.a.Outer.Inner"),
                            List.of("type:Outer.Inner", "type:com.acme.q.Caller.Outer", "type:com.acme.a.Outer", "type:com.acme.q.Outer", "simpleName:Outer", "type:com.acme.a.Outer.Inner"))),
            Map.entry("partial with an unknown holder keeps the erased name",
                    new Pin(List.of("Missing.Inner"),
                            List.of("type:Missing.Inner", "type:com.acme.q.Caller.Missing", "type:com.acme.q.Missing", "simpleName:Missing"))),
            Map.entry("primitive",
                    new Pin(List.of(),
                            List.of())),
            Map.entry("qualified miss keeps the erased name",
                    new Pin(List.of("acme.q.Missing"),
                            List.of("type:acme.q.Missing", "type:com.acme.q.Caller.acme", "type:com.acme.q.acme", "simpleName:acme"))),
            Map.entry("same package",
                    new Pin(List.of("com.acme.a.Target"),
                            List.of("type:com.acme.a.Caller.Target", "type:com.acme.a.Target", "simpleName:Target"))),
            Map.entry("single import",
                    new Pin(List.of("com.acme.a.Target"),
                            List.of("type:com.acme.q.Caller.Target", "type:com.acme.a.Target", "type:com.acme.q.Target", "simpleName:Target"))));

    static Stream<TieredParityRows.Row> rows() {
        return TieredParityRows.rows().stream();
    }

    static Stream<TieredParityRows.Row> bodyRows() {
        return rows().filter(row -> !row.header());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("bodyRows")
    void resolveTypeIsByteIdenticalToTheMergeBase(TieredParityRows.Row row) {
        JavaCallResolver resolver = TieredParityRows.resolver();
        List<String> keys = new ArrayList<>();
        List<String> candidates = resolver.resolveType(row.name(), TieredParityRows.context(row.scope()), keys::add);
        Pin pin = MERGE_BASE.get(row.label());
        assertThat(pin).as("a merge-base pin exists for %s", row.label()).isNotNull();
        assertThat(candidates).as("candidates for %s", row.label()).containsExactlyElementsOf(pin.candidates());
        assertThat(keys).as("recorded keys, in order, for %s", row.label()).containsExactlyElementsOf(pin.keys());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void tieredNamesTheDecidingTier(TieredParityRows.Row row) {
        JavaCallResolver resolver = TieredParityRows.resolver();
        JavaCallResolver.TypeResolution resolution = resolver.resolveTypeTiered(row.name(),
                TieredParityRows.context(row.scope()), key -> { }, row.header());
        assertThat(resolution.tier()).as(row.label()).isEqualTo(JavaCallResolver.Tier.valueOf(row.tier()));
        if (!row.header()) {
            assertThat(resolution.candidates()).as("body mode = resolveType for %s", row.label())
                    .containsExactlyElementsOf(MERGE_BASE.get(row.label()).candidates());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void headerModeRecordsASupersetOfBodyModeKeys(TieredParityRows.Row row) {
        JavaCallResolver resolver = TieredParityRows.resolver();
        List<String> body = new ArrayList<>();
        List<String> header = new ArrayList<>();
        resolver.resolveTypeTiered(row.name(), TieredParityRows.context(row.scope()), body::add, false);
        resolver.resolveTypeTiered(row.name(), TieredParityRows.context(row.scope()), header::add, true);
        assertThat(header).as("header mode skips no probe for %s", row.label()).containsAll(body);
    }

    @Test
    void everyBodyRowHasAPinAndNoPinIsOrphaned() {
        assertThat(bodyRows().map(TieredParityRows.Row::label).toList())
                .containsExactlyInAnyOrderElementsOf(MERGE_BASE.keySet());
    }

    @Test
    void aPartiallyQualifiedNameKeepsAFallbackOrOnDemandHoldersTier() {
        JavaCallResolver resolver = TieredParityRows.resolver();
        // Outer is reachable only by the project-wide fallback from com.acme.q: calls still links Outer.Inner,
        // references_type must refuse it, so the tier says FALLBACK, not PARTIAL.
        JavaCallResolver.FileContext fallbackOnly = TieredParityRows.context(
                new TieredParityRows.Scope("com.acme.q", List.of(), List.of(), "com.acme.q.Caller"));
        assertThat(resolver.resolveTypeTiered("Outer.Inner", fallbackOnly, key -> { }, false))
                .isEqualTo(new JavaCallResolver.TypeResolution(List.of("com.acme.a.Outer.Inner"),
                        JavaCallResolver.Tier.FALLBACK));
        assertThat(resolver.resolveType("Outer.Inner", fallbackOnly, key -> { })).containsExactly("com.acme.a.Outer.Inner");
        // Through a single on-demand import the holder is inferred, and so is the member type.
        JavaCallResolver.FileContext onDemand = TieredParityRows.context(
                new TieredParityRows.Scope("com.acme.q", List.of(), List.of("com.acme.a"), "com.acme.q.Caller"));
        assertThat(resolver.resolveTypeTiered("Outer.Inner", onDemand, key -> { }, false).tier())
                .isEqualTo(JavaCallResolver.Tier.ON_DEMAND);
    }

    @Test
    void headerModeChangesTheAnswerOnlyForTheDeclaringTypesOwnMembers() {
        JavaCallResolver resolver = TieredParityRows.resolver();
        JavaCallResolver.FileContext child = TieredParityRows.context(
                new TieredParityRows.Scope("com.acme.a", List.of(), List.of(), "com.acme.a.Child"));
        assertThat(resolver.resolveTypeTiered("Own", child, key -> { }, false).candidates())
                .containsExactly("com.acme.a.Child.Own");
        // In the header the own member is reached only by the project-wide fallback, which references_type refuses.
        assertThat(resolver.resolveTypeTiered("Own", child, key -> { }, true))
                .isEqualTo(new JavaCallResolver.TypeResolution(List.of("com.acme.a.Child.Own"),
                        JavaCallResolver.Tier.FALLBACK));
    }
}
