package webisourceinventory;

import webisourceinventory.Models.DocumentInventory;
import webisourceinventory.Models.Readiness;

public final class ReadinessClassifier {
    private ReadinessClassifier() {
    }

    public record Classification(Readiness readiness, String reason) {
    }

    /**
     * Decides whether stage 2 may repoint this document unattended.
     * Called only for documents whose inventory completed (doc.error is null).
     */
    public static Classification classify(DocumentInventory doc) {
        // Auto only when every in-scope object maps "Ok" and nothing else in the document
        // needs migration work. Anything the rule does not positively recognise is Manual.
        var inScope = doc.dataProviders.stream().filter(dp -> dp.inScope).toList();

        // Only UNX providers are being moved. Free-hand SQL and other provider types are left
        // as they are, so they neither put a document in scope nor block Auto.
        if (inScope.isEmpty()) {
            return new Classification(Readiness.OutOfScope, "no UNX provider on a source data source");
        }

        var notFound = doc.countStatus("Not found");
        if (notFound > 0) {
            return new Classification(Readiness.Manual, notFound + " object(s) have no target and would be removed from the document");
        }

        var ambiguous = doc.countStatus("Ambiguous");
        if (ambiguous > 0) {
            return new Classification(Readiness.Manual, ambiguous + " ambiguous mapping(s) need a person to confirm the target");
        }

        var empty = inScope.stream().filter(dp -> dp.mappings.isEmpty()).count();
        if (empty > 0) {
            return new Classification(Readiness.Manual, empty + " in-scope provider(s) returned no mappings");
        }

        // Catches any status value other than the three the REST guide documents.
        var total = doc.allMappings().count();
        if (doc.countStatus("Ok") != total) {
            return new Classification(Readiness.Manual, "unrecognised mapping status present");
        }

        // Colours must survive: a High colour risk (e.g. an alerter comparing against a padded
        // literal) blocks Auto. Review-level risks are counted in documents.csv but do not block.
        var colourHigh = ColourRiskReport.evaluate(doc).stream().filter(r -> r.risk().equals(ColourRiskReport.HIGH)).count();
        if (colourHigh > 0) {
            return new Classification(Readiness.Manual, colourHigh + " high colour risk(s); see colour_risks.csv");
        }

        return new Classification(Readiness.Auto, "all " + total + " mapping(s) Ok");
    }
}
