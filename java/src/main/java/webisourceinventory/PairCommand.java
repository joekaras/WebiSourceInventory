package webisourceinventory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Finds the Oracle and Snowflake versions of each document by name ({@code report1} and {@code report1_SF}) and
 * writes document_pairs.csv, which inspect and verify read. Read-only: lists documents, changes nothing.
 */
public final class PairCommand {
    private static final List<String> UNPAIRED_HEADER = List.of("DocumentId", "DocumentName", "FolderId", "Reason", "Detail");

    private static final String USAGE = """
            Usage:
              java -jar webisourceinventory.jar pair --base-url http://server:6405/biprws --user NAME
                                       [--suffix _SF] [--folder-ids ID,ID]
                                       [--auth secEnterprise] [--out DIR]

              Pairs every document with the document of the same name plus --suffix (default _SF):
              "report1" (Oracle) with "report1_SF" (Snowflake). Names must match exactly.
              --folder-ids  Only documents directly in these folders. Omitted: all documents the user can see.
              Writes to --out: document_pairs.csv (read by inspect and verify) and unpaired.csv (documents with
              no partner, near matches that differ only in case or spaces, and duplicate names).
              Changes nothing on the server.
            """;

    private PairCommand() {
    }

    public static int run(String[] args) throws IOException {
        var a = Args.parse(args, false);
        if (!a.all("base-url", "user")) {
            System.err.print(USAGE);
            return 2;
        }

        var suffix = a.get("suffix", DocumentPairer.DEFAULT_SUFFIX);
        var folders = a.has("folder-ids") ? a.set("folder-ids") : null;
        var outDir = Path.of(a.get("out", "out"));

        var documents = Args.loggedOn(a.get("base-url"), a.get("user"), a.get("auth", "secEnterprise"), RaylightClient::listDocuments);
        if (folders != null) {
            documents = documents.stream().filter(d -> folders.contains(d.folderId())).toList();
        }

        var result = DocumentPairer.pair(documents, suffix);

        Files.createDirectories(outDir);
        Cli.writeCsv(outDir.resolve(PairsFile.FILE_NAME), PairsFile.HEADER,
                result.pairs().stream().map(p -> Args.row(
                        p.source().id(), p.target().id(), "Paired", p.source().name(), p.target().name(), p.source().folderId(), p.target().folderId())).toList());
        Cli.writeCsv(outDir.resolve("unpaired.csv"), UNPAIRED_HEADER,
                result.unpaired().stream().map(u -> Args.row(u.document().id(), u.document().name(), u.document().folderId(), u.reason(), u.detail())).toList());

        var byReason = new TreeMap<String, Long>(result.unpaired().stream().collect(Collectors.groupingBy(u -> u.reason(), Collectors.counting())));
        System.out.println(documents.size() + " document(s): " + result.pairs().size() + " pair(s), " + result.unpaired().size() + " not paired ("
                + byReason.entrySet().stream().map(kv -> kv.getValue() + " " + kv.getKey()).collect(Collectors.joining(", ")) + ").");
        System.out.println("Wrote " + PairsFile.FILE_NAME + " and unpaired.csv to " + outDir.toAbsolutePath().normalize());
        return 0;
    }
}
