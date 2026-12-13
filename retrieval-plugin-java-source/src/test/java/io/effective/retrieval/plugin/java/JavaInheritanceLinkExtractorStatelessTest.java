package io.effective.retrieval.plugin.java;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 494 (plan D3, contract C4): {@link JavaInheritanceLinkExtractor} holds no state between
 * {@code extract} calls. The supertype candidate lookup must come from the index built inside each call,
 * never from a field, so one instance can serve many contexts and threads.
 */
class JavaInheritanceLinkExtractorStatelessTest {

    private static final Set<Class<?>> IMMUTABLE_VALUE_TYPES = Set.of(
            String.class, int.class, long.class, boolean.class, Integer.class, Long.class, Boolean.class);

    @Test
    void declaresNoInstanceFields() {
        List<String> instanceFields = new ArrayList<>();
        for (Field field : JavaInheritanceLinkExtractor.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                instanceFields.add(field.getName());
            }
        }
        assertThat(instanceFields).isEmpty();
    }

    @Test
    void everyStaticFieldIsFinalAndImmutable() throws IllegalAccessException {
        int checked = 0;
        for (Field field : JavaInheritanceLinkExtractor.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                continue;
            }
            assertThat(Modifier.isFinal(field.getModifiers())).as(field.getName() + " is final").isTrue();
            field.setAccessible(true);
            Object value = field.get(null);
            if (IMMUTABLE_VALUE_TYPES.contains(field.getType())) {
                checked++;
                continue;
            }
            assertThat(value).as(field.getName()).isNotNull();
            if (value instanceof Collection<?> collection) {
                assertThatThrownBy(() -> rawCollection(collection).add(new Object()))
                        .as(field.getName() + " rejects add").isInstanceOf(UnsupportedOperationException.class);
                assertThatThrownBy(collection::clear)
                        .as(field.getName() + " rejects clear").isInstanceOf(UnsupportedOperationException.class);
            } else if (value instanceof Map<?, ?> map) {
                assertThatThrownBy(map::clear)
                        .as(field.getName() + " rejects clear").isInstanceOf(UnsupportedOperationException.class);
            } else {
                throw new AssertionError(field.getName() + " has a type of unknown mutability: " + field.getType());
            }
            checked++;
        }
        // 16 static fields at master 37d096897; the count catches a field added without review.
        assertThat(checked).isEqualTo(16);
    }

    @SuppressWarnings("unchecked")
    private static Collection<Object> rawCollection(Collection<?> collection) {
        return (Collection<Object>) collection;
    }
}
