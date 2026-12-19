package webisourceinventory;

import java.util.Map;
import webisourceinventory.Models.Readiness;

public final class ClonePolicy {
    private ClonePolicy() {
    }

    /**
     * Decides whether stage 1 copies a document. The row is one row of the stage 0 documents.csv, keyed by
     * column name (Readiness, Reason, ColourHigh, ColourReview, AlertersInspected, NotFound, Ambiguous, ...).
     */
    public static boolean shouldClone(Map<String, String> row) {
        // Auto and Manual documents both get a working copy: Manual ones still have to be migrated,
        // just by a person. OutOfScope has nothing to move, and Error rows have an incomplete
        // inventory, so neither is copied.
        var readiness = row.get("Readiness");
        return Readiness.Auto.name().equals(readiness) || Readiness.Manual.name().equals(readiness);
    }
}
