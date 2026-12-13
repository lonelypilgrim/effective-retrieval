package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T016 (FR-004/FR-005, SC-002) — the ASCII-fold slug worked-example matrix + the per-file shared
 * collision counter, asserting EXACT slugs.
 */
class HeadingSluggerTest {

    @Test
    void normalizeFoldsAsciiWithoutTransliteration() {
        assertThat(HeadingSlugger.normalize("Optimistic Locking")).isEqualTo("optimistic-locking");
        // é canonically folds to base 'e' (NFD + strip combining mark), matching the worked-example
        // collision Héading/Heading → heading/heading-1.
        assertThat(HeadingSlugger.normalize("Héading")).isEqualTo("heading");
        assertThat(HeadingSlugger.normalize("C++ & Rust!")).isEqualTo("c-rust"); // ++,&,! dropped, collapse
        assertThat(HeadingSlugger.normalize("日本語")).isEqualTo(""); // all-non-ASCII → empty
        assertThat(HeadingSlugger.normalize("‼️")).isEqualTo(""); // punctuation-only → empty
        assertThat(HeadingSlugger.normalize("  Leading  spaces  ")).isEqualTo("leading-spaces");
    }

    @Test
    void duplicateHeadingsGetNumericSuffixesInDocumentOrder() {
        HeadingSlugger slugger = new HeadingSlugger();
        List<String> collisions = new ArrayList<>();
        assertThat(slugger.slug("Setup", collisions::add)).isEqualTo("setup");
        assertThat(slugger.slug("Setup", collisions::add)).isEqualTo("setup-1");
        assertThat(slugger.slug("Setup", collisions::add)).isEqualTo("setup-2");
        assertThat(collisions).containsExactly("setup", "setup"); // one per collision (the 2nd + 3rd)
    }

    @Test
    void emptyNormalizingHeadingUsesFallbackSection() {
        HeadingSlugger slugger = new HeadingSlugger();
        assertThat(slugger.slug("日本語", base -> { })).isEqualTo("section");
    }

    @Test
    void fallbackSectionSharesTheCounterWithARealSectionHeading() {
        HeadingSlugger slugger = new HeadingSlugger();
        List<String> collisions = new ArrayList<>();
        assertThat(slugger.slug("Section", collisions::add)).isEqualTo("section");
        assertThat(slugger.slug("‼️", collisions::add)).isEqualTo("section-1"); // empty → section, shared
        assertThat(collisions).containsExactly("section");
    }

    @Test
    void twoDistinctAllNonAsciiHeadingsBecomeSectionAndSectionOne() {
        HeadingSlugger slugger = new HeadingSlugger();
        List<String> collisions = new ArrayList<>();
        assertThat(slugger.slug("日本語", collisions::add)).isEqualTo("section");
        assertThat(slugger.slug("中文", collisions::add)).isEqualTo("section-1");
        assertThat(collisions).containsExactly("section");
    }

    @Test
    void normalizeHandlesNumbersHyphensAndMixedContent() {
        assertThat(HeadingSlugger.normalize("Version 2.0 Notes")).isEqualTo("version-20-notes");
        assertThat(HeadingSlugger.normalize("already-hyphenated")).isEqualTo("already-hyphenated");
        assertThat(HeadingSlugger.normalize("--leading and trailing--")).isEqualTo("leading-and-trailing");
        assertThat(HeadingSlugger.normalize("Multiple   Spaces")).isEqualTo("multiple-spaces");
        assertThat(HeadingSlugger.normalize("CamelCase Heading")).isEqualTo("camelcase-heading");
        assertThat(HeadingSlugger.normalize(null)).isEqualTo("");
    }

    @Test
    void multipleAccentedLettersAllFoldToBase() {
        assertThat(HeadingSlugger.normalize("Café Naïve Résumé")).isEqualTo("cafe-naive-resume");
    }

    @Test
    void interleavedRealAndFallbackHeadingsShareTheSectionCounter() {
        HeadingSlugger slugger = new HeadingSlugger();
        List<String> collisions = new ArrayList<>();
        assertThat(slugger.slug("Intro", collisions::add)).isEqualTo("intro");
        assertThat(slugger.slug("日本語", collisions::add)).isEqualTo("section"); // empty → section
        assertThat(slugger.slug("Section", collisions::add)).isEqualTo("section-1"); // real "section" collides
        assertThat(slugger.slug("中文", collisions::add)).isEqualTo("section-2"); // empty → section, collides
        assertThat(collisions).containsExactly("section", "section");
    }

    @Test
    void threeWayCollisionProducesTwoDiagnostics() {
        HeadingSlugger slugger = new HeadingSlugger();
        List<String> collisions = new ArrayList<>();
        slugger.slug("Setup", collisions::add);
        slugger.slug("Setup", collisions::add);
        slugger.slug("Setup", collisions::add);
        assertThat(collisions).hasSize(2); // one per disambiguation (2nd and 3rd)
    }

    @Test
    void distinctHeadingsDoNotCollide() {
        HeadingSlugger slugger = new HeadingSlugger();
        List<String> collisions = new ArrayList<>();
        assertThat(slugger.slug("Alpha", collisions::add)).isEqualTo("alpha");
        assertThat(slugger.slug("Beta", collisions::add)).isEqualTo("beta");
        assertThat(collisions).isEmpty();
    }

    @Test
    void counterIsPerInstanceNotShared() {
        HeadingSlugger a = new HeadingSlugger();
        HeadingSlugger b = new HeadingSlugger();
        assertThat(a.slug("Setup", x -> { })).isEqualTo("setup");
        // A fresh slugger (a new file) restarts the counter.
        assertThat(b.slug("Setup", x -> { })).isEqualTo("setup");
    }

    @Test
    void reservedSlugsBeginWithUnderscoreAndAreUnreachableByNormalization() {
        // Normalization strips '_' (not in [a-z0-9-]); so _root/_preamble can never be produced.
        assertThat(HeadingSlugger.normalize("_root")).isEqualTo("root");
        assertThat(HeadingSlugger.normalize("_preamble")).isEqualTo("preamble");
        assertThat(HeadingSlugger.ROOT).isEqualTo("_root");
        assertThat(HeadingSlugger.PREAMBLE).isEqualTo("_preamble");
        assertThat(HeadingSlugger.FALLBACK).isEqualTo("section");
    }
}
