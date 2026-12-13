package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.effective.retrieval.index.lucene.MemberQueryRanker.MemberCandidate;
import io.effective.retrieval.index.lucene.MemberQueryRanker.MemberQuery;
import io.effective.retrieval.index.lucene.MemberQueryRanker.MemberRankScore;
import io.effective.retrieval.index.lucene.MemberQueryRanker.MemberTier;
import io.effective.retrieval.index.lucene.MemberQueryRanker.TypeTier;
import org.junit.jupiter.api.Test;

/** Feature 119 — unit coverage of the pure field-aware ladder scorer (T002–T004). */
class MemberQueryRankerTest {

    // ===== T002: generic simple-name parse over the id shape =====

    @Test
    void parsesSimpleTypeFromMemberId() {
        assertThat(MemberQueryRanker.simpleType(
                "org.openmrs.api.impl.patientserviceimpl#savepatient(patient)", null))
                .isEqualTo("patientserviceimpl");
    }

    @Test
    void parsesSimpleTypeFromConstructorId() {
        assertThat(MemberQueryRanker.simpleType(
                "com.example.patientserviceimpl#<init>(patient)", null))
                .isEqualTo("patientserviceimpl");
    }

    @Test
    void parsesSimpleTypeFromTypeIdWithoutHash() {
        // type artifact: no '#'; take the segment after the last package separator.
        assertThat(MemberQueryRanker.simpleType("com.example.orderservice", null))
                .isEqualTo("orderservice");
    }

    @Test
    void parameterListWithDotsDoesNotCorruptParse() {
        assertThat(MemberQueryRanker.simpleType(
                "com.example.patientserviceimpl#save(org.openmrs.patient,java.util.list)", null))
                .isEqualTo("patientserviceimpl");
    }

    @Test
    void nestedTypeIsDotJoinedSoSimpleNameIsInnermost() {
        assertThat(MemberQueryRanker.simpleType("com.example.outer.inner#m()", null))
                .isEqualTo("inner");
    }

    @Test
    void fallsBackToIdWhenQualifiedNameBlankStrippingKindPrefix() {
        assertThat(MemberQueryRanker.simpleType("",
                "java.method:com.example.orderservice#listall()"))
                .isEqualTo("orderservice");
    }

    @Test
    void blankInputsYieldEmptySimpleType() {
        assertThat(MemberQueryRanker.simpleType("", "")).isEmpty();
        assertThat(MemberQueryRanker.simpleType(null, null)).isEmpty();
    }

    // ===== T003: score bands + strict non-overlapping monotonicity =====

    @Test
    void typeExactMemberExactIsTopBand() {
        MemberRankScore score = score("patientserviceimpl", "savepatient",
                "org.openmrs.api.impl.patientserviceimpl#savepatient(patient)", "savepatient");
        assertThat(score.typeTier()).isEqualTo(TypeTier.EXACT);
        assertThat(score.memberTier()).isEqualTo(MemberTier.EXACT);
        assertThat(score.score()).isCloseTo(0.98, within(1e-9));
    }

    @Test
    void typePrefixWhenLeadingTokenIsPrefixOfSimpleName() {
        // query "patientservice" against impl simpleType "patientserviceimpl".
        MemberRankScore score = score("patientservice", "savepatient",
                "org.openmrs.api.impl.patientserviceimpl#savepatient(patient)", "savepatient");
        assertThat(score.typeTier()).isEqualTo(TypeTier.PREFIX);
        assertThat(score.score()).isCloseTo(0.88, within(1e-9));
    }

    @Test
    void typeContainsWhenLeadingTokenIsInteriorSubstringOfSimpleName() {
        // query "patientdao" against "hibernatepatientdao".
        MemberRankScore score = score("patientdao", "savepatient",
                "org.openmrs.api.db.hibernate.hibernatepatientdao#savepatient(patient)", "savepatient");
        assertThat(score.typeTier()).isEqualTo(TypeTier.CONTAINS);
        assertThat(score.score()).isCloseTo(0.78, within(1e-9));
    }

    @Test
    void substringFallbackWhenLeadingTokenMatchesPackageNotSimpleName() {
        // "impl" is not in simpleType "patientservice" but is in the package segment of the qn.
        MemberRankScore score = score("impl", "savepatient",
                "org.openmrs.api.impl.patientservice#savepatient(patient)", "savepatient");
        assertThat(score.typeTier()).isEqualTo(TypeTier.SUBSTRING_FALLBACK);
        assertThat(score.score()).isCloseTo(0.68, within(1e-9));
    }

    @Test
    void splitOnlyWhenLeadingTokenMatchesNeitherTypeNorAnyField() {
        // "patientserviceimpl" matches none of OtherService's type/qn/id — found only via a name split.
        MemberRankScore score = score("patientserviceimpl", "savepatient",
                "com.example.otherservice#savepatient(patient)", "savepatient");
        assertThat(score.typeTier()).isEqualTo(TypeTier.SPLIT_ONLY);
        assertThat(score.score()).isCloseTo(0.58, within(1e-9));
    }

    @Test
    void bandsAreStrictlyNonOverlappingAcrossAllTierCombinations() {
        // Build the worst (highest) score of each lower tier and the best (lowest) of each higher
        // tier and assert no overlap: min(typeTier) > max(next lower typeTier), regardless of member.
        double exactMin = bandMin(TypeTier.EXACT);
        double prefixMax = bandMax(TypeTier.PREFIX);
        double prefixMin = bandMin(TypeTier.PREFIX);
        double containsMax = bandMax(TypeTier.CONTAINS);
        double containsMin = bandMin(TypeTier.CONTAINS);
        double substrMax = bandMax(TypeTier.SUBSTRING_FALLBACK);
        double substrMin = bandMin(TypeTier.SUBSTRING_FALLBACK);
        double splitMax = bandMax(TypeTier.SPLIT_ONLY);
        double splitMin = bandMin(TypeTier.SPLIT_ONLY);

        assertThat(exactMin).isGreaterThan(prefixMax);
        assertThat(prefixMin).isGreaterThan(containsMax);
        assertThat(containsMin).isGreaterThan(substrMax);
        assertThat(substrMin).isGreaterThan(splitMax);
        // every band is below the exact-name probe (1.0) and above the default minScore (0.25),
        // even after the maximum test-deranking factor (×0.7).
        assertThat(bandMax(TypeTier.EXACT)).isLessThan(1.0);
        assertThat(splitMin * 0.7).isGreaterThan(0.25);
    }

    // ===== T004: purity/determinism, member operand, fallback & split tiers =====

    @Test
    void scoreIsPureAndDeterministicForIdenticalInputs() {
        MemberQuery q = new MemberQuery("patientserviceimpl", "savepatient");
        MemberCandidate c = MemberCandidate.from(
                "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)",
                "java.method:org.openmrs.api.impl.patientserviceimpl#savepatient(patient)",
                "savepatient", "org.openmrs.api.impl.patientserviceimpl#savepatient(patient)",
                "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java");
        assertThat(MemberQueryRanker.score(q, c)).isEqualTo(MemberQueryRanker.score(q, c));
    }

    @Test
    void memberOperandIsTheNameField_constructorNameIsSimpleType() {
        // For a constructor, the stored name IS the simple type name; querying it as the member
        // token therefore yields member EXACT (the id's "<init>" segment is NOT the member operand).
        MemberRankScore score = score("patientserviceimpl", "patientserviceimpl",
                "com.example.patientserviceimpl#<init>(patient)", "patientserviceimpl");
        assertThat(score.typeTier()).isEqualTo(TypeTier.EXACT);
        assertThat(score.memberTier()).isEqualTo(MemberTier.EXACT);
    }

    @Test
    void memberPrefixAndContainsTiersAreDistinguished() {
        assertThat(score("patientserviceimpl", "save",
                "com.example.patientserviceimpl#savepatient(patient)", "savepatient").memberTier())
                .isEqualTo(MemberTier.PREFIX);
        assertThat(score("patientserviceimpl", "patient",
                "com.example.patientserviceimpl#savepatient(patient)", "savepatient").memberTier())
                .isEqualTo(MemberTier.CONTAINS);
    }

    // ===== helpers =====

    private static MemberRankScore score(String typeToken, String memberToken,
                                         String qualifiedNameNormalized, String nameNormalized) {
        MemberCandidate candidate = MemberCandidate.from(
                "id:" + qualifiedNameNormalized, "java.method:" + qualifiedNameNormalized,
                nameNormalized, qualifiedNameNormalized, "src/main/java/Example.java");
        return MemberQueryRanker.score(new MemberQuery(typeToken, memberToken), candidate);
    }

    /** Highest score achievable within a type tier (member EXACT). */
    private static double bandMax(TypeTier tier) {
        return scoreForTier(tier, MemberTier.EXACT).score();
    }

    /** Lowest score achievable within a type tier (member NONE). */
    private static double bandMin(TypeTier tier) {
        return scoreForTier(tier, MemberTier.NONE).score();
    }

    private static MemberRankScore scoreForTier(TypeTier tier, MemberTier memberTier) {
        String memberToken = switch (memberTier) {
            case EXACT -> "savepatient";
            case PREFIX -> "save";
            case CONTAINS -> "pat";
            case NONE -> "zzzznomatch";
        };
        return switch (tier) {
            case EXACT -> score("svc", memberToken, "com.example.svc#savepatient(p)", "savepatient");
            case PREFIX -> score("svc", memberToken, "com.example.svcimpl#savepatient(p)", "savepatient");
            case CONTAINS -> score("svc", memberToken, "com.example.mysvcimpl#savepatient(p)", "savepatient");
            case SUBSTRING_FALLBACK ->
                    score("pkg", memberToken, "com.pkg.other#savepatient(p)", "savepatient");
            case SPLIT_ONLY ->
                    score("nomatchtoken", memberToken, "com.example.other#savepatient(p)", "savepatient");
        };
    }
}
