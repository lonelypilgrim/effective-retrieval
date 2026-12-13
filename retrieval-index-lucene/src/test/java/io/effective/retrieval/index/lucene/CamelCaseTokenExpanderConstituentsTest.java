package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 066 — guards the new ordered {@code constituents()} accessor against the {@code split()}
 * contract. If {@code AffixStripper} accidentally used {@code split()}, the whole-lowercased original
 * token it prepends would never match a positional prefix/suffix and would silently break every
 * domain core, so this test pins the difference exactly.
 */
class CamelCaseTokenExpanderConstituentsTest {

    @Test
    void constituentsReturnsOrderedTokensWithoutWholeOriginal() {
        assertThat(CamelCaseTokenExpander.constituents("IbatisOrganizationDao"))
                .containsExactly("ibatis", "organization", "dao");
    }

    @Test
    void splitStillPrependsWholeLowercasedOriginal() {
        assertThat(CamelCaseTokenExpander.split("IbatisOrganizationDao"))
                .first().isEqualTo("ibatisorganizationdao");
        assertThat(CamelCaseTokenExpander.split("IbatisOrganizationDao"))
                .containsExactly("ibatisorganizationdao", "ibatis", "organization", "dao");
    }

    @Test
    void singleWordIdentifierHasOneConstituent() {
        assertThat(CamelCaseTokenExpander.constituents("organization")).containsExactly("organization");
    }

    @Test
    void nullOrBlankYieldsNoConstituents() {
        assertThat(CamelCaseTokenExpander.constituents(null)).isEmpty();
        assertThat(CamelCaseTokenExpander.constituents("   ")).isEmpty();
    }
}
