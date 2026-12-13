package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.CallTargetFacts;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 242 (FR-002/FR-004/FR-006/FR-020, D4): {@link AsmBytecodeEnricher#resolveCallSite} surfaces the
 * compiler's resolved invoke target (owner + JVM descriptor) for a caller-scoped query when the bucket is
 * unambiguous, and returns empty when ambiguous, absent, or filtered. The declaring-type walk for inherited
 * virtual calls is the plugin's job; these tests assert the bytecode-ground-truth owner/descriptor only.
 */
class AsmBytecodeEnricherResolveCallSiteTest {

    private static final BytecodeFixtures.Source BASE = new BytecodeFixtures.Source(
            "com.ex.Base", "package com.ex; public class Base { public void greet() {} }");
    private static final BytecodeFixtures.Source CHILD = new BytecodeFixtures.Source(
            "com.ex.Child", "package com.ex; public class Child extends Base {}");
    private static final BytecodeFixtures.Source API = new BytecodeFixtures.Source(
            "com.ex.Api",
            "package com.ex; import java.nio.file.Path; "
                    + "public class Api { public void foo(String s) {} public void foo(Path p) {} }");
    private static final BytecodeFixtures.Source INHERITED_CALLER = new BytecodeFixtures.Source(
            "com.ex.InheritedCaller",
            "package com.ex; public class InheritedCaller { void run(Child c) { c.greet(); } }");
    private static final BytecodeFixtures.Source OVERLOAD_CALLER = new BytecodeFixtures.Source(
            "com.ex.OverloadCaller",
            "package com.ex; import java.nio.file.Path; "
                    + "public class OverloadCaller { void run(Api a, Path p) { a.foo(p); } }");
    private static final BytecodeFixtures.Source AMBIGUOUS_CALLER = new BytecodeFixtures.Source(
            "com.ex.AmbiguousCaller",
            "package com.ex; import java.nio.file.Path; "
                    + "public class AmbiguousCaller { void run(Api a, String s, Path p) { a.foo(s); a.foo(p); } }");
    private static final BytecodeFixtures.Source PRIVATE_CALLER = new BytecodeFixtures.Source(
            "com.ex.PrivateCaller",
            "package com.ex; public class PrivateCaller { void run() { helper(); } private void helper() {} }");

    private AsmBytecodeEnricher enricher(Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"),
                List.of(BASE, CHILD, API, INHERITED_CALLER, OVERLOAD_CALLER, AMBIGUOUS_CALLER, PRIVATE_CALLER));
        return AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()));
    }

    @Test
    void inheritedVirtualCallSurfacesStaticReceiverOwnerAndDescriptor(@TempDir Path dir) throws IOException {
        // c.greet() where c is Child (greet declared on Base): javac emits INVOKEVIRTUAL owner=Child.
        Optional<CallTargetFacts> facts = enricher(dir)
                .resolveCallSite(new CallSiteQuery("com.ex.InheritedCaller", "run", 1, "greet", 0));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Child");
        assertThat(facts.orElseThrow().descriptor()).isEqualTo("()V");
        assertThat(facts.orElseThrow().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(facts.orElseThrow().provenance().origin()).isEqualTo("bytecode");
        assertThat(facts.orElseThrow().provenance().sourceNewerThanBytecode()).isFalse();
    }

    @Test
    void singleOverloadInvocationResolvesExactDescriptor(@TempDir Path dir) throws IOException {
        // a.foo(p) with p:Path resolves to foo(Path), distinguished from foo(String) by the descriptor.
        Optional<CallTargetFacts> facts = enricher(dir)
                .resolveCallSite(new CallSiteQuery("com.ex.OverloadCaller", "run", 2, "foo", 1));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Api");
        assertThat(facts.orElseThrow().descriptor()).isEqualTo("(Ljava/nio/file/Path;)V");
    }

    @Test
    void ambiguousBucketWhenOneCallerInvokesBothOverloadsYieldsEmpty(@TempDir Path dir) throws IOException {
        // FR-020: run() invokes both foo(String) and foo(Path) → bucket (foo,1) has two distinct targets.
        Optional<CallTargetFacts> facts = enricher(dir)
                .resolveCallSite(new CallSiteQuery("com.ex.AmbiguousCaller", "run", 3, "foo", 1));
        assertThat(facts).isEmpty();
    }

    @Test
    void privateSelfCallViaInvokeSpecialResolvesDeclaringClass(@TempDir Path dir) throws IOException {
        Optional<CallTargetFacts> facts = enricher(dir)
                .resolveCallSite(new CallSiteQuery("com.ex.PrivateCaller", "run", 0, "helper", 0));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.PrivateCaller");
        assertThat(facts.orElseThrow().descriptor()).isEqualTo("()V");
    }

    @Test
    void absentCallerYieldsEmpty(@TempDir Path dir) throws IOException {
        Optional<CallTargetFacts> facts = enricher(dir)
                .resolveCallSite(new CallSiteQuery("com.ex.NoSuchCaller", "nope", 0, "greet", 0));
        assertThat(facts).isEmpty();
    }

    @Test
    void unknownCalleeBucketYieldsEmpty(@TempDir Path dir) throws IOException {
        // Caller exists but never calls "absent" — bucket empty → no resolution.
        Optional<CallTargetFacts> facts = enricher(dir)
                .resolveCallSite(new CallSiteQuery("com.ex.PrivateCaller", "run", 0, "absent", 0));
        assertThat(facts).isEmpty();
    }

    private static final BytecodeFixtures.Source STATIC_OWNER = new BytecodeFixtures.Source(
            "com.ex.Statics", "package com.ex; public class Statics { public static void go() {} }");
    private static final BytecodeFixtures.Source STATIC_CALLER = new BytecodeFixtures.Source(
            "com.ex.StaticCaller", "package com.ex; public class StaticCaller { void run() { Statics.go(); } }");
    private static final BytecodeFixtures.Source IFACE = new BytecodeFixtures.Source(
            "com.ex.Service", "package com.ex; public interface Service { void serve(); }");
    private static final BytecodeFixtures.Source IFACE_CALLER = new BytecodeFixtures.Source(
            "com.ex.IfaceCaller", "package com.ex; public class IfaceCaller { void run(Service s) { s.serve(); } }");
    private static final BytecodeFixtures.Source SUPER_BASE = new BytecodeFixtures.Source(
            "com.ex.Sup", "package com.ex; public class Sup { void hook() {} }");
    private static final BytecodeFixtures.Source SUPER_CALLER = new BytecodeFixtures.Source(
            "com.ex.Sub2", "package com.ex; public class Sub2 extends Sup { void run() { super.hook(); } }");

    private static final BytecodeFixtures.Source TWO_CALLER = new BytecodeFixtures.Source(
            "com.ex.TwoCaller",
            "package com.ex; public class TwoCaller { void a(Child c) { c.greet(); } void b(Child c) { c.greet(); } }");

    @Test
    void resolutionIsCallerScopedPerMethod(@TempDir Path dir) throws IOException {
        // The same callee invoked from two distinct caller methods resolves independently per caller key.
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD, TWO_CALLER));
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()));
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.TwoCaller", "a", 1, "greet", 0)))
                .isPresent();
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.TwoCaller", "b", 1, "greet", 0)))
                .isPresent();
        // A caller method that does not exist resolves to nothing even though the callee is invoked elsewhere.
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.TwoCaller", "c", 0, "greet", 0)))
                .isEmpty();
    }

    private static final BytecodeFixtures.Source CTOR_CALLER = new BytecodeFixtures.Source(
            "com.ex.CtorCaller",
            "package com.ex; public class CtorCaller { void run() { new Base(); } }");
    private static final BytecodeFixtures.Source FIELD_CALLER = new BytecodeFixtures.Source(
            "com.ex.FieldCaller",
            "package com.ex; public class FieldCaller { private final Base b = new Base(); void run() { b.greet(); } }");

    @Test
    void noBytecodeRootsYieldEmptyResolution(@TempDir Path dir) throws IOException {
        // No compiled classes → empty index → no resolution (and never throws).
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()));
        assertThat(enricher.resolveCallSite(new CallSiteQuery("com.ex.X", "run", 0, "y", 0))).isEmpty();
    }

    @Test
    void constructorInvokeIsRecordedUnderInit(@TempDir Path dir) throws IOException {
        // `new Base()` is an INVOKESPECIAL of <init>; recorded so the recall signal / future phases see it,
        // even though Phase-1 method retargeting does not query constructors.
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CTOR_CALLER));
        Optional<CallTargetFacts> facts = AsmBytecodeEnricher
                .forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()))
                .resolveCallSite(new CallSiteQuery("com.ex.CtorCaller", "run", 0, "<init>", 0));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Base");
    }

    @Test
    void callOnFieldReceiverResolves(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, FIELD_CALLER));
        Optional<CallTargetFacts> facts = AsmBytecodeEnricher
                .forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()))
                .resolveCallSite(new CallSiteQuery("com.ex.FieldCaller", "run", 0, "greet", 0));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Base");
        assertThat(facts.orElseThrow().descriptor()).isEqualTo("()V");
        assertThat(facts.orElseThrow().provenance().origin()).isEqualTo("bytecode");
        assertThat(facts.orElseThrow().provenance().sourceNewerThanBytecode()).isFalse();
    }

    @Test
    void staticInvokeResolvesDeclaringClass(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(STATIC_OWNER, STATIC_CALLER));
        Optional<CallTargetFacts> facts = AsmBytecodeEnricher
                .forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()))
                .resolveCallSite(new CallSiteQuery("com.ex.StaticCaller", "run", 0, "go", 0));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Statics");
    }

    @Test
    void interfaceInvokeResolvesInterfaceOwner(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(IFACE, IFACE_CALLER));
        Optional<CallTargetFacts> facts = AsmBytecodeEnricher
                .forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()))
                .resolveCallSite(new CallSiteQuery("com.ex.IfaceCaller", "run", 1, "serve", 0));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Service");
    }

    @Test
    void superInvokeSpecialResolvesSuperclassOwner(@TempDir Path dir) throws IOException {
        BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(SUPER_BASE, SUPER_CALLER));
        Optional<CallTargetFacts> facts = AsmBytecodeEnricher
                .forRun(BytecodeFixtures.context(dir, new ArrayList<Diagnostic>()))
                .resolveCallSite(new CallSiteQuery("com.ex.Sub2", "run", 0, "hook", 0));
        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.Sup");
    }

    @Test
    void staleCallerYieldsEmptyAndSkippedDiagnostic(@TempDir Path dir) throws IOException {
        // FR-009: source newer than the caller's .class → bytecode call resolution skipped (source wins).
        Path classesDir = BytecodeFixtures.compile(dir, dir.resolve("target/classes"),
                List.of(BASE, CHILD, API, INHERITED_CALLER, OVERLOAD_CALLER, AMBIGUOUS_CALLER, PRIVATE_CALLER));
        BytecodeFixtures.placeSourceBesideClasses(classesDir, List.of(PRIVATE_CALLER));
        Files.setLastModifiedTime(classesDir.resolve("com/ex/PrivateCaller.class"),
                FileTime.fromMillis(1_000_000L));
        Files.setLastModifiedTime(classesDir.resolve("com/ex/PrivateCaller.java"),
                FileTime.fromMillis(2_000_000L));

        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));
        Optional<CallTargetFacts> facts = enricher
                .resolveCallSite(new CallSiteQuery("com.ex.PrivateCaller", "run", 0, "helper", 0));

        assertThat(facts).isEmpty();
        List<Diagnostic> skipped = sink.stream()
                .filter(d -> JavaParseDiagnosticCodes.CALL_BYTECODE_SKIPPED.equals(d.code())).toList();
        assertThat(skipped).hasSize(1);
        assertThat(skipped.get(0).details()).containsEntry("caller", "com.ex.PrivateCaller#run#0");
    }

    // ---- Feature 286 (C1, AC-005): field-receiver payoff from the newly-detected out/production root ---

    private static final BytecodeFixtures.Source M_FIELD_BASE = new BytecodeFixtures.Source(
            "com.ex.MField286", "package com.ex; public class MField286 { public void method() {} }");
    private static final BytecodeFixtures.Source M_FIELD_CALLER = new BytecodeFixtures.Source(
            "com.ex.MFieldCaller286",
            "package com.ex; public class MFieldCaller286 { "
                    + "private final MField286 m_field = new MField286(); void run() { m_field.method(); } }");

    @Test
    void fieldReceiverCallResolvesFromNewlyDetectedOutProductionRoot(@TempDir Path dir) throws IOException {
        // Compiled ONLY into out/production/<m> — no target/classes (or any pre-feature-matched dir) on
        // disk — so the field-receiver call is resolvable STRICTLY via the newly-added out/production
        // matcher. Driven through the settings-based factory so real auto-discovery (not the explicit-root
        // test factory used elsewhere in this file) exercises the new matcher end to end.
        BytecodeFixtures.compile(dir, dir.resolve("out/production/m"), List.of(M_FIELD_BASE, M_FIELD_CALLER));
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> pluginSettings = Map.of();
        ProjectProfile profile = new ProjectProfile("test", dir, List.of(), List.of(), pluginSettings,
                List.of(), Map.of(), "gen-1");
        EnricherContext context = new EnricherContext(dir, profile, ParseRunState.create(), sink::add);
        JavaParseSettings settings = JavaParseSettings.from(profile, d -> { });

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings);
        Optional<CallTargetFacts> facts = enricher
                .resolveCallSite(new CallSiteQuery("com.ex.MFieldCaller286", "run", 0, "method", 0));

        assertThat(facts).isPresent();
        assertThat(facts.orElseThrow().declaringTypeFqn()).isEqualTo("com.ex.MField286");
        assertThat(facts.orElseThrow().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(facts.orElseThrow().provenance().origin()).isEqualTo("bytecode");
        assertThat(facts.orElseThrow().provenance().sourceNewerThanBytecode()).isFalse();
    }
}
