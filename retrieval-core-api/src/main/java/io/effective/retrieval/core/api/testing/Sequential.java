package io.effective.retrieval.core.api.testing;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Marks a test class that must run alone in the JVM (no other test classes concurrent).
 *
 * <p>Use whenever the test mutates process-global state that other tests may observe, including:
 *
 * <ul>
 *   <li>{@code System.setProperty} / {@code clearProperty}
 *   <li>{@code System.setOut} / {@code setErr} / {@code setIn}
 *   <li>{@code Locale.setDefault} / {@code TimeZone.setDefault} (prefer
 *       {@code @DefaultLocale} / {@code @DefaultTimeZone} when possible — those already take a
 *       fine-grained resource lock; still use {@code @Sequential} if the test also mutates other
 *       global state)
 *   <li>static mutable fields shared across test classes
 *   <li>changing {@code user.dir} or other JVM defaults
 * </ul>
 *
 * <p>Composes {@code @Tag("sequential")} (discoverable / filterable) with Jupiter's
 * {@code @Isolated} (enforced exclusive class execution under JUnit 5 parallel mode). Prefer this
 * annotation over hand-rolling the pair so agents and humans apply one consistent marker.
 *
 * <p>JUnit parallel execution is enabled by default via the parent Surefire config
 * ({@code er.junit.parallel}); this annotation is what keeps global-state tests correct under
 * that mode.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Tag("sequential")
@Isolated("mutates JVM-global state")
public @interface Sequential {}
