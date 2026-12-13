package io.effective.retrieval.javaparse.constant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 517 (plan D9): a JDK supertype proves a name absent only from what the running JDK declares, through
 * the whole supertype graph, for the kind of member asked; anything it cannot read as a platform class is
 * never proven.
 */
class JdkMembersTest {

    @Test
    void aJdkTypeWithoutTheNameAnywhereInItsSupertypesProvesItAbsent() {
        assertThat(JdkMembers.lacks("java.io.Serializable", "String", false)).isTrue();
        assertThat(JdkMembers.lacks("java.io.Serializable", "TABLE", true)).isTrue();
        assertThat(JdkMembers.lacks("java.lang.Comparable", "ROOT", true)).isTrue();
    }

    @Test
    void aFieldDeclaredOnTheTypeOrInheritedThroughAnInterfaceIsNotAbsent() {
        // ObjectStreamConstants declares STREAM_MAGIC; ObjectOutputStream inherits it through that interface.
        assertThat(JdkMembers.lacks("java.io.ObjectStreamConstants", "STREAM_MAGIC", true)).isFalse();
        assertThat(JdkMembers.lacks("java.io.ObjectOutputStream", "STREAM_MAGIC", true)).isFalse();
        assertThat(JdkMembers.lacks("java.io.ObjectOutputStream", "STREAM_MAGIC", false))
                .as("a field is no member type").isTrue();
    }

    @Test
    void aMemberTypeInheritedFromASuperclassIsNotAbsent() {
        // HashMap inherits AbstractMap.SimpleEntry; Map declares Entry.
        assertThat(JdkMembers.lacks("java.util.HashMap", "SimpleEntry", false)).isFalse();
        assertThat(JdkMembers.lacks("java.util.HashMap", "Entry", false)).isFalse();
        assertThat(JdkMembers.lacks("java.util.HashMap", "SimpleEntry", true)).as("a member type is no field").isTrue();
    }

    @Test
    void aNestedJdkTypeIsReadByItsCanonicalName() {
        assertThat(JdkMembers.lacks("java.util.Map.Entry", "Nope", false)).isTrue();
        assertThat(JdkMembers.lacks("java.util.AbstractMap.SimpleEntry", "Nope", true)).isTrue();
    }

    @Test
    void anythingThatIsNotAPlatformClassIsNeverProven() {
        // On this test's own class path, but not defined by the platform class loader.
        assertThat(JdkMembers.lacks("org.junit.jupiter.api.Test", "Nope", true)).isFalse();
        assertThat(JdkMembers.lacks(JdkMembersTest.class.getName(), "Nope", true)).isFalse();
        assertThat(JdkMembers.lacks("java.util.NoSuchType", "Nope", true)).isFalse();
        // A binary name is not the canonical name a source lookup asks for.
        assertThat(JdkMembers.lacks("java.util.Map$Entry", "Nope", false)).isFalse();
    }
}
