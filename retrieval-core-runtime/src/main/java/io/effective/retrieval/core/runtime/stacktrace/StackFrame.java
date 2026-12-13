package io.effective.retrieval.core.runtime.stacktrace;

/**
 * Feature 193 — one parsed {@code at ...} frame (data-model.md). Pure value produced by
 * {@link StackTraceParser}; the resolution part lives in {@link FrameResolution} so the parser
 * stays index-free.
 *
 * @param frameIndex         global frame index, input order
 * @param rawLine            the verbatim input line (prefix noise included)
 * @param sectionIndex       owning {@link ParsedTrace.ExceptionSection}
 * @param rawClassFqn        the class token as written (binary form, {@code pkg.Foo$Bar}; the
 *                           class-position classloader/module prefix is NOT part of it — FR-013/PC1)
 * @param normalizedClassFqn DOT-normalized resolution form ({@code pkg.Foo.Bar} — nested-type
 *                           qualifiedNames are DOT-joined, spec-critique M3)
 * @param rawMember          the member token as written ({@code lambda$bar$0}, {@code <init>}, ...)
 * @param resolutionMember   post-strip member used for resolution ({@code bar}); {@code null} means
 *                           class-level-only ({@code <clinit>}, {@code access$NNN},
 *                           {@code $deserializeLambda$}) — PC6: a null resolutionMember SKIPS ladder
 *                           rungs 1-2 and short-circuits to {@code class_only}
 * @param memberKind         METHOD | CONSTRUCTOR | CLASS_LEVEL ({@code <init>} → CONSTRUCTOR)
 * @param syntheticClass     {@code $Proxy\d+} / {@code $$}-infix / {@code $$Lambda[/0x...]} class
 *                           token (FR-011/PC5) → resolution is {@code unmapped}/{@code synthetic}
 * @param sourceFile         from the source-ref; null for Native Method / Unknown Source
 * @param line               1-based line; null for Native Method / Unknown Source / file-only refs
 */
public record StackFrame(
        int frameIndex,
        String rawLine,
        int sectionIndex,
        String rawClassFqn,
        String normalizedClassFqn,
        String rawMember,
        String resolutionMember,
        MemberKind memberKind,
        boolean syntheticClass,
        String sourceFile,
        Integer line
) {
    public enum MemberKind { METHOD, CONSTRUCTOR, CLASS_LEVEL }
}
