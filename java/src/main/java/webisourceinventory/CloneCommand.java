package webisourceinventory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Stage 1: copies the documents selected from a stage 0 documents.csv into a migration folder,
 * so that later stages only ever modify the copies. Dry run unless --apply is given.
 * Uses POST /documents?sourceId= (REST guide 8.1.6), which does not open the document in memory.
 */
public final class CloneCommand {
    private static final List<String> MAP_HEADER = List.of("SourceId", "SourceName", "CloneId", "CloneName", "FolderId", "ClonedUtc");

    private static final String USAGE = """
            Usage:
              java -jar webisourceinventory.jar clone --base-url http://server:6405/biprws --user NAME
                                        --documents-csv out/documents.csv --target-folder-id ID
                                        [--name-suffix TEXT] [--auth secEnterprise] [--out DIR] [--apply]

              --documents-csv     documents.csv from a stage 0 run; ClonePolicy picks the rows to copy.
              --target-folder-id  Folder that receives the copies. Required, so copies never land
                                  beside the originals.
              --name-suffix       Appended to each copy's name. Default: none (same name as the original).
              --apply             Actually create the copies. Without it nothing is sent to the server.
              Copies made are recorded in clone_map.csv in --out; sources already listed there are skipped.
            """;

    private CloneCommand() {
    }

    public static int run(String[] args) throws IOException {
        var a = Args.parse(args, false, "--apply");
        var apply = a.flag("apply");
        if (!a.all("base-url", "user", "documents-csv", "target-folder-id") || !Args.isInt(a.get("target-folder-id"))) {
            System.err.print(USAGE);
            return 2;
        }

        var outDir = Path.of(a.get("out", "out"));
        var suffix = a.get("name-suffix", "");
        var folderId = a.get("target-folder-id");
        var documentsCsv = a.get("documents-csv");
        var mapPath = outDir.resolve("clone_map.csv");

        var alreadyCloned = Files.exists(mapPath)
                ? Cli.readCsv(mapPath).stream().map(r -> r.getOrDefault("SourceId", "")).collect(Collectors.toSet())
                : new HashSet<String>();

        var rows = Cli.readCsv(Path.of(documentsCsv));
        var selected = rows.stream().filter(ClonePolicy::shouldClone).toList();
        var pending = selected.stream().filter(r -> !alreadyCloned.contains(r.get("DocumentId"))).toList();
        System.out.println(rows.size() + " document(s) in " + documentsCsv + "; " + selected.size() + " selected; "
                + (selected.size() - pending.size()) + " already cloned; " + pending.size() + " to clone into folder " + folderId + ".");

        if (!apply) {
            for (var row : pending) {
                System.out.println("[DRY RUN] would copy " + row.get("DocumentId") + " \"" + row.get("DocumentName") + "\" as \"" + row.get("DocumentName") + suffix + "\"");
            }

            System.out.println("Dry run: nothing was sent to the server. Add --apply to create the copies.");
            return 0;
        }

        if (pending.isEmpty()) {
            return 0;
        }

        Files.createDirectories(outDir);
        var failures = Args.loggedOn(a.get("base-url"), a.get("user"), a.get("auth", "secEnterprise"), client -> {
            var failed = 0;
            for (var row : pending) {
                var sourceId = Integer.parseInt(Text.trim(row.get("DocumentId")));
                var sourceName = row.get("DocumentName");
                var cloneName = sourceName.isEmpty() ? "" : sourceName + suffix;
                try {
                    var cloneId = client.copyDocument(sourceId, cloneName, folderId);

                    // Recorded immediately: this file is what makes a re-run skip the document.
                    Cli.appendCsvRow(mapPath, MAP_HEADER, List.of(row.get("DocumentId"), sourceName, cloneId, cloneName, folderId, Instant.now().toString()));
                    System.out.println("[CLONED] " + sourceId + " -> " + cloneId + " \"" + cloneName + "\"");
                } catch (InterruptedIOException ex) {
                    throw ex;
                } catch (Exception ex) {
                    failed++;
                    System.err.println("[ERROR] Doc " + sourceId + ": " + ex.getMessage());
                }
            }

            return failed;
        });

        System.out.println((pending.size() - failures) + " cloned, " + failures + " failed. Map: " + mapPath.toAbsolutePath().normalize());
        return failures == 0 ? 0 : 1;
    }
}
