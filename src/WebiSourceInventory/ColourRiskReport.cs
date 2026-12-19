namespace WebiSourceInventory;

/// <summary>
/// Lists where a document's colours depend on something the repoint can change.
/// Static cell formatting is not listed: a change source does not rewrite it. What is listed is
/// conditional formatting (alerters), whose colour only appears while its condition is true, and
/// custom palettes, which are informational.
/// </summary>
public static class ColourRiskReport
{
    public const string High = "High";
    public const string Review = "Review";

    public static List<ColourRisk> Evaluate(DocumentInventory doc)
    {
        var risks = new List<ColourRisk>();
        var inScope = doc.DataProviders.Where(dp => dp.InScope).ToList();
        var inScopeIds = inScope.Select(dp => dp.DataProvider.Id).ToHashSet();
        var allProviderIds = doc.DataProviders.Select(dp => dp.DataProvider.Id).ToHashSet();

        // Dictionary ID (DP0.DO93) -> object, and data source object ID -> proposed mapping status.
        var objects = inScope.SelectMany(dp => dp.Dictionary).GroupBy(o => o.Id).ToDictionary(g => g.Key, g => g.First());
        var statusBySourceId = inScope.SelectMany(dp => dp.Mappings).GroupBy(m => m.SourceId).ToDictionary(g => g.Key, g => g.First().Status);

        if (doc.AlertersUnavailable)
        {
            risks.Add(new ColourRisk("Alerters", "", "", "", "", "", "", "", "", "Unknown",
                "alerter endpoint returned 404 on this server; conditional formatting was not inspected"));
        }

        foreach (var alerter in doc.Alerters)
        {
            foreach (var rule in alerter.Rules)
            {
                var colours = string.Join(" ", rule.Colours);
                if (rule.Formula.Length > 0)
                {
                    var (risk, reason) = rule.Colours.Count == 0
                        ? ("None", "rule sets no colour")
                        : FormulaScanner.PaddedComparisonLiterals(rule.Formula).Count > 0
                            ? (High, "formula compares against a literal with trailing spaces")
                            : (Review, "formula-based rule; objects it uses were not resolved");
                    risks.Add(new ColourRisk("AlerterFormula", alerter.Id, alerter.Name, "", "", "", "", rule.Formula, colours, risk, reason));
                }

                foreach (var condition in rule.Conditions)
                {
                    objects.TryGetValue(condition.ExpressionId, out var obj);
                    var (risk, reason) = rule.Colours.Count == 0
                        ? ("None", "rule sets no colour")
                        : Assess(condition, obj, inScopeIds, allProviderIds, statusBySourceId);
                    risks.Add(new ColourRisk("AlerterCondition", alerter.Id, alerter.Name, condition.ExpressionId,
                        obj?.Name ?? "", obj?.DataType ?? "", condition.Operator,
                        string.Join(" | ", condition.Operands.Select(o => "[" + o + "]")), colours, risk, reason));
                }
            }
        }

        foreach (var palette in doc.Palettes)
        {
            risks.Add(new ColourRisk("Palette", palette.Id, palette.Name, "", "", "", "", "", $"{palette.ColourCount} colour(s)", "Info",
                "custom palette; confirm chart colours in the before/after comparison"));
        }

        return risks;
    }

    private static (string Risk, string Reason) Assess(
        AlerterCondition condition, DictionaryObject? obj, HashSet<string> inScopeIds, HashSet<string> allProviderIds,
        Dictionary<string, string> statusBySourceId)
    {
        var providerId = condition.ExpressionId.Split('.')[0];
        if (!inScopeIds.Contains(providerId))
        {
            return allProviderIds.Contains(providerId)
                ? ("None", "object is on a provider that is not being moved")
                : (Review, "condition is on a variable or unresolved expression; it may depend on a moved object");
        }

        if (obj is null)
        {
            return (Review, "object not found in the provider dictionary");
        }

        if (statusBySourceId.TryGetValue(obj.DataSourceObjectId, out var status) && !status.Equals("Ok", StringComparison.OrdinalIgnoreCase))
        {
            return (High, status.Equals("Not found", StringComparison.OrdinalIgnoreCase)
                ? "object has no target and would be removed; the alerter loses its condition"
                : $"object mapping is {status}; the alerter may bind to the wrong object");
        }

        if (condition.Operands.Any(o => o.Length > 0 && o != o.Trim()))
        {
            return (High, "operand has leading or trailing spaces; it will not match unpadded Snowflake values");
        }

        if (obj.DataType.Equals("String", StringComparison.OrdinalIgnoreCase))
        {
            return (Review, "string comparison; result depends on padding and empty-string handling in the Snowflake data");
        }

        return ("Low", "non-string comparison on a cleanly mapped object");
    }
}
