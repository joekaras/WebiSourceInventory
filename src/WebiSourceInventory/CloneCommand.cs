namespace WebiSourceInventory;

/// <summary>
/// Stage 1: copies the documents selected from a stage 0 documents.csv into a migration folder,
/// so that later stages only ever modify the copies. Dry run unless --apply is given.
/// Uses POST /documents?sourceId= (REST guide 8.1.6), which does not open the document in memory.
/// </summary>
public static class CloneCommand
{
    private static readonly string[] MapHeader = ["SourceId", "SourceName", "CloneId", "CloneName", "FolderId", "ClonedUtc"];

    public static async Task<int> RunAsync(string[] args)
    {
        var apply = args.Contains("--apply", StringComparer.OrdinalIgnoreCase);
        var map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var rest = args.Where(a => !a.Equals("--apply", StringComparison.OrdinalIgnoreCase)).ToArray();
        for (var i = 0; i + 1 < rest.Length; i += 2)
        {
            map[rest[i].TrimStart('-')] = rest[i + 1];
        }

        if (rest.Length % 2 != 0
            || !map.TryGetValue("base-url", out var baseUrl)
            || !map.TryGetValue("user", out var user)
            || !map.TryGetValue("documents-csv", out var documentsCsv)
            || !map.TryGetValue("target-folder-id", out var folderId)
            || !int.TryParse(folderId, out _))
        {
            Console.Error.WriteLine(
                """
                Usage:
                  WebiSourceInventory clone --base-url http://server:6405/biprws --user NAME
                                            --documents-csv out/documents.csv --target-folder-id ID
                                            [--name-suffix TEXT] [--auth secEnterprise] [--out DIR] [--apply]

                  --documents-csv     documents.csv from a stage 0 run; ClonePolicy picks the rows to copy.
                  --target-folder-id  Folder that receives the copies. Required, so copies never land
                                      beside the originals.
                  --name-suffix       Appended to each copy's name. Default: none (same name as the original).
                  --apply             Actually create the copies. Without it nothing is sent to the server.
                  Copies made are recorded in clone_map.csv in --out; sources already listed there are skipped.
                """);
            return 2;
        }

        var outDir = map.GetValueOrDefault("out", "out");
        var suffix = map.GetValueOrDefault("name-suffix", string.Empty);
        var mapPath = Path.Combine(outDir, "clone_map.csv");

        var alreadyCloned = File.Exists(mapPath)
            ? Cli.ReadCsv(mapPath).Select(r => r.GetValueOrDefault("SourceId", string.Empty)).ToHashSet()
            : [];

        var rows = Cli.ReadCsv(documentsCsv);
        var selected = rows.Where(ClonePolicy.ShouldClone).ToList();
        var pending = selected.Where(r => !alreadyCloned.Contains(r["DocumentId"])).ToList();
        Console.WriteLine($"{rows.Count} document(s) in {documentsCsv}; {selected.Count} selected; " +
                          $"{selected.Count - pending.Count} already cloned; {pending.Count} to clone into folder {folderId}.");

        if (!apply)
        {
            foreach (var row in pending)
            {
                Console.WriteLine($"[DRY RUN] would copy {row["DocumentId"]} \"{row["DocumentName"]}\" as \"{row["DocumentName"] + suffix}\"");
            }

            Console.WriteLine("Dry run: nothing was sent to the server. Add --apply to create the copies.");
            return 0;
        }

        if (pending.Count == 0)
        {
            return 0;
        }

        var password = Environment.GetEnvironmentVariable("BO_PASSWORD") ?? Cli.PromptPassword();
        using var cts = new CancellationTokenSource();
        Console.CancelKeyPress += (_, e) => { e.Cancel = true; cts.Cancel(); };

        using var client = new RaylightClient(baseUrl);
        await client.LogonAsync(user, password, map.GetValueOrDefault("auth", "secEnterprise"), cts.Token);

        Directory.CreateDirectory(outDir);
        var failures = 0;
        try
        {
            foreach (var row in pending)
            {
                cts.Token.ThrowIfCancellationRequested();
                var sourceId = int.Parse(row["DocumentId"]);
                var sourceName = row["DocumentName"];
                var cloneName = sourceName.Length > 0 ? sourceName + suffix : string.Empty;
                try
                {
                    var cloneId = await client.CopyDocumentAsync(sourceId, cloneName, folderId, cts.Token);

                    // Recorded immediately: this file is what makes a re-run skip the document.
                    Cli.AppendCsvRow(mapPath, MapHeader, [row["DocumentId"], sourceName, cloneId, cloneName, folderId, DateTime.UtcNow.ToString("o")]);
                    Console.WriteLine($"[CLONED] {sourceId} -> {cloneId} \"{cloneName}\"");
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception ex)
                {
                    failures++;
                    Console.Error.WriteLine($"[ERROR] Doc {sourceId}: {ex.Message}");
                }
            }
        }
        finally
        {
            try { await client.LogoffAsync(); }
            catch (Exception ex) { Console.Error.WriteLine($"[WARN] Logoff failed: {ex.Message}"); }
        }

        Console.WriteLine($"{pending.Count - failures} cloned, {failures} failed. Map: {Path.GetFullPath(mapPath)}");
        return failures == 0 ? 0 : 1;
    }
}
