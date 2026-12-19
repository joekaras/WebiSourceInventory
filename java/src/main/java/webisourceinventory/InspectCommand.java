package webisourceinventory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import webisourceinventory.Models.Finding;

/**
 * Stage 4: compares each Snowflake document (a pair from the pair command, or a remapped clone) with its Oracle
 * original and reports what differs: objects, variables, alerters, colours, generated and free-hand SQL, query
 * definitions, layout, cell formulas, merged dimensions, input controls and report filters.
 * Read-only: both documents are opened with GETs and closed again; nothing is changed or patched.
 */
public final class InspectCommand {
    private static final String USAGE = """
            Usage:
              java -jar webisourceinventory.jar inspect --base-url http://server:6405/biprws --user NAME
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
            """;

    private InspectCommand() {
    }

    public static int run(String[] args) throws IOException {
        var a = Args.parse(args, false, "--deep");
        var deep = a.flag("deep");
        if (!a.all("base-url", "user")) {
            System.err.print(USAGE);
            return 2;
        }

        var outDir = Path.of(a.get("out", "out"));
        var resultsPath = PairsFile.resolve(a.options, outDir);
        Set<String> charObjects = SnapshotComparer.caseInsensitiveSet(List.of());
        if (a.has("char-objects-file")) {
            var names = Files.readAllLines(Path.of(a.get("char-objects-file")), StandardCharsets.UTF_8).stream().map(Text::trim).filter(l -> !l.isEmpty()).toList();
            charObjects = SnapshotComparer.caseInsensitiveSet(names);
        }

        var pairs = PairsFile.read(resultsPath);
        System.out.println(pairs.size() + " pair(s) from " + resultsPath.getFileName() + " to inspect" + (deep ? " (deep)" : "") + ".");
        if (pairs.isEmpty()) {
            return 0;
        }

        Files.createDirectories(outDir);
        var summary = new ArrayList<List<String>>();
        var rows = new ArrayList<List<String>>();
        var detailRows = new ArrayList<List<String>>();
        var sqlRows = new ArrayList<List<String>>();
        final var chars = charObjects;
        Args.loggedOn(a.get("base-url"), a.get("user"), a.get("auth", "secEnterprise"), client -> {
            for (var pair : pairs) {
                var sourceId = pair.sourceId();
                var cloneId = pair.cloneId();
                String verdict;
                List<Finding> findings = new ArrayList<>();
                var error = "";
                try {
                    var original = DocumentSnapshot.read(client, sourceId, deep);
                    var clone = DocumentSnapshot.read(client, cloneId, deep);
                    findings = new ArrayList<>(SnapshotComparer.compare(original, clone, deep, chars));
                    var structural = StructureComparer.compare(original, clone);
                    findings.addAll(structural.findings());
                    structural.details().forEach(d -> detailRows.add(Args.row(sourceId, cloneId, d.area(), d.item(), d.side(), d.line())));
                    for (var r : sqlRows(original, clone)) {
                        var row = new ArrayList<String>(Args.row(sourceId, cloneId));
                        row.addAll(r);
                        sqlRows.add(row);
                    }

                    writeSideFiles(outDir, sourceId, original, clone);
                    verdict = findings.stream().anyMatch(f -> f.severity().equals("High")) ? "Problems"
                            : findings.stream().anyMatch(f -> f.severity().equals("Review")) ? "Review"
                            : "Clean";
                } catch (InterruptedIOException ex) {
                    throw ex;
                } catch (Exception ex) {
                    verdict = "Error";
                    error = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                }

                var high = findings.stream().filter(f -> f.severity().equals("High")).count();
                var review = findings.stream().filter(f -> f.severity().equals("Review")).count();
                var info = findings.stream().filter(f -> f.severity().equals("Info")).count();
                System.out.println("[" + verdict.toUpperCase(Locale.ROOT) + "] clone " + cloneId + " (source " + sourceId + "): "
                        + (!error.isEmpty() ? error : high + " high, " + review + " review"));
                summary.add(Args.row(sourceId, cloneId, pair.sourceName(), pair.targetName(), verdict, high, review, info, deep ? "Y" : "N", error));
                for (var f : findings) {
                    rows.add(Args.row(sourceId, cloneId, f.severity(), f.area(), f.item(), f.detail(), Suggestions.forFinding(f)));
                }
            }

            return null;
        });

        Cli.writeCsv(outDir.resolve("inspect_summary.csv"),
                List.of("SourceId", "CloneId", "SourceName", "TargetName", "Verdict", "High", "Review", "Info", "StaticColoursCompared", "Error"), summary);
        Cli.writeCsv(outDir.resolve("inspect_findings.csv"),
                List.of("SourceId", "CloneId", "Severity", "Area", "Item", "Detail", "Suggestion"), rows);
        Cli.writeCsv(outDir.resolve("inspect_details.csv"),
                List.of("SourceId", "CloneId", "Area", "Item", "Side", "Line"), detailRows);
        Cli.writeCsv(outDir.resolve("inspect_sql.csv"),
                List.of("SourceId", "CloneId", "Provider", "Kind", "Statement", "OriginalDataSource", "CloneDataSource", "OriginalSql", "CloneSql", "OracleSyntaxInClone"), sqlRows);
        System.out.println("Wrote inspect_summary.csv, inspect_findings.csv, inspect_details.csv and inspect_sql.csv to " + outDir.toAbsolutePath().normalize());
        return summary.stream().anyMatch(s -> s.get(4).equals("Problems") || s.get(4).equals("Error")) ? 1 : 0;
    }

    /**
     * One row per SQL statement with the original and the clone side by side: Provider, Kind, Statement,
     * both data source IDs, both statements, and the Oracle syntax found in the clone's statement.
     */
    public static List<List<String>> sqlRows(DocumentSnapshot original, DocumentSnapshot clone) {
        var rows = new ArrayList<List<String>>();
        for (var provider : StructureComparer.sortedUnion(original.queryPlans.keySet(), clone.queryPlans.keySet())) {
            var b = original.queryPlans.get(provider);
            var c = clone.queryPlans.get(provider);
            var before = b == null ? List.<String>of() : b.statements();
            var after = c == null ? List.<String>of() : c.statements();
            var custom = (b != null && b.custom()) || (c != null && c.custom());
            for (var i = 0; i < Math.max(before.size(), after.size()); i++) {
                rows.add(sqlRow(original, clone, provider, custom ? "CustomSql" : "Universe", i + 1,
                        i < before.size() ? before.get(i) : "", i < after.size() ? after.get(i) : ""));
            }
        }

        var providers = new java.util.TreeSet<String>();
        original.freeHandSql.forEach(f -> providers.add(f.provider()));
        clone.freeHandSql.forEach(f -> providers.add(f.provider()));
        for (var provider : providers) {
            rows.add(sqlRow(original, clone, provider, "FreeHandSql", 1,
                    original.freeHandSql.stream().filter(f -> f.provider().equals(provider)).map(f -> f.sql()).findFirst().orElse(""),
                    clone.freeHandSql.stream().filter(f -> f.provider().equals(provider)).map(f -> f.sql()).findFirst().orElse("")));
        }

        return rows;
    }

    private static List<String> sqlRow(DocumentSnapshot original, DocumentSnapshot clone, String provider, String kind, int statement, String before, String after) {
        return Args.row(provider, kind, statement, source(original, provider), source(clone, provider), before, after,
                OracleSqlScanner.describe(OracleSqlScanner.scan(after)));
    }

    private static String source(DocumentSnapshot doc, String provider) {
        return doc.dataProviders.stream().filter(dp -> dp.name().equals(provider)).map(dp -> dp.dataSourceId()).findFirst().orElse("");
    }

    /** Saves each side's SQL and report structure as files, named so that a diff tool can open a pair. */
    private static void writeSideFiles(Path outDir, int sourceId, DocumentSnapshot original, DocumentSnapshot clone) throws IOException {
        for (var side : List.of("original", "clone")) {
            var doc = side.equals("original") ? original : clone;
            var sql = new ArrayList<String[]>();
            doc.queryPlans.forEach((provider, plan) -> sql.add(new String[] {provider, String.join("\n\n", plan.statements())}));
            doc.freeHandSql.forEach(f -> sql.add(new String[] {f.provider(), f.sql()}));
            sql.removeIf(x -> x[1].isEmpty());
            if (!sql.isEmpty()) {
                var dir = Files.createDirectories(outDir.resolve("inspect_sql").resolve(String.valueOf(sourceId)));
                for (var x : sql) {
                    Files.writeString(dir.resolve(Cli.safeFileName(x[0]) + "." + side + ".sql"), x[1], StandardCharsets.UTF_8);
                }
            }

            if (!doc.reportSpecs.isEmpty()) {
                var dir = Files.createDirectories(outDir.resolve("inspect_layout").resolve(String.valueOf(sourceId)));
                for (var spec : doc.reportSpecs.entrySet()) {
                    Files.writeString(dir.resolve(Cli.safeFileName(spec.getKey()) + "." + side + ".xml"), spec.getValue(), StandardCharsets.UTF_8);
                }
            }
        }
    }
}
