package io.effective.retrieval.plugin.ofbiz;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** T100 — the delegator-method classification unit (single declared place; plan §4). */
class OfbizDelegatorMethodsTest {

    @Test
    void readMethodsClassifyAsReads() {
        for (String m : new String[] {"findOne", "findByPrimaryKey", "findList", "findAll",
                "findByAnd", "findByCondition"}) {
            assertThat(OfbizDelegatorMethods.classify(m))
                    .as(m).isEqualTo(OfbizDelegatorMethods.Kind.READS);
        }
    }

    @Test
    void writeMethodsClassifyAsWrites() {
        for (String m : new String[] {"create", "createOrStore", "makeValue", "makeValidValue",
                "removeByAnd", "removeByCondition"}) {
            assertThat(OfbizDelegatorMethods.classify(m))
                    .as(m).isEqualTo(OfbizDelegatorMethods.Kind.WRITES);
        }
    }

    @Test
    void valueTakingAndUnknownClassifyAsExcluded() {
        for (String m : new String[] {"store", "storeAll", "removeValue", "removeAll", "somethingElse"}) {
            assertThat(OfbizDelegatorMethods.classify(m))
                    .as(m).isEqualTo(OfbizDelegatorMethods.Kind.EXCLUDED);
        }
    }

    @Test
    void getRelatedFamilyIsDetected() {
        assertThat(OfbizDelegatorMethods.isGetRelated("getRelated")).isTrue();
        assertThat(OfbizDelegatorMethods.isGetRelated("getRelatedOne")).isTrue();
        assertThat(OfbizDelegatorMethods.isGetRelated("getRelatedByAnd")).isTrue();
        assertThat(OfbizDelegatorMethods.isGetRelated("findOne")).isFalse();
    }
}
