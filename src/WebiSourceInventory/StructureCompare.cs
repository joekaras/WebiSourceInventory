using System.Text.RegularExpressions;
using System.Xml;
using System.Xml.Linq;

namespace WebiSourceInventory;

/// <summary>How <see cref="XmlFlattener"/> turns an XML payload into comparable lines.</summary>
public sealed record FlattenOptions
{
    /// <summary>Attributes that identify an element. The first one present is put into the path, as in VTABLE[21].</summary>
    public IReadOnlyList<string> KeyAttributes { get; init; } = [];

    /// <summary>Attributes left out, by local name: identifiers that legitimately differ between two documents.</summary>
    public Func<string, bool> IgnoreAttribute { get; init; } = _ => false;

    /// <summary>Elements left out with everything below them, by local name.</summary>
    public Func<string, bool> IgnoreElement { get; init; } = _ => false;

    /// <summary>Applied to every attribute value and text, for example to turn DP0.DO1 into an object name.</summary>
    public Func<string, string> MapValue { get; init; } = value => value;
}

/// <summary>One element of a flattened XML payload: its local name, and the line that describes it.</summary>
public sealed record FlatLine(string Element, string Line);

/// <summary>
/// Turns XML into one line per element: its path from the root, its attributes in name order, and its text.
/// Two payloads with the same lines describe the same thing, whatever their namespaces and indentation.
/// </summary>
public static class XmlFlattener
{
    public static List<FlatLine> Flatten(string xml, FlattenOptions? options = null)
    {
        options ??= new FlattenOptions();
        var lines = new List<FlatLine>();
        var root = XDocument.Parse(xml, LoadOptions.PreserveWhitespace).Root;
        if (root is not null)
        {
            Walk(root, string.Empty, options, lines);
        }

        return lines;
    }

    private static void Walk(XElement element, string parentPath, FlattenOptions options, List<FlatLine> lines)
    {
        var name = element.Name.LocalName;
        if (options.IgnoreElement(name))
        {
            return;
        }

        var attributes = element.Attributes().Where(a => !a.IsNamespaceDeclaration).ToList();
        var key = options.KeyAttributes.Select(k => attributes.FirstOrDefault(a => a.Name.LocalName == k)).FirstOrDefault(a => a is not null);
        var path = (parentPath.Length == 0 ? string.Empty : parentPath + "/") + (key is null ? name : $"{name}[{key.Value}]");

        var line = path + string.Concat(attributes
            .Where(a => a != key && !options.IgnoreAttribute(a.Name.LocalName))
            .OrderBy(a => a.Name.LocalName, StringComparer.Ordinal)
            .Select(a => $" @{a.Name.LocalName}={options.MapValue(a.Value)}"));

        // Text of a leaf is kept exactly: leading and trailing spaces in a value are meaningful.
        // Text between child elements is indentation unless it has content.
        var text = string.Concat(element.Nodes().OfType<XText>()
            .Where(t => !element.HasElements || !string.IsNullOrWhiteSpace(t.Value))
            .Select(t => element.HasElements ? t.Value.Trim() : t.Value));
        if (text.Length > 0)
        {
            line += " = " + options.MapValue(text);
        }

        lines.Add(new FlatLine(name, line));
        foreach (var child in element.Elements())
        {
            Walk(child, path, options, lines);
        }
    }
}

/// <summary>
/// The lines found on one side only when two lists are compared as multisets, so an inserted line does
/// not make every later line look different. OrderDiffers is set when the lines match but not their order.
/// </summary>
public sealed record LineDiff(IReadOnlyList<string> OnlyInOriginal, IReadOnlyList<string> OnlyInClone, bool OrderDiffers)
{
    public bool Same => OnlyInOriginal.Count == 0 && OnlyInClone.Count == 0 && !OrderDiffers;

    public static LineDiff Compare(IReadOnlyList<string> original, IReadOnlyList<string> clone)
    {
        var unmatched = new Dictionary<string, int>(StringComparer.Ordinal);
        foreach (var line in original)
        {
            unmatched[line] = unmatched.GetValueOrDefault(line) + 1;
        }

        var onlyInClone = new List<string>();
        foreach (var line in clone)
        {
            if (unmatched.TryGetValue(line, out var n) && n > 0) { unmatched[line] = n - 1; }
            else { onlyInClone.Add(line); }
        }

        var onlyInOriginal = new List<string>();
        foreach (var line in original)
        {
            if (unmatched.TryGetValue(line, out var n) && n > 0)
            {
                onlyInOriginal.Add(line);
                unmatched[line] = n - 1;
            }
        }

        return new LineDiff(onlyInOriginal, onlyInClone,
            onlyInOriginal.Count == 0 && onlyInClone.Count == 0 && !original.SequenceEqual(clone));
    }
}

/// <summary>
/// The second half of stage 4: generated SQL, free-hand SQL, query definitions, report layout and cell
/// formulas, merged dimensions, input controls, report filters and palette colours. Pure: works on two snapshots.
/// </summary>
public static partial class StructureComparer
{
    private const int SampleLines = 3;

    // Universe and query identifiers differ between the Oracle and the Snowflake universe; names are what must match.
    private static readonly FlattenOptions QuerySpecOptions = new()
    {
        KeyAttributes = ["name"],
        IgnoreAttribute = name => name.EndsWith("identifier", StringComparison.OrdinalIgnoreCase) || name.EndsWith("Id", StringComparison.Ordinal) || name == "id",
    };

    public static (List<Finding> Findings, List<DetailLine> Details) Compare(DocumentSnapshot original, DocumentSnapshot clone)
    {
        var findings = new List<Finding>();
        var details = new List<DetailLine>();

        findings.AddRange(original.Unread.Select(note => new Finding("Info", "NotCompared", "original", note)));
        findings.AddRange(clone.Unread.Select(note => new Finding("Info", "NotCompared", "clone", note)));

        CompareGeneratedSql(original, clone, findings);
        CompareFreeHandSql(original, clone, findings);

        foreach (var provider in original.QuerySpecs.Keys.Intersect(clone.QuerySpecs.Keys).Order())
        {
            CompareXml("Query", "Review", provider, original.QuerySpecs[provider], clone.QuerySpecs[provider],
                QuerySpecOptions, QuerySpecOptions, _ => "Query", findings, details);
        }

        var originalNames = Resolver(original);
        var cloneNames = Resolver(clone);

        // A cell's CONTENT is its formula; everything else in the report structure is layout.
        foreach (var report in original.ReportSpecs.Keys.Intersect(clone.ReportSpecs.Keys).Order())
        {
            CompareXml("Layout", "High", report, original.ReportSpecs[report], clone.ReportSpecs[report],
                new FlattenOptions { KeyAttributes = ["bId", "rId"], MapValue = originalNames },
                new FlattenOptions { KeyAttributes = ["bId", "rId"], MapValue = cloneNames },
                element => element == "CONTENT" ? "Formula" : "Layout", findings, details);
        }

        var cloneBlobs = clone.Blobs.GroupBy(b => (b.Area, b.Item)).ToDictionary(g => g.Key, g => g.First());
        foreach (var blob in original.Blobs)
        {
            if (cloneBlobs.TryGetValue((blob.Area, blob.Item), out var match))
            {
                CompareXml(blob.Area, "High", blob.Item, blob.Xml, match.Xml,
                    BlobOptions(blob.Area, originalNames), BlobOptions(blob.Area, cloneNames), _ => blob.Area, findings, details);
            }
            else
            {
                findings.Add(new Finding("Info", "NotCompared", blob.Item, $"{blob.Area}: read from the original but not from the clone"));
            }
        }

        return (findings, details);
    }

    private static void CompareGeneratedSql(DocumentSnapshot original, DocumentSnapshot clone, List<Finding> findings)
    {
        foreach (var provider in original.QueryPlans.Keys.Union(clone.QueryPlans.Keys).Order())
        {
            original.QueryPlans.TryGetValue(provider, out var before);
            if (!clone.QueryPlans.TryGetValue(provider, out var after))
            {
                findings.Add(new Finding("Info", "NotCompared", provider, "SQL: read from the original but not from the clone"));
                continue;
            }

            if (before is null)
            {
                findings.Add(new Finding("Info", "NotCompared", provider, "SQL: read from the clone but not from the original"));
            }
            else if (before.Custom != after.Custom)
            {
                findings.Add(new Finding("High", "Sql", provider,
                    $"custom SQL was {(before.Custom ? "on" : "off")} in the original and is {(after.Custom ? "on" : "off")} in the clone"));
            }
            else if (before.Statements.Count != after.Statements.Count)
            {
                findings.Add(new Finding("Review", "Sql", provider, $"the original runs {before.Statements.Count} statement(s), the clone {after.Statements.Count}"));
            }
            else if (before.Shape != after.Shape)
            {
                findings.Add(new Finding("Review", "Sql", provider, $"statements are combined differently. Original: {Clip(before.Shape)} Clone: {Clip(after.Shape)}"));
            }

            // Only SQL that now runs somewhere else is expected to be Snowflake SQL.
            if (!Repointed(original, clone, provider))
            {
                continue;
            }

            var hits = after.Statements.SelectMany(OracleSqlScanner.Scan).DistinctBy(h => h.Token).ToList();
            if (hits.Any(h => h.Unsupported))
            {
                findings.Add(new Finding("High", "Sql", provider,
                    "SQL for the new data source uses Oracle syntax Snowflake does not accept as written: " + OracleSqlScanner.Describe(hits.Where(h => h.Unsupported))));
            }

            if (after.Custom)
            {
                var check = hits.Where(h => !h.Unsupported).ToList();
                findings.Add(new Finding("Review", "Sql", provider,
                    "custom (hand-edited) SQL is not regenerated from the universe; read it" + (check.Count > 0 ? ". Check: " + OracleSqlScanner.Describe(check) : string.Empty)));
            }
        }
    }

    private static void CompareFreeHandSql(DocumentSnapshot original, DocumentSnapshot clone, List<Finding> findings)
    {
        var cloneSql = clone.FreeHandSql.GroupBy(f => f.Provider).ToDictionary(g => g.Key, g => g.First());
        foreach (var before in original.FreeHandSql)
        {
            if (!cloneSql.TryGetValue(before.Provider, out var after))
            {
                findings.Add(new Finding("High", "FreeHandSql", before.Provider, "in the original but not in the clone"));
                continue;
            }

            var hits = OracleSqlScanner.Scan(after.Sql);
            if (after.ConnectionId == before.ConnectionId)
            {
                findings.Add(new Finding("Review", "FreeHandSql", before.Provider,
                    $"still on connection {after.ConnectionId}, the same as the original: not migrated" +
                    (hits.Count > 0 ? ". To rewrite: " + OracleSqlScanner.Describe(hits) : string.Empty)));
                continue;
            }

            if (hits.Any(h => h.Unsupported))
            {
                findings.Add(new Finding("High", "FreeHandSql", before.Provider,
                    $"moved to connection {after.ConnectionId} but uses Oracle syntax Snowflake does not accept as written: " + OracleSqlScanner.Describe(hits.Where(h => h.Unsupported))));
            }

            if (hits.Any(h => !h.Unsupported))
            {
                findings.Add(new Finding("Review", "FreeHandSql", before.Provider,
                    $"moved to connection {after.ConnectionId}; check: " + OracleSqlScanner.Describe(hits.Where(h => !h.Unsupported))));
            }
        }
    }

    /// <summary>True when the clone's provider is on a different data source from the original's provider of the same name.</summary>
    private static bool Repointed(DocumentSnapshot original, DocumentSnapshot clone, string provider)
    {
        var before = original.DataProviders.FirstOrDefault(dp => dp.Name == provider);
        var after = clone.DataProviders.FirstOrDefault(dp => dp.Name == provider);
        return before is not null && after is not null && before.DataSourceId != after.DataSourceId;
    }

    private static void CompareXml(
        string area, string severity, string item, string originalXml, string cloneXml,
        FlattenOptions originalOptions, FlattenOptions cloneOptions, Func<string, string> areaOf,
        List<Finding> findings, List<DetailLine> details)
    {
        List<FlatLine> before;
        List<FlatLine> after;
        try
        {
            before = XmlFlattener.Flatten(originalXml, originalOptions);
            after = XmlFlattener.Flatten(cloneXml, cloneOptions);
        }
        catch (XmlException ex)
        {
            findings.Add(new Finding("Info", "NotCompared", item, $"{area}: the server's answer was not XML: {ex.Message}"));
            return;
        }

        var diff = LineDiff.Compare(before.Select(l => l.Line).ToList(), after.Select(l => l.Line).ToList());
        if (diff.Same)
        {
            return;
        }

        if (diff.OrderDiffers)
        {
            findings.Add(new Finding("Review", area, item, "same content, in a different order"));
            return;
        }

        // A line always belongs to one kind of element, because the element's name ends its path.
        var elementOf = before.Concat(after).GroupBy(l => l.Line).ToDictionary(g => g.Key, g => g.First().Element);
        var lines = diff.OnlyInOriginal.Select(line => (Side: "Original", Line: line))
            .Concat(diff.OnlyInClone.Select(line => (Side: "Clone", Line: line)))
            .Select(x => (Area: areaOf(elementOf[x.Line]), x.Side, x.Line))
            .ToList();

        foreach (var group in lines.GroupBy(x => x.Area))
        {
            var inOriginal = group.Where(x => x.Side == "Original").Select(x => x.Line).ToList();
            var inClone = group.Where(x => x.Side == "Clone").Select(x => x.Line).ToList();
            findings.Add(new Finding(severity, group.Key, item,
                $"{inOriginal.Count} line(s) only in the original, {inClone.Count} only in the clone." +
                (inOriginal.Count > 0 ? " Original: " + Clip(string.Join(" | ", inOriginal.Take(SampleLines))) : string.Empty) +
                (inClone.Count > 0 ? " Clone: " + Clip(string.Join(" | ", inClone.Take(SampleLines))) : string.Empty)));
        }

        details.AddRange(lines.Select(x => new DetailLine(x.Area, item, x.Side, x.Line)));
    }

    private static FlattenOptions BlobOptions(string area, Func<string, string> names) => new()
    {
        MapValue = names,
        IgnoreElement = area switch
        {
            "Link" => name => name == "dataSourceObjectId", // The universe's own ID for the object.
            "Palette" => name => name == "id",              // Palettes are matched by name and colours.
            _ => _ => false,
        },
    };

    /// <summary>Replaces dictionary IDs such as DP0.DO1 by [provider].[object], because a repoint may renumber them.</summary>
    private static Func<string, string> Resolver(DocumentSnapshot owner)
    {
        var names = owner.Objects.GroupBy(o => o.Object.Id).ToDictionary(g => g.Key, g => $"[{g.First().Provider}].[{g.First().Object.Name}]");
        return value => value.Contains(".DO", StringComparison.Ordinal)
            ? DictionaryId().Replace(value, m => names.GetValueOrDefault(m.Value, m.Value))
            : value;
    }

    private static string Clip(string text) => text.Length > 240 ? text[..240] + "..." : text;

    [GeneratedRegex(@"\bDP\d+\.DO[0-9A-Za-z]+\b")]
    private static partial Regex DictionaryId();
}
