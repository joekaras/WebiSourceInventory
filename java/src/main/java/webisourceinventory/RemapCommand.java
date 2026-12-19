package webisourceinventory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import webisourceinventory.Models.Readiness;

/**
 * Stage 2: repoints the UNX data providers of the Auto clones to the target universe.
 * Only document IDs listed as clones in clone_map.csv are ever modified; originals are never touched.
 * Dry run unless --apply is given. In a dry run the clone is opened, checked and closed, nothing more.
 */
public final class RemapCommand {
    private static final List<String> RESULT_HEADER =
            List.of("SourceId", "CloneId", "Status", "Detail", "DataProviders", "Mappings", "Parameters", "Utc");

    private static final String USAGE = """
            Usage:
              java -jar webisourceinventory.jar remap --base-url http://server:6405/biprws --user NAME
                                        --documents-csv out/documents.csv
                                        --target-datasource-id ID --source-datasource-ids ID,ID
                                        [--clone-map out/clone_map.csv] [--auth secEnterprise] [--out DIR] [--apply]

              Repoints clones whose source document is Auto in documents.csv.
              --source-datasource-ids  Required here: only providers on these universes are repointed.
              --apply                  Apply the mapping and save the clone. Without it the clone is only
                                       opened, checked and closed.
              Results are appended to remap_results.csv in --out; clones already Remapped there are skipped.
            """;

    private RemapCommand() {
    }

    private record Outcome(String status, String detail, String dataProviders, int mappings, Integer parameters) {
        Outcome(String status, String detail) {
            this(status, detail, "", 0, null);
        }
    }

    public static int run(String[] args) throws IOException {
        var a = Args.parse(args, false, "--apply");
        var apply = a.flag("apply");
        if (!a.all("base-url", "user", "documents-csv", "target-datasource-id", "source-datasource-ids")) {
            System.err.print(USAGE);
            return 2;
        }

        var outDir = Path.of(a.get("out", "out"));
        var cloneMapPath = a.has("clone-map") ? Path.of(a.get("clone-map")) : outDir.resolve("clone_map.csv");
        var resultsPath = outDir.resolve("remap_results.csv");
        var sources = a.set("source-datasource-ids");
        var target = a.get("target-datasource-id");

        var autoSourceIds = Cli.readCsv(Path.of(a.get("documents-csv"))).stream()
                .filter(r -> Readiness.Auto.name().equals(r.get("Readiness")))
                .map(r -> r.get("DocumentId")).collect(Collectors.toSet());
        var done = Files.exists(resultsPath)
                ? Cli.readCsv(resultsPath).stream().filter(r -> "Remapped".equals(r.get("Status"))).map(r -> r.get("CloneId")).collect(Collectors.toSet())
                : new HashSet<String>();

        var clones = Cli.readCsv(cloneMapPath);
        var pending = clones.stream().filter(c -> autoSourceIds.contains(c.get("SourceId")) && !done.contains(c.get("CloneId"))).toList();
        System.out.println(clones.size() + " clone(s) in " + cloneMapPath + "; " + clones.stream().filter(c -> autoSourceIds.contains(c.get("SourceId"))).count()
                + " from Auto documents; " + pending.size() + " to " + (apply ? "remap" : "check (dry run)") + ".");
        if (pending.isEmpty()) {
            return 0;
        }

        Files.createDirectories(outDir);
        var failures = Args.loggedOn(a.get("base-url"), a.get("user"), a.get("auth", "secEnterprise"), client -> {
            var failed = 0;
            for (var clone : pending) {
                var cloneId = Integer.parseInt(Text.trim(clone.get("CloneId")));
                var outcome = remapOne(client, cloneId, target, sources, apply);
                if (outcome.status().equals("Failed")) {
                    failed++;
                }

                System.out.println("[" + outcome.status().toUpperCase(Locale.ROOT) + "] clone " + cloneId + " (source " + clone.get("SourceId") + "): " + outcome.detail());
                if (apply) {
                    Cli.appendCsvRow(resultsPath, RESULT_HEADER, Args.row(
                            clone.get("SourceId"), clone.get("CloneId"), outcome.status(), outcome.detail(), outcome.dataProviders(),
                            outcome.mappings(), outcome.parameters() == null ? "unknown" : outcome.parameters(), Instant.now()));
                }
            }

            return failed;
        });

        if (!apply) {
            System.out.println("Dry run: no mapping was applied and nothing was saved. Add --apply to remap.");
        }

        return failures == 0 ? 0 : 1;
    }

    private static Outcome remapOne(RaylightClient client, int cloneId, String target, Set<String> sources, boolean apply) throws InterruptedIOException {
        try {
            var inScope = client.getDataProviders(cloneId).stream()
                    .filter(dp -> dp.dataSourceType().equals("unx") && sources.contains(dp.dataSourceId())).toList();
            if (inScope.isEmpty()) {
                return new Outcome("Skipped", "no UNX provider on a source universe (already remapped?)");
            }

            // One call for all providers: before 4.2 SP3 a change source renumbers the provider IDs,
            // so IDs read before the POST cannot be reused for a second POST.
            var dpIds = inScope.stream().map(dp -> dp.id()).collect(Collectors.joining(","));
            if (inScope.stream().map(dp -> dp.dataSourceId()).distinct().count() > 1) {
                return new Outcome("Skipped", "providers span more than one source universe; one target cannot be assumed", dpIds, 0, null);
            }

            // Re-check on the clone itself, now: the stage 0 result may be stale.
            var mappings = client.getProposedMappings(cloneId, dpIds, target);
            var notOk = mappings.stream().filter(m -> !m.status().equalsIgnoreCase("Ok") || m.targetId().isEmpty()).count();
            if (mappings.isEmpty() || notOk > 0) {
                return new Outcome("Skipped", mappings.isEmpty() ? "no mappings proposed" : notOk + " mapping(s) are no longer Ok", dpIds, mappings.size(), null);
            }

            var parameters = client.getParameterCount(cloneId);
            if (!apply) {
                return new Outcome("WouldRemap", inScope.size() + " provider(s), " + mappings.size() + " mapping(s) Ok, "
                        + (parameters == null ? "unknown" : parameters.toString()) + " prompt(s)/context(s)", dpIds, mappings.size(), parameters);
            }

            client.applyMappings(cloneId, dpIds, target, mappings);

            // Verify before saving: nothing may still point at a source universe, and the target must be in use.
            var after = client.getDataProviders(cloneId);
            var stillOnSource = after.stream().filter(dp -> dp.dataSourceType().equals("unx") && sources.contains(dp.dataSourceId())).count();
            var onTarget = after.stream().filter(dp -> dp.dataSourceType().equals("unx") && dp.dataSourceId().equals(target)).count();
            if (stillOnSource > 0 || onTarget < inScope.size()) {
                return new Outcome("Failed", "not saved: after the change " + stillOnSource + " provider(s) still on a source universe, " + onTarget + " on the target",
                        dpIds, mappings.size(), parameters);
            }

            client.save(cloneId);
            return new Outcome("Remapped", inScope.size() + " provider(s) repointed with " + mappings.size() + " mapping(s); saved", dpIds, mappings.size(), parameters);
        } catch (InterruptedIOException ex) {
            throw ex;
        } catch (Exception ex) {
            return new Outcome("Failed", "not saved: " + ex.getMessage());
        } finally {
            // After a save this just closes the clone. After a failure it is meant to discard the
            // unsaved change; the guide is not consistent on that (8.1.10), so re-clone before retrying.
            try {
                client.unload(cloneId);
            } catch (Exception ex) {
                System.err.println("[WARN] Clone " + cloneId + ": unload failed: " + ex.getMessage());
            }
        }
    }
}
