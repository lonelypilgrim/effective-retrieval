# javadoc-matrix fixture

REAL JDK-generated Javadoc HTML — the behavior under test, NOT hand-authored (the 149 lesson).

- **Pinned JDK major: 25** (generated with `javadoc 25.0.1`).
- Regenerate with `JAVA_HOME=/home/maks/Software/jvm/jdk-25.0.1 ./REGENERATE.sh`.
- `src/main/java/` — the matrix sources, indexed by the java-source test extractor (its src/main/java
  fallback root) for the `documents` matrix.
- `gensrc-dep/` — `org.example.matrix.dep.OnlyDoc`, fed to javadoc ONLY (deliberately NOT under
  `src/main/java`) so it stays `javadoc.documents_unresolved`.
- `apidocs/**` — the committed generated HTML (fixture DATA, excluded from the LOC budget).

Param-matrix rows exercised by `Api.java`: imported simple `String`, generic `List<Patient>`,
varargs `String...`, single-dim `int[]`, multi-dim `int[][]`, inner-class `Outer.Inner`, primitive
`int`, distinct-erased overloads `find(int)`/`find(String)`, erased-collision pair
`pick(List<A>)`/`pick(List<B>)`, final-segment collision `foo(Outer.Inner)`/`foo(Other.Inner)`, a
nested documented type `Outer.Inner`, and `@see`/`{@link}` to a same-root class and external
`java.lang.String`.
