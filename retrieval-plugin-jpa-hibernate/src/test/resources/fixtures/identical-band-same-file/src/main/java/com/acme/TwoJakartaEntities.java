package com.acme;

// Negative control for the same-file ambiguous case: TWO entity declarations in ONE file, BOTH on the
// SAME jakarta.persistence namespace. The two extractor writes hit the same :file:<relpath> key with
// the SAME band, so the conflict-aware store write stays IDEMPOTENT — no promotion, no
// framework_version_ambiguous diagnostic — and both artifacts are stamped jpa-jakarta.

@jakarta.persistence.Entity
@jakarta.persistence.Table(name = "first")
class FirstJakartaEntity {
    private Long id;
}

@jakarta.persistence.Entity
@jakarta.persistence.Table(name = "second")
class SecondJakartaEntity {
    private Long id;
}
