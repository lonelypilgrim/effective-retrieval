package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 066 — exact domain-core extraction for representative affix shapes. Uses EXPLICIT
 * prefix/suffix lists (pure-function contract); default-list behavior is covered separately in
 * {@link SearchSettingsAffixTest}.
 */
class AffixStripperTest {

    private static final List<String> PREFIXES = List.of("ibatis", "abstract", "default");
    private static final List<String> SUFFIXES = List.of("dao", "service", "impl");

    @Test
    void stripsLeadingPrefixAndTrailingSuffixToExposeDomainCore() {
        assertThat(AffixStripper.domainCore("IbatisOrganizationDao", PREFIXES, SUFFIXES))
                .containsExactly("organization");
        assertThat(AffixStripper.domainCore("OrganizationService", PREFIXES, SUFFIXES))
                .containsExactly("organization");
        assertThat(AffixStripper.domainCore("AbstractOrganizationServiceImpl", PREFIXES, SUFFIXES))
                .containsExactly("organization");
    }

    @Test
    void stripsMultipleConsecutiveLeadingPrefixesAndTrailingSuffixes() {
        assertThat(AffixStripper.domainCore("DefaultAbstractFooDao", PREFIXES, SUFFIXES))
                .containsExactly("foo");
    }

    @Test
    void keepsInteriorDomainWordsAndStripsOnlyEdges() {
        assertThat(AffixStripper.domainCore("CustomerOrganizationDao", PREFIXES, SUFFIXES))
                .containsExactly("customer", "organization");
    }

    @Test
    void wouldEmptyGuardKeepsAllAffixIdentifierIntact() {
        // Stripping every token would empty the core → keep the full ordered constituents.
        assertThat(AffixStripper.domainCore("DaoImpl", PREFIXES, SUFFIXES))
                .containsExactly("dao", "impl");
        assertThat(AffixStripper.domainCore("Dao", PREFIXES, SUFFIXES))
                .containsExactly("dao");
    }

    @Test
    void tokenThatIsBothPrefixAndSuffixHitsWouldEmptyGuard() {
        assertThat(AffixStripper.domainCore("Service", List.of("service"), List.of("service")))
                .containsExactly("service");
    }

    @Test
    void noAffixIdentifierIsItsOwnDomainCore() {
        assertThat(AffixStripper.domainCore("Organization", PREFIXES, SUFFIXES))
                .containsExactly("organization");
    }

    @Test
    void affixMatchingIsCaseInsensitive() {
        assertThat(AffixStripper.domainCore("IbatisOrganizationDao", List.of("IBATIS"), List.of("DAO")))
                .containsExactly("organization");
    }

    @Test
    void nullOrBlankIdentifierYieldsEmptyCore() {
        assertThat(AffixStripper.domainCore(null, PREFIXES, SUFFIXES)).isEmpty();
        assertThat(AffixStripper.domainCore("   ", PREFIXES, SUFFIXES)).isEmpty();
    }
}
