namespace WebiSourceInventory;

/// <summary>
/// Finds the Oracle and Snowflake versions of each document by name (<c>report1</c> and <c>report1_SF</c>) and
/// writes document_pairs.csv, which inspect and verify read. Read-only: lists documents, changes nothing.
/// </summary>
public static class PairCommand
{
    private static readonly string[] UnpairedHeader = ["DocumentId", "DocumentName", "FolderId", "Reason", "Detail"];

    public static async Task<int> RunAsync(string[] args)
    {
        var map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        for (var i = 0; i + 1 < args.Length; i += 2)
        {
            map[args[i].TrimStart('-')] = args[i + 1];
        }

        if (args.Length % 2 != 0 || !map.TryGetValue("base-url", out var baseUrl) || !map.TryGetValue("user", out var user))
        {
            Console.Error.WriteLine(
                """
                Usage:
                  WebiSourceInventory pair --base-url http://server:6405/biprws --user NAME
                                           [--suffix _SF] [--folder-ids ID,ID]
                                           [--auth secEnterprise] [--out DIR]

                  Pairs every document with the document of the same name plus --suffix (default _SF):
                  "report1" (Oracle) with "report1_SF" (Snowflake). Names must match exactly.
                  --folder-ids  Only documents directly in these folders. Omitted: all documents the user can see.
                  Writes to --out: document_pairs.csv (read by inspect and verify) and unpaired.csv (documents with
                  no partner, near matches that differ only in case or spaces, and duplicate names).
                  Changes nothing on the server.
                """);
            return 2;
        }

        var suffix = map.GetValueOrDefault("suffix", DocumentPairer.DefaultSuffix);
        var folders = map.TryGetValue("folder-ids", out var f)
            ? f.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).ToHashSet()
            : null;
        var outDir = map.GetValueOrDefault("out", "out");

        var password = Environment.GetEnvironmentVariable("BO_PASSWORD") ?? Cli.PromptPassword();
        using var cts = new CancellationTokenSource();
        Console.CancelKeyPress += (_, e) => { e.Cancel = true; cts.Cancel(); };

        using var client = new RaylightClient(baseUrl);
        await client.LogonAsync(user, password, map.GetValueOrDefault("auth", "secEnterprise"), cts.Token);
        List<DocumentRef> documents;
        try
        {
            documents = await client.ListDocumentsAsync(cts.Token);
        }
        finally
        {
            try { await client.LogoffAsync(); }
            catch (Exception ex) { Console.Error.WriteLine($"[WARN] Logoff failed: {ex.Message}"); }
        }

        if (folders is not null)
        {
            documents = documents.Where(d => folders.Contains(d.FolderId)).ToList();
        }

        var (pairs, unpaired) = DocumentPairer.Pair(documents, suffix);

        Directory.CreateDirectory(outDir);
        Cli.WriteCsv(Path.Combine(outDir, PairsFile.FileName), PairsFile.Header,
            pairs.Select(p => new[]
            {
                p.Source.Id.ToString(), p.Target.Id.ToString(), "Paired", p.Source.Name, p.Target.Name, p.Source.FolderId, p.Target.FolderId,
            }));
        Cli.WriteCsv(Path.Combine(outDir, "unpaired.csv"), UnpairedHeader,
            unpaired.Select(u => new[] { u.Document.Id.ToString(), u.Document.Name, u.Document.FolderId, u.Reason, u.Detail }));

        Console.WriteLine($"{documents.Count} document(s): {pairs.Count} pair(s), {unpaired.Count} not paired " +
                          $"({string.Join(", ", unpaired.GroupBy(u => u.Reason).OrderBy(g => g.Key).Select(g => $"{g.Count()} {g.Key}"))}).");
        Console.WriteLine($"Wrote {PairsFile.FileName} and unpaired.csv to {Path.GetFullPath(outDir)}");
        return 0;
    }
}
