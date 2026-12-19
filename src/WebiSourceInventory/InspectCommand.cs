namespace WebiSourceInventory;

/// <summary>
/// Stage 4: compares each Snowflake document (a pair from the pair command, or a remapped clone) with its Oracle original and reports what differs: objects, variables,
/// alerters, colours, generated and free-hand SQL, query definitions, layout, cell formulas, merged
/// dimensions, input controls and report filters.
/// Read-only: both documents are opened with GETs and closed again; nothing is changed or patched.
/// </summary>
public static class InspectCommand
{
    public static async Task<int> RunAsync(string[] args)
    {
        var deep = args.Contains("--deep", StringComparer.OrdinalIgnoreCase);
        var map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var rest = args.Where(a => !a.Equals("--deep", StringComparison.OrdinalIgnoreCase)).ToArray();
        for (var i = 0; i + 1 < rest.Length; i += 2)
        {
            map[rest[i].TrimStart('-')] = rest[i + 1];
        }

        if (rest.Length % 2 != 0 || !map.TryGetValue("base-url", out var baseUrl) || !map.TryGetValue("user", out var user))
        {
            Console.Error.WriteLine(
                """
                Usage:
                  WebiSourceInventory inspect --base-url http://server:6405/biprws --user NAME
                                              [--pairs out/document_pairs.csv] [--char-objects-file FILE]
                                              [--auth secEnterprise] [--out DIR] [--deep]

                  Compares every pair in --pairs: the Oracle document with its Snowflake (_SF) version.
                  --pairs              Written by the pair command. Default: document_pairs.csv in --out if it
                                       exists, else stage 2's remap_results.csv (also accepted as --remap-results).
                  --char-objects-file  Object names (one per line) that were CHAR columns in Oracle. Variables and
                                       colour rules that use them are flagged for review.
                  --deep               Also compare the static colours of every report element. Asks the server for
                                       full element details (allInfo=true), one request per report tab.
                  Writes to --out: inspect_summary.csv, inspect_findings.csv (with a suggested fix for each),
                  inspect_details.csv (every line that
                  differs), inspect_sql.csv with the SQL of both sides, and the folders inspect_sql and
                  inspect_layout for a diff tool. Changes nothing on the server.
                """);
            return 2;
        }

        var outDir = map.GetValueOrDefault("out", "out");
        var resultsPath = PairsFile.Resolve(map, outDir);
        var charObjects = map.TryGetValue("char-objects-file", out var charFile)
            ? File.ReadLines(charFile).Select(l => l.Trim()).Where(l => l.Length > 0).ToHashSet(StringComparer.OrdinalIgnoreCase)
            : new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        var pairs = PairsFile.Read(resultsPath);
        Console.WriteLine($"{pairs.Count} pair(s) from {Path.GetFileName(resultsPath)} to inspect{(deep ? " (deep)" : string.Empty)}.");
        if (pairs.Count == 0)
        {
            return 0;
        }

        var password = Environment.GetEnvironmentVariable("BO_PASSWORD") ?? Cli.PromptPassword();
        using var cts = new CancellationTokenSource();
        Console.CancelKeyPress += (_, e) => { e.Cancel = true; cts.Cancel(); };

        using var client = new RaylightClient(baseUrl);
        await client.LogonAsync(user, password, map.GetValueOrDefault("auth", "secEnterprise"), cts.Token);

        Directory.CreateDirectory(outDir);
        var summary = new List<string[]>();
        var rows = new List<string[]>();
        var detailRows = new List<string[]>();
        var sqlRows = new List<string[]>();
        try
        {
            foreach (var (sourceId, cloneId, sourceName, targetName) in pairs)
            {
                cts.Token.ThrowIfCancellationRequested();
                string verdict;
                var findings = new List<Finding>();
                var error = string.Empty;
                try
                {
                    var original = await DocumentSnapshot.ReadAsync(client, sourceId, deep, cts.Token);
                    var clone = await DocumentSnapshot.ReadAsync(client, cloneId, deep, cts.Token);
                    findings = SnapshotComparer.Compare(original, clone, deep, charObjects);
                    var (structural, details) = StructureComparer.Compare(original, clone);
                    findings.AddRange(structural);
                    detailRows.AddRange(details.Select(d => new[] { sourceId.ToString(), cloneId.ToString(), d.Area, d.Item, d.Side, d.Line }));
                    sqlRows.AddRange(SqlRows(original, clone).Select(r => (string[])[sourceId.ToString(), cloneId.ToString(), .. r]));
                    WriteSideFiles(outDir, sourceId, original, clone);
                    verdict = findings.Any(f => f.Severity == "High") ? "Problems"
                        : findings.Any(f => f.Severity == "Review") ? "Review"
                        : "Clean";
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception ex)
                {
                    verdict = "Error";
                    error = ex.Message;
                }

                Console.WriteLine($"[{verdict.ToUpperInvariant()}] clone {cloneId} (source {sourceId}): " +
                                  (error.Length > 0 ? error : $"{findings.Count(f => f.Severity == "High")} high, {findings.Count(f => f.Severity == "Review")} review"));
                summary.Add(
                [
                    sourceId.ToString(), cloneId.ToString(), sourceName, targetName, verdict,
                    findings.Count(f => f.Severity == "High").ToString(), findings.Count(f => f.Severity == "Review").ToString(),
                    findings.Count(f => f.Severity == "Info").ToString(), deep ? "Y" : "N", error,
                ]);
                rows.AddRange(findings.Select(f => new[] { sourceId.ToString(), cloneId.ToString(), f.Severity, f.Area, f.Item, f.Detail, Suggestions.For(f) }));
            }
        }
        finally
        {
            try { await client.LogoffAsync(); }
            catch (Exception ex) { Console.Error.WriteLine($"[WARN] Logoff failed: {ex.Message}"); }
        }

        Cli.WriteCsv(Path.Combine(outDir, "inspect_summary.csv"),
            ["SourceId", "CloneId", "SourceName", "TargetName", "Verdict", "High", "Review", "Info", "StaticColoursCompared", "Error"], summary);
        Cli.WriteCsv(Path.Combine(outDir, "inspect_findings.csv"),
            ["SourceId", "CloneId", "Severity", "Area", "Item", "Detail", "Suggestion"], rows);
        Cli.WriteCsv(Path.Combine(outDir, "inspect_details.csv"),
            ["SourceId", "CloneId", "Area", "Item", "Side", "Line"], detailRows);
        Cli.WriteCsv(Path.Combine(outDir, "inspect_sql.csv"),
            ["SourceId", "CloneId", "Provider", "Kind", "Statement", "OriginalDataSource", "CloneDataSource", "OriginalSql", "CloneSql", "OracleSyntaxInClone"], sqlRows);
        Console.WriteLine($"Wrote inspect_summary.csv, inspect_findings.csv, inspect_details.csv and inspect_sql.csv to {Path.GetFullPath(outDir)}");
        return summary.Any(s => s[4] is "Problems" or "Error") ? 1 : 0;
    }

    /// <summary>
    /// One row per SQL statement with the original and the clone side by side: Provider, Kind, Statement,
    /// both data source IDs, both statements, and the Oracle syntax found in the clone's statement.
    /// </summary>
    public static List<string[]> SqlRows(DocumentSnapshot original, DocumentSnapshot clone)
    {
        var rows = new List<string[]>();
        string Source(DocumentSnapshot doc, string provider) => doc.DataProviders.FirstOrDefault(dp => dp.Name == provider)?.DataSourceId ?? string.Empty;
        void Add(string provider, string kind, int statement, string before, string after) => rows.Add(
        [
            provider, kind, statement.ToString(), Source(original, provider), Source(clone, provider), before, after,
            OracleSqlScanner.Describe(OracleSqlScanner.Scan(after)),
        ]);

        foreach (var provider in original.QueryPlans.Keys.Union(clone.QueryPlans.Keys).Order())
        {
            var before = original.QueryPlans.GetValueOrDefault(provider)?.Statements ?? [];
            var after = clone.QueryPlans.GetValueOrDefault(provider)?.Statements ?? [];
            var custom = (original.QueryPlans.GetValueOrDefault(provider)?.Custom ?? false) || (clone.QueryPlans.GetValueOrDefault(provider)?.Custom ?? false);
            for (var i = 0; i < Math.Max(before.Count, after.Count); i++)
            {
                Add(provider, custom ? "CustomSql" : "Universe", i + 1, i < before.Count ? before[i] : string.Empty, i < after.Count ? after[i] : string.Empty);
            }
        }

        foreach (var provider in original.FreeHandSql.Select(f => f.Provider).Union(clone.FreeHandSql.Select(f => f.Provider)).Order())
        {
            Add(provider, "FreeHandSql", 1,
                original.FreeHandSql.FirstOrDefault(f => f.Provider == provider)?.Sql ?? string.Empty,
                clone.FreeHandSql.FirstOrDefault(f => f.Provider == provider)?.Sql ?? string.Empty);
        }

        return rows;
    }

    /// <summary>Saves each side's SQL and report structure as files, named so that a diff tool can open a pair.</summary>
    private static void WriteSideFiles(string outDir, int sourceId, DocumentSnapshot original, DocumentSnapshot clone)
    {
        foreach (var (side, doc) in new[] { ("original", original), ("clone", clone) })
        {
            var sql = doc.QueryPlans.Select(p => (Provider: p.Key, Sql: string.Join("\n\n", p.Value.Statements)))
                .Concat(doc.FreeHandSql.Select(f => (f.Provider, f.Sql)))
                .Where(x => x.Sql.Length > 0).ToList();
            if (sql.Count > 0)
            {
                var dir = Directory.CreateDirectory(Path.Combine(outDir, "inspect_sql", sourceId.ToString())).FullName;
                sql.ForEach(x => File.WriteAllText(Path.Combine(dir, $"{Cli.SafeFileName(x.Provider)}.{side}.sql"), x.Sql));
            }

            if (doc.ReportSpecs.Count > 0)
            {
                var dir = Directory.CreateDirectory(Path.Combine(outDir, "inspect_layout", sourceId.ToString())).FullName;
                foreach (var (report, xml) in doc.ReportSpecs)
                {
                    File.WriteAllText(Path.Combine(dir, $"{Cli.SafeFileName(report)}.{side}.xml"), xml);
                }
            }
        }
    }
}
