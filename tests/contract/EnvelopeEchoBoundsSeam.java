package contract;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Feature 386: the contract suite's door to the bound-disable seam.
 *
 * <p>Reached by reflection because the seam is package-private in {@code core-runtime}: a public
 * "turn the response-size guard off" switch has no business in the released jar. Feature 385's
 * equivalent seam is scoped and reached the same way.
 *
 * <p>Centralised here rather than repeated per test so every contract test names the same three ids
 * and a rename cannot leave one suite silently disabling nothing.
 */
public final class EnvelopeEchoBoundsSeam {

    private EnvelopeEchoBoundsSeam() {
    }

    public static final String FOLLOWUP_ECHO = "followup_echo";
    public static final String EXPANSION_ENTRIES = "expansion_entries";
    public static final String REMAINING_CLAMP = "remaining_clamp";

    private static final Class<?> BOUNDS = load();

    private static Class<?> load() {
        try {
            return Class.forName(
                    "io.effective.retrieval.core.runtime.shaping.EnvelopeEchoBounds");
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException("EnvelopeEchoBounds is not on the test classpath", ex);
        }
    }

    private static Method method(String name, Class<?>... parameters) {
        try {
            Method m = BOUNDS.getDeclaredMethod(name, parameters);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ex) {
            // A renamed seam must break loudly. Silently losing the ability to disable a bound would
            // turn every negative control green while proving nothing.
            throw new IllegalStateException("seam method " + name + " is gone; the negative controls "
                    + "cannot disable anything and would pass vacuously", ex);
        }
    }

    /** All three ids, so a control can loop over them without re-listing them. */
    public static List<String> allBoundIds() {
        return List.of(FOLLOWUP_ECHO, EXPANSION_ENTRIES, REMAINING_CLAMP);
    }

    /** Returns false for an unknown id -- callers MUST assert true, or they disable nothing. */
    public static boolean disable(String boundId) {
        return (boolean) invoke(method("disableForTest", String.class), boundId);
    }

    public static void enableAll() {
        invoke(method("enableAllForTest"));
    }

    public static int enabledCount() {
        return (int) invoke(method("enabledCount"));
    }

    private static Object invoke(Method m, Object... args) {
        try {
            return m.invoke(null, args);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("could not reach the 386 test seam", ex);
        }
    }
}
