package vendor.bundled;

/**
 * Feature 345 mixed-extension fixture: the ONE file excluded by rule.
 *
 * <p>retrieval-profile.yml excludes vendor/**, so this file never enters walkIndexedFiles' returned
 * set. It is the reason FR-005's excluded-by-rule count has to be tallied ON the walk rather than
 * derived from the walk's output — from the output it is indistinguishable from a file that was
 * never on disk.
 */
public class BundledHelper {

    public String vendorName() {
        return "bundled";
    }
}
