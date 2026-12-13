package io.effective.retrieval.tests.eval;

import java.util.List;

/**
 * Feature 117 (082+J) — the hand-labeled GROUND-TRUTH answer key for the synthetic callsite fixture.
 *
 * <p>Each entry encodes the IDEAL static call target the source code actually invokes — determined by
 * reading the fixture source, NOT by running the resolver. This is the human ground truth against
 * which the current resolver is scored (per category precision/recall). Where the current resolver is
 * coarser than ideal symbol resolution (inherited method, same-arity overload, generic base, static
 * import), the ground truth is still the ideal member, so the baseline precision/recall for that
 * category honestly records the resolver's gap (headroom for feature 089).
 *
 * <p>Labeling rules:
 * <ul>
 *   <li>{@code EMITS_LINK}: the resolver SHOULD emit a {@code calls}/constructor link whose target ends
 *       with {@code expectedTargetIdSuffix} (the ideal member).</li>
 *   <li>{@code NO_LINK_EXTERNAL} / {@code NO_LINK_UNRESOLVED}: the resolver SHOULD emit NO project-local
 *       link for this callsite (external receiver, or a receiver the resolver cannot type, e.g. a
 *       {@code var} local or an ambiguous simple name). {@code expectedTargetIdSuffix} is null.</li>
 * </ul>
 *
 * <p>CG2 (Feature 274): the feature-064 single-implementor interface redirect is RETIRED. The
 * single-implementor interface call now resolves to the INTERFACE method (polymorphic reach is a
 * query-time concern), so the ground-truth target IS the interface method.
 */
public final class CallsiteAnswerKey {

    private CallsiteAnswerKey() {
    }

    public enum Category {
        FIELD_RECEIVER, PARAMETER_RECEIVER, LOCAL_VAR_RECEIVER, VAR_RECEIVER, NEW_CONSTRUCTOR,
        INHERITED_METHOD, SINGLE_IMPL_INTERFACE, MULTI_IMPL_INTERFACE, OVERLOAD_DIFF_ARITY,
        OVERLOAD_SAME_ARITY, GENERIC_BASE, STATIC_IMPORT, EXTERNAL_RECEIVER, AMBIGUOUS_TYPE,
        // Feature 304 (ROADMAP #65), research.md D1 — six receiver/overload shapes the pre-existing
        // 14 do not reach. Added as NEW categories, never as extra sites on an existing one, because
        // FR-013 freezes all 14 above exactly.
        FLUENT_CHAIN, GENERIC_TYPE_ARGUMENT_RECEIVER, TERNARY_RECEIVER, ARRAY_ACCESS_RECEIVER,
        LAMBDA_PARAMETER_RECEIVER, OVERLOAD_SAME_ARITY_DISCRIMINATING
    }

    public enum Expectation {
        EMITS_LINK, NO_LINK_EXTERNAL, NO_LINK_UNRESOLVED
    }

    public enum CallKind {
        METHOD, CONSTRUCTOR
    }

    /**
     * One labeled callsite. {@code sourceIdSuffix} identifies the enclosing declaration (the link's
     * {@code sourceId} ends with it); {@code callKind} disambiguates a method call from an incidental
     * constructor call in the same source method; {@code expectedTargetIdSuffix} is the ideal target
     * (suffix of the emitted {@code Link.targetId}) or null for {@code NO_LINK_*}.
     */
    public record GroundTruthCallsite(
            String label,
            Category category,
            String sourceIdSuffix,
            CallKind callKind,
            Expectation expectation,
            String expectedTargetIdSuffix
    ) {
    }

    /** The committed ground-truth set: one labeled site per category (14 + feature 304's 6 = 20). */
    public static List<GroundTruthCallsite> entries() {
        return List.of(
                new GroundTruthCallsite("field-receiver", Category.FIELD_RECEIVER,
                        "EngineUser#viaField()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Battery#charge()"),
                new GroundTruthCallsite("parameter-receiver", Category.PARAMETER_RECEIVER,
                        "EngineUser#viaParameter(Battery)", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Battery#charge()"),
                new GroundTruthCallsite("local-var-receiver", Category.LOCAL_VAR_RECEIVER,
                        "EngineUser#viaLocal()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Battery#charge()"),
                // CG5 (Feature 277): `var inferred = new Battery(); inferred.charge();` — the `var` local
                // now types from its `new Battery()` initializer (D4), so this site correctly EMITS the
                // edge to Battery#charge() (was NO_LINK_UNRESOLVED pre-CG5; the prior label encoded the
                // var-typing gap CG5 closes). Recall rises; precision stays 1.0.
                new GroundTruthCallsite("var-receiver", Category.VAR_RECEIVER,
                        "EngineUser#viaVar()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Battery#charge()"),
                new GroundTruthCallsite("new-constructor", Category.NEW_CONSTRUCTOR,
                        "EngineUser#viaConstructor()", CallKind.CONSTRUCTOR, Expectation.EMITS_LINK,
                        "com.example.gt.Engine#<init>()"),
                new GroundTruthCallsite("inherited-method", Category.INHERITED_METHOD,
                        "InheritanceUser#inheritedCall()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.BaseEntity#describe()"),
                new GroundTruthCallsite("single-impl-interface", Category.SINGLE_IMPL_INTERFACE,
                        "InterfaceUser#singleImplCall()", CallKind.METHOD, Expectation.EMITS_LINK,
                        // CG2 (Feature 274): redirect retired — target moved to interface method
                        "com.example.gt.Greeter#greet()"),
                new GroundTruthCallsite("multi-impl-interface", Category.MULTI_IMPL_INTERFACE,
                        "InterfaceUser#multiImplCall()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Formatter#format(String)"),
                new GroundTruthCallsite("overload-diff-arity", Category.OVERLOAD_DIFF_ARITY,
                        "OverloadUser#diffArity()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Calculator#add(int,int)"),
                new GroundTruthCallsite("overload-same-arity", Category.OVERLOAD_SAME_ARITY,
                        "OverloadUser#sameArity()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Calculator#combine(String)"),
                new GroundTruthCallsite("generic-base", Category.GENERIC_BASE,
                        "GenericBaseUser#persist(Widget)", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.BaseRepository#save(T)"),
                new GroundTruthCallsite("static-import", Category.STATIC_IMPORT,
                        "StaticImportUser#viaStaticImport()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Util#helper()"),
                new GroundTruthCallsite("external-receiver", Category.EXTERNAL_RECEIVER,
                        "StaticImportUser#viaExternalReceiver()", CallKind.METHOD,
                        Expectation.NO_LINK_EXTERNAL, null),
                new GroundTruthCallsite("ambiguous-type", Category.AMBIGUOUS_TYPE,
                        "AmbiguousUser#ambiguousCall(Thing)", CallKind.METHOD,
                        Expectation.NO_LINK_UNRESOLVED, null),

                // ---- Feature 304 (ROADMAP #65) — the six new categories ------------------------
                // Every expected target below was determined by READING THE FIXTURE SOURCE (FR-012):
                // it is the member Java's own rules say the call site invokes. None was obtained by
                // running the resolver and writing down what came out — that would make the key
                // self-referential and unable to record a gap.

                // start.begin().next().finish() — the terminal call of a three-hop chain across three
                // distinct types. This source method holds three method calls, so its precision is
                // capped at 1/3 by construction; Axis A reads recall, not precision.
                new GroundTruthCallsite("fluent-chain", Category.FLUENT_CHAIN,
                        "FluentChainUser#viaFluentChain()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.ChainTail#finish()"),
                // holder.item.label() where holder is Holder<RedLabel>. BlueLabel#label() is the
                // wrong-but-plausible competitor: identical simple name, reachable, never called.
                new GroundTruthCallsite("generic-type-argument-receiver",
                        Category.GENERIC_TYPE_ARGUMENT_RECEIVER,
                        "GenericArgumentUser#viaTypeArgument()", CallKind.METHOD,
                        Expectation.EMITS_LINK, "com.example.gt.RedLabel#label()"),
                // (useBackup ? backup : primary).charge() — both branches are Battery, so the ideal
                // target is unambiguous; the question is whether a ternary is typed at all.
                new GroundTruthCallsite("ternary-receiver", Category.TERNARY_RECEIVER,
                        "TernaryUser#viaTernary(boolean)", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Battery#charge()"),
                // cells[0].charge() — requires stripping one array dimension from Battery[].
                new GroundTruthCallsite("array-access-receiver", Category.ARRAY_ACCESS_RECEIVER,
                        "ArrayAccessUser#viaArrayAccess()", CallKind.METHOD, Expectation.EMITS_LINK,
                        "com.example.gt.Battery#charge()"),
                // battery -> battery.charge() — the receiver's type is declared nowhere at the call
                // site; it comes only from BatteryAction#apply(Battery).
                new GroundTruthCallsite("lambda-parameter-receiver",
                        Category.LAMBDA_PARAMETER_RECEIVER,
                        "LambdaParameterUser#viaLambdaParameter()", CallKind.METHOD,
                        Expectation.EMITS_LINK, "com.example.gt.Battery#charge()"),
                // router.route(engine) — same name, same arity; only the ARGUMENT's type selects.
                // route(Battery) is the wrong-but-plausible competitor.
                new GroundTruthCallsite("overload-same-arity-discriminating",
                        Category.OVERLOAD_SAME_ARITY_DISCRIMINATING,
                        "DiscriminatingOverloadUser#viaDiscriminatingOverload()", CallKind.METHOD,
                        Expectation.EMITS_LINK, "com.example.gt.Router#route(Engine)"));
    }
}
