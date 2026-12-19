namespace WebiSourceInventory;

/// <summary>Everything stage 4 reads from one document. Built the same way for an original and its clone.</summary>
public sealed class DocumentSnapshot
{
    public required int DocumentId { get; init; }

    /// <summary>(provider name, object) for every provider's dictionary, of any type.</summary>
    public List<(string Provider, DictionaryObject Object)> Objects { get; } = [];

    public List<VariableDetail> Variables { get; } = [];

    public List<AlerterDetail> Alerters { get; } = [];

    public bool AlertersUnavailable { get; set; }

    public List<PaletteRef> Palettes { get; } = [];

    public List<ReportRef> Reports { get; } = [];

    public List<ElementRef> Elements { get; } = [];

    /// <summary>Every data provider, so the comparison can tell which ones now run on another data source.</summary>
    public List<DataProviderRef> DataProviders { get; } = [];

    /// <summary>The SQL of each universe provider, by provider name.</summary>
    public Dictionary<string, QueryPlanDetail> QueryPlans { get; } = [];

    public List<FreeHandSqlDetail> FreeHandSql { get; } = [];

    /// <summary>The query definition XML of each UNX provider, by provider name.</summary>
    public Dictionary<string, string> QuerySpecs { get; } = [];

    /// <summary>The structure XML of each report tab, by report name.</summary>
    public Dictionary<string, string> ReportSpecs { get; } = [];

    /// <summary>Merged dimensions, input controls, report filters and palettes, compared as XML.</summary>
    public List<XmlBlob> Blobs { get; } = [];

    /// <summary>What could not be read, with the server's reason. Reported instead of failing the whole document.</summary>
    public List<string> Unread { get; } = [];

    /// <summary>Turns an expression ID (DP0.DO93 or a variable ID such as L6) into a name; null when it resolves to nothing.</summary>
    public string? ResolveName(string expressionId)
    {
        var obj = Objects.FirstOrDefault(o => o.Object.Id == expressionId);
        if (obj.Object is not null)
        {
            return $"[{obj.Provider}].[{obj.Object.Name}]";
        }

        var variable = Variables.FirstOrDefault(v => v.Id == expressionId);
        return variable is null ? null : $"[{variable.Name}]";
    }

    public static async Task<DocumentSnapshot> ReadAsync(RaylightClient client, int documentId, bool deep, CancellationToken ct)
    {
        var snapshot = new DocumentSnapshot { DocumentId = documentId };
        try
        {
            // Every provider type is read, not only UNX: an alerter or variable may use an object from an
            // Excel, UNV or free-hand SQL provider, and it must still resolve to a name.
            snapshot.DataProviders.AddRange(await client.GetDataProvidersAsync(documentId, ct));
            foreach (var dp in snapshot.DataProviders)
            {
                try
                {
                    var detail = await client.GetDataProviderXmlAsync(documentId, dp.Id, ct);
                    snapshot.Objects.AddRange(RaylightXml.ParseDictionary(detail).Select(o => (dp.Name, o)));
                    if (dp.DataSourceType == "fhsql")
                    {
                        snapshot.FreeHandSql.Add(new FreeHandSqlDetail(dp.Name, dp.DataSourceId, RaylightXml.ParseProperty(detail, "sql")));
                    }
                }
                catch (HttpRequestException ex) when (dp.DataSourceType != "unx")
                {
                    Console.Error.WriteLine($"[WARN] Doc {documentId}: dictionary of {dp.DataSourceType} provider {dp.Id} not read: {ex.Message}");
                }

                if (dp.DataSourceType is "unx" or "unv")
                {
                    await snapshot.TryReadAsync($"SQL of provider '{dp.Name}'",
                        async () => snapshot.QueryPlans[dp.Name] = await client.GetQueryPlanAsync(documentId, dp.Id, ct));
                }

                if (dp.DataSourceType == "unx")
                {
                    await snapshot.TryReadAsync($"query definition of provider '{dp.Name}'",
                        async () => snapshot.QuerySpecs[dp.Name] = await client.GetQuerySpecificationAsync(documentId, dp.Id, ct));
                }
            }

            snapshot.Variables.AddRange(await client.GetVariablesAsync(documentId, ct));

            var alerterIds = await client.GetAlerterIdsAsync(documentId, ct);
            snapshot.AlertersUnavailable = alerterIds is null;
            foreach (var id in alerterIds ?? [])
            {
                snapshot.Alerters.Add(await client.GetAlerterAsync(documentId, id, ct));
            }

            var palettes = await client.GetPalettesXmlAsync(documentId, ct);
            if (palettes is not null)
            {
                snapshot.Palettes.AddRange(RaylightXml.ParsePalettes(palettes));
                snapshot.Blobs.Add(new XmlBlob("Palette", "custom palettes", palettes));
            }

            await snapshot.TryReadBlobAsync("Link", "merged dimensions", () => client.GetLinksXmlAsync(documentId, ct));
            await snapshot.TryReadBlobAsync("InputControl", "document", () => client.GetDocumentInputControlsXmlAsync(documentId, ct));

            snapshot.Reports.AddRange(await client.GetReportsAsync(documentId, ct));
            foreach (var report in snapshot.Reports)
            {
                // A deep inspection asks for allInfo, which returns every element's style in this one call.
                snapshot.Elements.AddRange(await client.GetElementsAsync(documentId, report, allInfo: deep, ct));

                await snapshot.TryReadAsync($"layout of report '{report.Name}'",
                    async () => snapshot.ReportSpecs[report.Name] = await client.GetReportSpecificationAsync(documentId, report.Id, ct));
                await snapshot.TryReadBlobAsync("Filter", report.Name, () => client.GetReportDataFilterXmlAsync(documentId, report.Id, ct));
                await snapshot.TryReadBlobAsync("InputControl", report.Name, () => client.GetReportInputControlsXmlAsync(documentId, report.Id, ct));
            }

            return snapshot;
        }
        finally
        {
            try { await client.UnloadAsync(documentId); }
            catch (Exception ex) { Console.Error.WriteLine($"[WARN] Doc {documentId}: unload failed: {ex.Message}"); }
        }
    }

    /// <summary>Runs one optional read. A refusal by the server is recorded in <see cref="Unread"/> and the rest goes on.</summary>
    private async Task TryReadAsync(string what, Func<Task> read)
    {
        try
        {
            await read();
        }
        catch (Exception ex) when (ex is HttpRequestException or System.Xml.XmlException)
        {
            Unread.Add($"{what}: {ex.Message}");
        }
    }

    /// <summary>Reads one XML payload to compare as it is. Nothing is kept when the endpoint does not exist (null).</summary>
    private Task TryReadBlobAsync(string area, string item, Func<Task<string?>> read) =>
        TryReadAsync($"{area} ({item})", async () =>
        {
            var xml = await read();
            if (xml is not null)
            {
                Blobs.Add(new XmlBlob(area, item, xml));
            }
        });
}

/// <summary>Pure comparison of an original's snapshot with its remapped clone's.</summary>
public static class SnapshotComparer
{
    public static List<Finding> Compare(DocumentSnapshot original, DocumentSnapshot clone, bool deep, IReadOnlySet<string> charObjectNames)
    {
        var findings = new List<Finding>();

        // Objects: nothing dropped, no type or qualification change.
        var cloneObjects = ToLookup(clone.Objects, o => (o.Provider, o.Object.Name));
        foreach (var (provider, obj) in original.Objects)
        {
            var item = $"[{provider}].[{obj.Name}]";
            if (!cloneObjects.TryGetValue((provider, obj.Name), out var match))
            {
                findings.Add(new Finding("High", "Object", item, "in the original but not in the clone"));
            }
            else if (match.Object.DataType != obj.DataType || match.Object.Qualification != obj.Qualification)
            {
                findings.Add(new Finding("High", "Object", item,
                    $"was {obj.DataType}/{obj.Qualification}, now {match.Object.DataType}/{match.Object.Qualification}"));
            }
        }

        // Variables: same set, same formula, same type.
        var cloneVariables = ToLookup(clone.Variables, v => v.Name);
        foreach (var variable in original.Variables)
        {
            var item = $"[{variable.Name}]";
            if (!cloneVariables.TryGetValue(variable.Name, out var match))
            {
                findings.Add(new Finding("High", "Variable", item, "in the original but not in the clone"));
                continue;
            }

            if (match.Definition != variable.Definition)
            {
                findings.Add(new Finding("High", "Variable", item, $"formula changed. Original: {Clip(variable.Definition)} Clone: {Clip(match.Definition)}"));
            }

            if (match.DataType != variable.DataType || match.Qualification != variable.Qualification)
            {
                findings.Add(new Finding("High", "Variable", item,
                    $"was {variable.DataType}/{variable.Qualification}, now {match.DataType}/{match.Qualification}"));
            }

            var padded = FormulaScanner.PaddedComparisonLiterals(match.Definition);
            if (padded.Count > 0)
            {
                findings.Add(new Finding("Review", "Variable", item,
                    $"formula compares against literal(s) with trailing spaces: {string.Join(", ", padded.Select(p => "\"" + p + "\""))} in {Clip(match.Definition)}"));
            }

            var charRefs = charObjectNames.Where(n => match.Definition.Contains("[" + n + "]", StringComparison.OrdinalIgnoreCase)).ToList();
            if (charRefs.Count > 0)
            {
                findings.Add(new Finding("Review", "Variable", item, "formula uses former CHAR object(s): " + string.Join(", ", charRefs)));
            }
        }

        // Alerters: compared by what they are bound to (names), because provider IDs are renumbered before 4.2 SP3.
        if (original.AlertersUnavailable || clone.AlertersUnavailable)
        {
            findings.Add(new Finding("Info", "Alerter", "", "alerter endpoint returned 404; conditional formatting was not compared"));
        }
        else
        {
            var cloneAlerters = ToLookup(clone.Alerters, a => a.Name);
            foreach (var alerter in original.Alerters)
            {
                if (!cloneAlerters.TryGetValue(alerter.Name, out var match))
                {
                    findings.Add(new Finding("High", "Alerter", alerter.Name, "in the original but not in the clone"));
                    continue;
                }

                // Only a regression counts: a condition the original could not resolve either is not a loss.
                var unboundBefore = alerter.Rules.SelectMany(r => r.Conditions).Count(c => original.ResolveName(c.ExpressionId) is null);
                var unbound = match.Rules.SelectMany(r => r.Conditions).Where(c => clone.ResolveName(c.ExpressionId) is null).Select(c => c.ExpressionId).ToList();
                if (unbound.Count > unboundBefore)
                {
                    findings.Add(new Finding("High", "Alerter", alerter.Name, "condition no longer bound to an object or variable: " + string.Join(", ", unbound)));
                }

                var before = Signature(alerter, original);
                var after = Signature(match, clone);
                if (before != after)
                {
                    findings.Add(new Finding("High", "Alerter", alerter.Name, $"rules or colours changed. Original: {Clip(before)} Clone: {Clip(after)}"));
                }

                var charRefs = match.Rules.SelectMany(r => r.Conditions).Select(c => clone.Objects.FirstOrDefault(o => o.Object.Id == c.ExpressionId).Object?.Name)
                    .OfType<string>().Where(charObjectNames.Contains).Distinct().ToList();
                if (charRefs.Count > 0 && match.Rules.Any(r => r.Colours.Count > 0))
                {
                    findings.Add(new Finding("Review", "Alerter", alerter.Name, "colour depends on former CHAR object(s): " + string.Join(", ", charRefs)));
                }
            }
        }

        // Palettes.
        var clonePalettes = ToLookup(clone.Palettes, p => p.Name);
        foreach (var palette in original.Palettes)
        {
            if (!clonePalettes.TryGetValue(palette.Name, out var match) || match.ColourCount != palette.ColourCount)
            {
                findings.Add(new Finding("Review", "Palette", palette.Name, "custom palette missing or its colour count changed in the clone"));
            }
        }

        // Reports and elements: same structure; with a deep inspection, same static colours.
        var cloneElements = ToLookup(clone.Elements, e => (e.ReportName, e.Id));
        foreach (var report in original.Reports.Where(r => clone.Reports.All(c => c.Name != r.Name)))
        {
            findings.Add(new Finding("High", "Report", report.Name, "report tab in the original but not in the clone"));
        }

        foreach (var element in original.Elements)
        {
            var item = $"{element.ReportName} / element {element.Id} ({element.Type} {element.Name})".TrimEnd();
            if (!cloneElements.TryGetValue((element.ReportName, element.Id), out var match))
            {
                findings.Add(new Finding("High", "Element", item, "in the original but not in the clone"));
            }
            else if (match.Type != element.Type)
            {
                findings.Add(new Finding("High", "Element", item, $"type changed from {element.Type} to {match.Type}"));
            }
            else if (deep && !match.Colours.SequenceEqual(element.Colours))
            {
                findings.Add(new Finding("High", "Colour", item,
                    $"static colours differ. Original: {Clip(string.Join(" ", element.Colours))} Clone: {Clip(string.Join(" ", match.Colours))}"));
            }
        }

        return findings;
    }

    private static string Signature(AlerterDetail alerter, DocumentSnapshot owner) =>
        string.Join(" || ", alerter.Rules.Select(rule =>
            string.Join(" & ", rule.Conditions.Select(c =>
                $"{owner.ResolveName(c.ExpressionId) ?? "?"} {c.Operator} {string.Join("|", c.Operands.Select(o => "[" + o + "]"))}" +
                (c.TargetExpressionId.Length > 0 ? " -> " + (owner.ResolveName(c.TargetExpressionId) ?? "?") : string.Empty)))
            + (rule.Formula.Length > 0 ? " formula " + rule.Formula : string.Empty)
            + " => " + string.Join(" ", rule.Colours)));

    private static Dictionary<TKey, T> ToLookup<T, TKey>(IEnumerable<T> items, Func<T, TKey> key) where TKey : notnull =>
        items.GroupBy(key).ToDictionary(g => g.Key, g => g.First());

    private static string Clip(string text) => text.Length > 160 ? text[..160] + "..." : text;
}
