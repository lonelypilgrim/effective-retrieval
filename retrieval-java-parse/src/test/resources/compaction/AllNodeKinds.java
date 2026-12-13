/* Feature 486 census fixture (TQ-007): one instance of every node kind JavaParser builds from Java 21. */
package census.fixture;

import java.io.Serializable;
import java.util.*;
import static java.util.Objects.requireNonNull;

/** Javadoc on the annotation type. */
@interface Marker {
    String value() default "m";
    int[] numbers() default {1, 2};
}

@Marker
@SuppressWarnings("unchecked")
@Deprecated(since = "1", forRemoval = false)
public class AllNodeKinds<T extends Comparable<T> & Serializable> implements Serializable {

    // an orphan line comment before a field

    private static final long serialVersionUID = 1L;
    private int[] numbers = new int[] {1, 2, 3};
    private int[][] grid = new int[2][];
    private final List<? extends Number> upper = new ArrayList<>();
    private final List<? super Integer> lower = new ArrayList<>();
    private char c = 'c';
    private double d = 1.5d;
    private long l = 2L;
    private boolean b = true;
    private String text = """
            a text block
            """;
    private Object nothing = null;

    static {
        System.out.println("static initializer");
    }

    {
        numbers[0] = 4;
    }

    public AllNodeKinds() {
        this(1);
    }

    public AllNodeKinds(int start) {
        super();
        this.numbers[0] = start;
    }

    /* a block comment before a method */
    public <R> R generic(AllNodeKinds<T> this, R value) throws IllegalStateException {
        return value;
    }

    enum Color implements Runnable {
        RED { public void run() { } },
        GREEN;

        public void run() {
        }
    }

    record Point(int x, int y) {
        Point {
            if (x < 0) {
                throw new IllegalArgumentException("x");
            }
        }
    }

    sealed interface Shape permits Circle, Square {
    }

    record Circle(double radius) implements Shape {
    }

    record Square(double side) implements Shape {
    }

    int statements(Object input, List<String> items) {
        int total = 0;
        label:
        for (int i = 0, j = 10; i < j; i++, j--) {
            if (i == 3) {
                continue label;
            } else if (i == 7) {
                break label;
            }
            total += i;
        }
        for (String item : items) {
            total -= item.length();
        }
        while (total > 100) {
            total /= 2;
        }
        do {
            total++;
        } while (total < 0);
        switch (total) {
            case 1:
                total = -total;
                break;
            default:
                total = ~total;
        }
        int kind = switch (input) {
            case Point(int x, int y) when x > y -> x;
            case Circle circle -> (int) circle.radius();
            case String s -> {
                yield s.length();
            }
            default -> 0;
        };
        try (var reader = new java.io.StringReader("x")) {
            reader.read();
        } catch (java.io.IOException | RuntimeException e) {
            total = 0;
        } finally {
            total += kind;
        }
        synchronized (this) {
            assert total >= 0 : "negative";
        }
        class Local {
        }
        record LocalPoint(int a) {
        }
        ;
        Runnable runnable = () -> System.out.println(new Local());
        java.util.function.Function<String, Integer> length = String::length;
        java.util.function.BiFunction<Integer, Integer, Integer> sum = (x, y) -> x + y;
        Object cast = (Comparable<T> & Serializable) null;
        boolean check = input instanceof String;
        boolean bound = input instanceof String str && !str.isEmpty();
        Class<?> type = String.class;
        int ternary = check ? 1 : 2;
        int[] copy = numbers.clone();
        int element = copy[0];
        Object anonymous = new Object() {
            @Override
            public String toString() {
                return AllNodeKinds.super.toString() + AllNodeKinds.this.text;
            }
        };
        requireNonNull(anonymous);
        runnable.run();
        return total + length.apply("x") + sum.apply(1, 2) + ternary + element + (bound ? 1 : 0)
                + (cast == null ? 0 : 1) + type.hashCode() + new LocalPoint(1).a();
    }

    @Marker(value = "v", numbers = {3})
    void annotated(@Marker("p") final int parameter, String... rest) {
        if (rest.length > parameter) {
            throw new IllegalStateException();
        }
        return;
    }
}
