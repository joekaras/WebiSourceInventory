namespace WebiSourceInventory;

public static class ReadinessClassifier
{
    /// <summary>
    /// Decides whether stage 2 may repoint this document unattended.
    /// Called only for documents whose inventory completed (doc.Error is null).
    /// </summary>
    public static (Readiness Readiness, string Reason) Classify(DocumentInventory doc)
    {
        // Auto only when every in-scope object maps "Ok" and nothing else in the document
        // needs migration work. Anything the rule does not positively recognise is Manual.
        var inScope = doc.DataProviders.Where(dp => dp.InScope).ToList();

        // Only UNX providers are being moved. Free-hand SQL and other provider types are left
        // as they are, so they neither put a document in scope nor block Auto.
        if (inScope.Count == 0)
        {
            return (Readiness.OutOfScope, "no UNX provider on a source data source");
        }

        var notFound = doc.CountStatus("Not found");
        if (notFound > 0)
        {
            return (Readiness.Manual, $"{notFound} object(s) have no target and would be removed from the document");
        }

        var ambiguous = doc.CountStatus("Ambiguous");
        if (ambiguous > 0)
        {
            return (Readiness.Manual, $"{ambiguous} ambiguous mapping(s) need a person to confirm the target");
        }

        var empty = inScope.Count(dp => dp.Mappings.Count == 0);
        if (empty > 0)
        {
            return (Readiness.Manual, $"{empty} in-scope provider(s) returned no mappings");
        }

        // Catches any status value other than the three the REST guide documents.
        var total = doc.AllMappings.Count();
        if (doc.CountStatus("Ok") != total)
        {
            return (Readiness.Manual, "unrecognised mapping status present");
        }

        // Colours must survive: a High colour risk (e.g. an alerter comparing against a padded
        // literal) blocks Auto. Review-level risks are counted in documents.csv but do not block.
        var colourHigh = ColourRiskReport.Evaluate(doc).Count(r => r.Risk == ColourRiskReport.High);
        if (colourHigh > 0)
        {
            return (Readiness.Manual, $"{colourHigh} high colour risk(s); see colour_risks.csv");
        }

        return (Readiness.Auto, $"all {total} mapping(s) Ok");
    }
}
