using System.Text;
using WebiSourceInventory;

// Stage 0: read-only inventory of WebI documents ahead of an Oracle -> Snowflake universe repoint.
// Writes four CSV files; changes nothing on the BI server.
// "clone" as the first argument runs stage 1 instead (see CloneCommand).

if (args.Length > 0 && args[0].Equals("pair", StringComparison.OrdinalIgnoreCase))
{
    return await PairCommand.RunAsync(args[1..]);
}

if (args.Length > 0 && args[0].Equals("clone", StringComparison.OrdinalIgnoreCase))
{
    return await CloneCommand.RunAsync(args[1..]);
}

if (args.Length > 0 && args[0].Equals("remap", StringComparison.OrdinalIgnoreCase))
{
    return await RemapCommand.RunAsync(args[1..]);
}

if (args.Length > 0 && args[0].Equals("inspect", StringComparison.OrdinalIgnoreCase))
{
    return await InspectCommand.RunAsync(args[1..]);
}

if (args.Length > 0 && args[0].Equals("verify", StringComparison.OrdinalIgnoreCase))
{
    return await VerifyCommand.RunAsync(args[1..]);
}

var options = ParseArgs(args);
if (options is null)
{
    Console.Error.WriteLine(
        """
        Usage:
          WebiSourceInventory --base-url http://server:6405/biprws --user NAME
                              --target-datasource-id ID
                              [--source-datasource-ids ID,ID] [--doc-ids-file FILE]
                              [--auth secEnterprise] [--out DIR]

          --target-datasource-id   Snowflake universe ID to propose mappings against.
          --source-datasource-ids  Oracle universe IDs. Only providers on these are in scope.
                                   Omitted: every unx provider is in scope.
          --doc-ids-file           One document ID per line. Omitted: all documents the user can see.
          Password: BO_PASSWORD environment variable, otherwise prompted. Never a command-line argument.

          WebiSourceInventory pair ...    Pair each Oracle document with its Snowflake version by name (report1, report1_SF). Read-only.
          WebiSourceInventory clone ...   Stage 1: copy documents. Run "clone" with no options for its usage.
          WebiSourceInventory remap ...   Stage 2: repoint the Auto clones. Run "remap" with no options for its usage.
          WebiSourceInventory inspect ... Stage 4: compare each pair without running it: structure, formulas, SQL, with suggested fixes (read-only).
          WebiSourceInventory verify ...  Stage 5: refresh copies of both documents of each pair, compare data, displayed values, colours, charts.
        """);
    return 2;
}

var password = Environment.GetEnvironmentVariable("BO_PASSWORD") ?? Cli.PromptPassword();
using var cts = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) => { e.Cancel = true; cts.Cancel(); };

using var client = new RaylightClient(options.BaseUrl);
await client.LogonAsync(options.User, password, options.Auth, cts.Token);

var inventories = new List<DocumentInventory>();
try
{
    var documents = options.DocIdsFile is null
        ? await client.ListDocumentsAsync(cts.Token)
        : File.ReadLines(options.DocIdsFile)
            .Select(l => l.Trim())
            .Where(l => l.Length > 0)
            .Select(l => new DocumentRef(int.Parse(l), string.Empty, string.Empty))
            .ToList();

    Console.WriteLine($"{documents.Count} document(s) to inventory.");
    foreach (var document in documents)
    {
        cts.Token.ThrowIfCancellationRequested();
        inventories.Add(await InventoryDocumentAsync(client, document, options, cts.Token));
    }
}
finally
{
    try { await client.LogoffAsync(); }
    catch (Exception ex) { Console.Error.WriteLine($"[WARN] Logoff failed: {ex.Message}"); }
}

Directory.CreateDirectory(options.OutDir);
var colourRisks = inventories.ToDictionary(doc => doc, ColourRiskReport.Evaluate);
Cli.WriteCsv(Path.Combine(options.OutDir, "documents.csv"),
    ["DocumentId", "DocumentName", "FolderId", "Readiness", "Reason", "DataProviders", "InScope", "FreeHandSql", "Ok", "Ambiguous", "NotFound",
     "ColourHigh", "ColourReview", "AlertersInspected", "Error"],
    inventories.Select(doc =>
    {
        var risks = colourRisks[doc];
        var (readiness, reason) = doc.Error is null
            ? ReadinessClassifier.Classify(doc)
            : (Readiness.Error, "inventory incomplete");
        return new[]
        {
            doc.Document.Id.ToString(), doc.Document.Name, doc.Document.FolderId, readiness.ToString(), reason,
            doc.DataProviders.Count.ToString(), doc.DataProviders.Count(dp => dp.InScope).ToString(), doc.CountType("fhsql").ToString(),
            doc.CountStatus("Ok").ToString(), doc.CountStatus("Ambiguous").ToString(), doc.CountStatus("Not found").ToString(),
            risks.Count(r => r.Risk == ColourRiskReport.High).ToString(), risks.Count(r => r.Risk == ColourRiskReport.Review).ToString(),
            doc.Error is not null || !doc.DataProviders.Any(dp => dp.InScope) ? "n/a" : doc.AlertersUnavailable ? "N" : "Y",
            doc.Error ?? string.Empty,
        };
    }));

Cli.WriteCsv(Path.Combine(options.OutDir, "colour_risks.csv"),
    ["DocumentId", "Kind", "Id", "Name", "ExpressionId", "ObjectName", "DataType", "Operator", "Operands", "Colours", "Risk", "Reason"],
    inventories.SelectMany(doc => colourRisks[doc].Select(r => new[]
    {
        doc.Document.Id.ToString(), r.Kind, r.Id, r.Name, r.ExpressionId, r.ObjectName, r.DataType, r.Operator, r.Operands, r.Colours, r.Risk, r.Reason,
    })));

Cli.WriteCsv(Path.Combine(options.OutDir, "dataproviders.csv"),
    ["DocumentId", "DataProviderId", "DataProviderName", "DataSourceId", "DataSourceType", "InScope"],
    inventories.SelectMany(doc => doc.DataProviders.Select(dp => new[]
    {
        doc.Document.Id.ToString(), dp.DataProvider.Id, dp.DataProvider.Name, dp.DataProvider.DataSourceId,
        dp.DataProvider.DataSourceType, dp.InScope ? "Y" : "N",
    })));

Cli.WriteCsv(Path.Combine(options.OutDir, "mappings.csv"),
    ["DocumentId", "DataProviderId", "Status", "SourceObjectId", "SourceObjectName", "DataType", "Qualification", "TargetObjectId"],
    inventories.SelectMany(doc => doc.DataProviders.SelectMany(dp =>
    {
        var byId = dp.Dictionary
            .Where(o => o.DataSourceObjectId.Length > 0)
            .GroupBy(o => o.DataSourceObjectId)
            .ToDictionary(g => g.Key, g => g.First());
        return dp.Mappings.Select(m =>
        {
            byId.TryGetValue(m.SourceId, out var obj);
            return new[]
            {
                doc.Document.Id.ToString(), dp.DataProvider.Id, m.Status, m.SourceId,
                obj?.Name ?? string.Empty, obj?.DataType ?? string.Empty, obj?.Qualification ?? string.Empty, m.TargetId,
            };
        });
    })));

Console.WriteLine($"Wrote documents.csv, dataproviders.csv, mappings.csv, colour_risks.csv to {Path.GetFullPath(options.OutDir)}");
return inventories.Any(d => d.Error is not null) ? 1 : 0;

static async Task<DocumentInventory> InventoryDocumentAsync(RaylightClient client, DocumentRef document, Options options, CancellationToken ct)
{
    var inventory = new DocumentInventory { Document = document };
    try
    {
        if (document.Name.Length == 0)
        {
            inventory = new DocumentInventory { Document = await client.GetDocumentAsync(document.Id, ct) with { Id = document.Id } };
        }

        foreach (var dp in await client.GetDataProvidersAsync(document.Id, ct))
        {
            var isUniverse = dp.DataSourceType is "unx"; // Only UNX providers are being moved.
            var inScope = isUniverse && (options.SourceDataSourceIds.Count == 0 || options.SourceDataSourceIds.Contains(dp.DataSourceId));
            inventory.DataProviders.Add(new DataProviderInventory
            {
                DataProvider = dp,
                InScope = inScope,
                Dictionary = inScope ? await client.GetDictionaryAsync(document.Id, dp.Id, ct) : [],
                Mappings = inScope ? await client.GetProposedMappingsAsync(document.Id, dp.Id, options.TargetDataSourceId, ct) : [],
            });
        }

        // Colour inputs are only worth fetching for documents that will actually be repointed.
        if (inventory.DataProviders.Any(dp => dp.InScope))
        {
            var alerterIds = await client.GetAlerterIdsAsync(document.Id, ct);
            inventory.AlertersUnavailable = alerterIds is null;
            foreach (var alerterId in alerterIds ?? [])
            {
                inventory.Alerters.Add(await client.GetAlerterAsync(document.Id, alerterId, ct));
            }

            inventory.Palettes.AddRange(await client.GetPalettesAsync(document.Id, ct));
        }
    }
    catch (OperationCanceledException)
    {
        throw;
    }
    catch (Exception ex)
    {
        inventory.Error = ex.Message;
        Console.Error.WriteLine($"[ERROR] Doc {document.Id}: {ex.Message}");
    }
    finally
    {
        // The GETs above open the document on the server; always release it.
        try { await client.UnloadAsync(document.Id); }
        catch (Exception ex) { Console.Error.WriteLine($"[WARN] Doc {document.Id}: unload failed: {ex.Message}"); }
    }

    return inventory;
}

static Options? ParseArgs(string[] args)
{
    var map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
    for (var i = 0; i + 1 < args.Length; i += 2)
    {
        if (!args[i].StartsWith("--", StringComparison.Ordinal)) { return null; }
        map[args[i][2..]] = args[i + 1];
    }

    if (args.Length % 2 != 0
        || !map.TryGetValue("base-url", out var baseUrl)
        || !map.TryGetValue("user", out var user)
        || !map.TryGetValue("target-datasource-id", out var target))
    {
        return null;
    }

    var sources = map.TryGetValue("source-datasource-ids", out var s)
        ? s.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).ToHashSet()
        : [];

    return new Options(baseUrl, user, map.GetValueOrDefault("auth", "secEnterprise"), target, sources,
        map.GetValueOrDefault("doc-ids-file"), map.GetValueOrDefault("out", "out"));
}

internal sealed record Options(
    string BaseUrl, string User, string Auth, string TargetDataSourceId,
    HashSet<string> SourceDataSourceIds, string? DocIdsFile, string OutDir);
