package webisourceinventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import webisourceinventory.Models.AlerterCondition;
import webisourceinventory.Models.ColourRisk;
import webisourceinventory.Models.DictionaryObject;
import webisourceinventory.Models.DocumentInventory;

/**
 * Lists where a document's colours depend on something the repoint can change.
 * Static cell formatting is not listed: a change source does not rewrite it. What is listed is
 * conditional formatting (alerters), whose colour only appears while its condition is true, and
 * custom palettes, which are informational.
 */
public final class ColourRiskReport {
    public static final String HIGH = "High";
    public static final String REVIEW = "Review";

    private ColourRiskReport() {
    }

    private record Rating(String risk, String reason) {
    }

    public static List<ColourRisk> evaluate(DocumentInventory doc) {
        var risks = new ArrayList<ColourRisk>();
        var inScope = doc.dataProviders.stream().filter(dp -> dp.inScope).toList();
        var inScopeIds = inScope.stream().map(dp -> dp.dataProvider.id()).collect(Collectors.toSet());
        var allProviderIds = doc.dataProviders.stream().map(dp -> dp.dataProvider.id()).collect(Collectors.toSet());

        // Dictionary ID (DP0.DO93) -> object, and data source object ID -> proposed mapping status.
        var objects = new HashMap<String, DictionaryObject>();
        inScope.stream().flatMap(dp -> dp.dictionary.stream()).forEach(o -> objects.putIfAbsent(o.id(), o));
        var statusBySourceId = new HashMap<String, String>();
        inScope.stream().flatMap(dp -> dp.mappings.stream()).forEach(m -> statusBySourceId.putIfAbsent(m.sourceId(), m.status()));

        if (doc.alertersUnavailable) {
            risks.add(new ColourRisk("Alerters", "", "", "", "", "", "", "", "", "Unknown",
                    "alerter endpoint returned 404 on this server; conditional formatting was not inspected"));
        }

        for (var alerter : doc.alerters) {
            for (var rule : alerter.rules()) {
                var colours = String.join(" ", rule.colours());
                if (!rule.formula().isEmpty()) {
                    var rating = rule.colours().isEmpty()
                            ? new Rating("None", "rule sets no colour")
                            : !FormulaScanner.paddedComparisonLiterals(rule.formula()).isEmpty()
                            ? new Rating(HIGH, "formula compares against a literal with trailing spaces")
                            : new Rating(REVIEW, "formula-based rule; objects it uses were not resolved");
                    risks.add(new ColourRisk("AlerterFormula", alerter.id(), alerter.name(), "", "", "", "", rule.formula(), colours, rating.risk, rating.reason));
                }

                for (var condition : rule.conditions()) {
                    var obj = objects.get(condition.expressionId());
                    var rating = rule.colours().isEmpty()
                            ? new Rating("None", "rule sets no colour")
                            : assess(condition, obj, inScopeIds, allProviderIds, statusBySourceId);
                    risks.add(new ColourRisk("AlerterCondition", alerter.id(), alerter.name(), condition.expressionId(),
                            obj == null ? "" : obj.name(), obj == null ? "" : obj.dataType(), condition.operator(),
                            condition.operands().stream().map(o -> "[" + o + "]").collect(Collectors.joining(" | ")), colours, rating.risk, rating.reason));
                }
            }
        }

        for (var palette : doc.palettes) {
            risks.add(new ColourRisk("Palette", palette.id(), palette.name(), "", "", "", "", "", palette.colourCount() + " colour(s)", "Info",
                    "custom palette; confirm chart colours in the before/after comparison"));
        }

        return risks;
    }

    private static Rating assess(
            AlerterCondition condition, DictionaryObject obj, Set<String> inScopeIds, Set<String> allProviderIds,
            Map<String, String> statusBySourceId) {
        var providerId = condition.expressionId().split("\\.", -1)[0];
        if (!inScopeIds.contains(providerId)) {
            return allProviderIds.contains(providerId)
                    ? new Rating("None", "object is on a provider that is not being moved")
                    : new Rating(REVIEW, "condition is on a variable or unresolved expression; it may depend on a moved object");
        }

        if (obj == null) {
            return new Rating(REVIEW, "object not found in the provider dictionary");
        }

        var status = statusBySourceId.get(obj.dataSourceObjectId());
        if (status != null && !status.equalsIgnoreCase("Ok")) {
            return new Rating(HIGH, status.equalsIgnoreCase("Not found")
                    ? "object has no target and would be removed; the alerter loses its condition"
                    : "object mapping is " + status + "; the alerter may bind to the wrong object");
        }

        if (condition.operands().stream().anyMatch(o -> !o.isEmpty() && !o.equals(Text.trim(o)))) {
            return new Rating(HIGH, "operand has leading or trailing spaces; it will not match unpadded Snowflake values");
        }

        if (obj.dataType().equalsIgnoreCase("String")) {
            return new Rating(REVIEW, "string comparison; result depends on padding and empty-string handling in the Snowflake data");
        }

        return new Rating("Low", "non-string comparison on a cleanly mapped object");
    }
}
