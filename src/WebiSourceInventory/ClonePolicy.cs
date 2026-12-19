namespace WebiSourceInventory;

public static class ClonePolicy
{
    /// <summary>
    /// Decides whether stage 1 copies a document. <paramref name="row"/> is one row of the stage 0
    /// documents.csv, keyed by column name (Readiness, Reason, ColourHigh, ColourReview,
    /// AlertersInspected, NotFound, Ambiguous, ...).
    /// </summary>
    public static bool ShouldClone(IReadOnlyDictionary<string, string> row)
    {
        // Auto and Manual documents both get a working copy: Manual ones still have to be migrated,
        // just by a person. OutOfScope has nothing to move, and Error rows have an incomplete
        // inventory, so neither is copied.
        return row.GetValueOrDefault("Readiness") is nameof(Readiness.Auto) or nameof(Readiness.Manual);
    }
}
