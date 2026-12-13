# javadoc-edge fixture (INTENTIONAL NEGATIVES — hand-built)

These pages are DELIBERATELY hand-built negatives (the one place a hand-authored fixture is correct,
per the 149 lesson) to exercise the tolerant-parsing diagnostics. They are NOT representative of real
JDK output.

- `apidocs/UnrecognizedLayout.html` — a pre-JDK-11 frame/`<table>`-based method-summary layout with
  NO `<meta name="generator" content="javadoc">` and NO `section.detail[id]` → `javadoc.unrecognized_layout`.
- `apidocs/MissingClassSection.html` — `meta generator=javadoc` + a method `section.detail[id]` but NO
  `section.class-description` → `javadoc.missing_class_section` (class artifact emitted, empty body).
- `apidocs/DuplicateSection.html` — a class page declaring the same method anchor twice → first wins +
  `javadoc.duplicate_section`.
- `apidocs/UnparseableAnchor.html` — a `section.detail` id with no `(` → best-effort capture +
  `javadoc.unparseable_method_anchor` (HEURISTIC, no fabricated `(...)`).
- `apidocs/index.html` — a non-Javadoc index/frames page → `javadoc.non_javadoc_html`.
