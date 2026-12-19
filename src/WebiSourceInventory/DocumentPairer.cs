namespace WebiSourceInventory;

/// <summary>An Oracle document and its Snowflake counterpart, found by name: <c>report1</c> and <c>report1_SF</c>.</summary>
public sealed record DocumentPair(DocumentRef Source, DocumentRef Target);

/// <summary>A document the pairer could not pair, and why.</summary>
public sealed record UnpairedDocument(DocumentRef Document, string Reason, string Detail);

/// <summary>
/// Pairs each Oracle document with the Snowflake document of the same name plus a suffix (default <c>_SF</c>).
/// Names must match exactly. A near match (letter case, surrounding spaces) is reported, never paired, and so is
/// a name that occurs more than once, because which pair is meant cannot be told. Pure: no I/O.
/// </summary>
public static class DocumentPairer
{
    public const string DefaultSuffix = "_SF";

    public const string NoTarget = "NoSnowflakeVersion";
    public const string NoSource = "NoOracleVersion";
    public const string Duplicate = "DuplicateName";
    public const string NearMatch = "NearMatch";

    public static (List<DocumentPair> Pairs, List<UnpairedDocument> Unpaired) Pair(IEnumerable<DocumentRef> documents, string suffix = DefaultSuffix)
    {
        if (suffix.Length == 0)
        {
            throw new ArgumentException("The suffix must not be empty.", nameof(suffix));
        }

        var all = documents.ToList();
        var byName = all.GroupBy(d => d.Name, StringComparer.Ordinal).ToDictionary(g => g.Key, g => g.ToList(), StringComparer.Ordinal);
        var byLooseName = all.GroupBy(d => Loose(d.Name), StringComparer.Ordinal).ToDictionary(g => g.Key, g => g.ToList(), StringComparer.Ordinal);

        var pairs = new List<DocumentPair>();
        var unpaired = new List<UnpairedDocument>();
        var used = new HashSet<int>();

        // Every document whose name ends with the suffix is a Snowflake version; every other one is an Oracle version.
        // A name such as "x_SF_SF" is the Snowflake version of "x_SF", which is itself a Snowflake version of "x":
        // only the outermost suffix is removed, so that pair is reported as an Oracle version with no partner.
        bool IsTarget(DocumentRef d) => d.Name.EndsWith(suffix, StringComparison.Ordinal) && d.Name.Length > suffix.Length;

        foreach (var source in all.Where(d => !IsTarget(d)).OrderBy(d => d.Name, StringComparer.Ordinal).ThenBy(d => d.Id))
        {
            var sameName = byName[source.Name];
            if (sameName.Count > 1)
            {
                unpaired.Add(new UnpairedDocument(source, Duplicate, $"{sameName.Count} documents are named \"{source.Name}\": IDs {Ids(sameName)}"));
                continue;
            }

            if (!byName.TryGetValue(source.Name + suffix, out var targets))
            {
                var near = byLooseName.GetValueOrDefault(Loose(source.Name + suffix)) ?? [];
                unpaired.Add(near.Count > 0
                    ? new UnpairedDocument(source, NearMatch, $"no \"{source.Name + suffix}\", but similar: {string.Join(", ", near.Select(n => $"\"{n.Name}\" ({n.Id})"))}")
                    : new UnpairedDocument(source, NoTarget, $"no document named \"{source.Name + suffix}\""));
                continue;
            }

            if (targets.Count > 1)
            {
                unpaired.Add(new UnpairedDocument(source, Duplicate, $"{targets.Count} documents are named \"{source.Name + suffix}\": IDs {Ids(targets)}"));
                continue;
            }

            pairs.Add(new DocumentPair(source, targets[0]));
            used.Add(source.Id);
            used.Add(targets[0].Id);
        }

        foreach (var target in all.Where(d => IsTarget(d) && !used.Contains(d.Id)).OrderBy(d => d.Name, StringComparer.Ordinal).ThenBy(d => d.Id))
        {
            var sourceName = target.Name[..^suffix.Length];
            var sameName = byName[target.Name];
            if (sameName.Count > 1)
            {
                unpaired.Add(new UnpairedDocument(target, Duplicate, $"{sameName.Count} documents are named \"{target.Name}\": IDs {Ids(sameName)}"));
            }
            else if (byName.TryGetValue(sourceName, out var named) && named.All(IsTarget))
            {
                unpaired.Add(new UnpairedDocument(target, NoSource, $"\"{sourceName}\" is itself a Snowflake version; no Oracle document for this one"));
            }
            else if (!byName.ContainsKey(sourceName))
            {
                var near = (byLooseName.GetValueOrDefault(Loose(sourceName)) ?? []).Where(n => !IsTarget(n)).ToList();
                unpaired.Add(near.Count > 0
                    ? new UnpairedDocument(target, NearMatch, $"no \"{sourceName}\", but similar: {string.Join(", ", near.Select(n => $"\"{n.Name}\" ({n.Id})"))}")
                    : new UnpairedDocument(target, NoSource, $"no document named \"{sourceName}\""));
            }

            // Otherwise the Oracle version exists but was itself reported (for example as a duplicate).
        }

        return (pairs, unpaired);
    }

    private static string Loose(string name) => name.Trim().ToUpperInvariant();

    private static string Ids(IEnumerable<DocumentRef> documents) => string.Join(", ", documents.Select(d => d.Id).Order());
}

/// <summary>Reads the pairs that inspect and verify work on, from document_pairs.csv or from stage 2's remap_results.csv.</summary>
public static class PairsFile
{
    public const string FileName = "document_pairs.csv";

    public static readonly string[] Header = ["SourceId", "CloneId", "Status", "SourceName", "TargetName", "SourceFolderId", "TargetFolderId"];

    /// <summary>
    /// Rows with Status "Paired" (written by the pair command) or "Remapped" (written by stage 2), with the
    /// document names when the file has them. Each pair once, in file order.
    /// </summary>
    public static List<(int SourceId, int CloneId, string SourceName, string TargetName)> Read(string path) =>
        Cli.ReadCsv(path)
            .Where(r => r.GetValueOrDefault("Status") is "Paired" or "Remapped")
            .Select(r => (int.Parse(r["SourceId"]), int.Parse(r["CloneId"]), r.GetValueOrDefault("SourceName") ?? string.Empty, r.GetValueOrDefault("TargetName") ?? string.Empty))
            .DistinctBy(p => (p.Item1, p.Item2))
            .ToList();

    /// <summary>--pairs wins; then --remap-results; then document_pairs.csv in --out if it exists; else remap_results.csv.</summary>
    public static string Resolve(IReadOnlyDictionary<string, string> options, string outDir)
    {
        if (options.TryGetValue("pairs", out var pairs)) { return pairs; }
        if (options.TryGetValue("remap-results", out var results)) { return results; }
        var paired = Path.Combine(outDir, FileName);
        return File.Exists(paired) ? paired : Path.Combine(outDir, "remap_results.csv");
    }
}
