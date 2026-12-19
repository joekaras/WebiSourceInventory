namespace WebiSourceInventory;

/// <summary>
/// Stage 2: repoints the UNX data providers of the Auto clones to the target universe.
/// Only document IDs listed as clones in clone_map.csv are ever modified; originals are never touched.
/// Dry run unless --apply is given. In a dry run the clone is opened, checked and closed, nothing more.
/// </summary>
public static class RemapCommand
{
    private static readonly string[] ResultHeader =
        ["SourceId", "CloneId", "Status", "Detail", "DataProviders", "Mappings", "Parameters", "Utc"];

    private sealed record Outcome(string Status, string Detail, string DataProviders = "", int Mappings = 0, int? Parameters = null);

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
            || !map.TryGetValue("target-datasource-id", out var target)
            || !map.TryGetValue("source-datasource-ids", out var sourceList))
        {
            Console.Error.WriteLine(
                """
                Usage:
                  WebiSourceInventory remap --base-url http://server:6405/biprws --user NAME
                                            --documents-csv out/documents.csv
                                            --target-datasource-id ID --source-datasource-ids ID,ID
                                            [--clone-map out/clone_map.csv] [--auth secEnterprise] [--out DIR] [--apply]

                  Repoints clones whose source document is Auto in documents.csv.
                  --source-datasource-ids  Required here: only providers on these universes are repointed.
                  --apply                  Apply the mapping and save the clone. Without it the clone is only
                                           opened, checked and closed.
                  Results are appended to remap_results.csv in --out; clones already Remapped there are skipped.
                """);
            return 2;
        }

        var outDir = map.GetValueOrDefault("out", "out");
        var cloneMapPath = map.GetValueOrDefault("clone-map", Path.Combine(outDir, "clone_map.csv"));
        var resultsPath = Path.Combine(outDir, "remap_results.csv");
        var sources = sourceList.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).ToHashSet();

        var autoSourceIds = Cli.ReadCsv(documentsCsv)
            .Where(r => r.GetValueOrDefault("Readiness") == nameof(Readiness.Auto))
            .Select(r => r["DocumentId"]).ToHashSet();
        var done = File.Exists(resultsPath)
            ? Cli.ReadCsv(resultsPath).Where(r => r.GetValueOrDefault("Status") == "Remapped").Select(r => r["CloneId"]).ToHashSet()
            : [];

        var clones = Cli.ReadCsv(cloneMapPath);
        var pending = clones.Where(c => autoSourceIds.Contains(c["SourceId"]) && !done.Contains(c["CloneId"])).ToList();
        Console.WriteLine($"{clones.Count} clone(s) in {cloneMapPath}; {clones.Count(c => autoSourceIds.Contains(c["SourceId"]))} from Auto documents; " +
                          $"{pending.Count} to {(apply ? "remap" : "check (dry run)")}.");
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
            foreach (var clone in pending)
            {
                cts.Token.ThrowIfCancellationRequested();
                var cloneId = int.Parse(clone["CloneId"]);
                var outcome = await RemapOneAsync(client, cloneId, target, sources, apply, cts.Token);
                if (outcome.Status == "Failed")
                {
                    failures++;
                }

                Console.WriteLine($"[{outcome.Status.ToUpperInvariant()}] clone {cloneId} (source {clone["SourceId"]}): {outcome.Detail}");
                if (apply)
                {
                    Cli.AppendCsvRow(resultsPath, ResultHeader,
                    [
                        clone["SourceId"], clone["CloneId"], outcome.Status, outcome.Detail, outcome.DataProviders,
                        outcome.Mappings.ToString(), outcome.Parameters?.ToString() ?? "unknown", DateTime.UtcNow.ToString("o"),
                    ]);
                }
            }
        }
        finally
        {
            try { await client.LogoffAsync(); }
            catch (Exception ex) { Console.Error.WriteLine($"[WARN] Logoff failed: {ex.Message}"); }
        }

        if (!apply)
        {
            Console.WriteLine("Dry run: no mapping was applied and nothing was saved. Add --apply to remap.");
        }

        return failures == 0 ? 0 : 1;
    }

    private static async Task<Outcome> RemapOneAsync(
        RaylightClient client, int cloneId, string target, HashSet<string> sources, bool apply, CancellationToken ct)
    {
        try
        {
            var inScope = (await client.GetDataProvidersAsync(cloneId, ct))
                .Where(dp => dp.DataSourceType == "unx" && sources.Contains(dp.DataSourceId)).ToList();
            if (inScope.Count == 0)
            {
                return new Outcome("Skipped", "no UNX provider on a source universe (already remapped?)");
            }

            // One call for all providers: before 4.2 SP3 a change source renumbers the provider IDs,
            // so IDs read before the POST cannot be reused for a second POST.
            var dpIds = string.Join(",", inScope.Select(dp => dp.Id));
            if (inScope.Select(dp => dp.DataSourceId).Distinct().Count() > 1)
            {
                return new Outcome("Skipped", "providers span more than one source universe; one target cannot be assumed", dpIds);
            }

            // Re-check on the clone itself, now: the stage 0 result may be stale.
            var mappings = await client.GetProposedMappingsAsync(cloneId, dpIds, target, ct);
            var notOk = mappings.Count(m => !m.Status.Equals("Ok", StringComparison.OrdinalIgnoreCase) || m.TargetId.Length == 0);
            if (mappings.Count == 0 || notOk > 0)
            {
                return new Outcome("Skipped", mappings.Count == 0 ? "no mappings proposed" : $"{notOk} mapping(s) are no longer Ok", dpIds, mappings.Count);
            }

            var parameters = await client.GetParameterCountAsync(cloneId, ct);
            if (!apply)
            {
                return new Outcome("WouldRemap", $"{inScope.Count} provider(s), {mappings.Count} mapping(s) Ok, {parameters?.ToString() ?? "unknown"} prompt(s)/context(s)",
                    dpIds, mappings.Count, parameters);
            }

            await client.ApplyMappingsAsync(cloneId, dpIds, target, mappings, ct);

            // Verify before saving: nothing may still point at a source universe, and the target must be in use.
            var after = await client.GetDataProvidersAsync(cloneId, ct);
            var stillOnSource = after.Count(dp => dp.DataSourceType == "unx" && sources.Contains(dp.DataSourceId));
            var onTarget = after.Count(dp => dp.DataSourceType == "unx" && dp.DataSourceId == target);
            if (stillOnSource > 0 || onTarget < inScope.Count)
            {
                return new Outcome("Failed", $"not saved: after the change {stillOnSource} provider(s) still on a source universe, {onTarget} on the target",
                    dpIds, mappings.Count, parameters);
            }

            await client.SaveAsync(cloneId, ct);
            return new Outcome("Remapped", $"{inScope.Count} provider(s) repointed with {mappings.Count} mapping(s); saved", dpIds, mappings.Count, parameters);
        }
        catch (OperationCanceledException)
        {
            throw;
        }
        catch (Exception ex)
        {
            return new Outcome("Failed", "not saved: " + ex.Message);
        }
        finally
        {
            // After a save this just closes the clone. After a failure it is meant to discard the
            // unsaved change; the guide is not consistent on that (8.1.10), so re-clone before retrying.
            try { await client.UnloadAsync(cloneId); }
            catch (Exception ex) { Console.Error.WriteLine($"[WARN] Clone {cloneId}: unload failed: {ex.Message}"); }
        }
    }
}
