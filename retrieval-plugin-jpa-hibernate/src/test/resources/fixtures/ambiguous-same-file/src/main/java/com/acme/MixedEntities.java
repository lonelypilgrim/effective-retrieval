package com.acme;

// Partially-migrated source: two entity declarations in ONE file, one on the
// legacy javax persistence namespace and one on the jakarta namespace. Both
// resolve to the SAME file-scope decision key (the file relpath) but with
// DIFFERING bands, so the conflict-aware store write promotes the key to
// jpa-conflict and emits exactly one framework_version_ambiguous (FR-003a).

@javax.persistence.Entity
@javax.persistence.Table(name = "legacy_patient")
class LegacyPatient {
    private Long id;
}

@jakarta.persistence.Entity
@jakarta.persistence.Table(name = "modern_patient")
class ModernPatient {
    private Long id;
}
