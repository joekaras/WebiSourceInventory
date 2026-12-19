package webisourceinventory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Reads the pairs that inspect and verify work on, from document_pairs.csv or from stage 2's remap_results.csv. */
public final class PairsFile {
    public static final String FILE_NAME = "document_pairs.csv";

    public static final List<String> HEADER = List.of("SourceId", "CloneId", "Status", "SourceName", "TargetName", "SourceFolderId", "TargetFolderId");

    private PairsFile() {
    }

    /** One pair to compare: the Oracle document, its Snowflake version, and their names when the file has them. */
    public record Pair(int sourceId, int cloneId, String sourceName, String targetName) {
    }

    /**
     * Rows with Status "Paired" (written by the pair command) or "Remapped" (written by stage 2), with the
     * document names when the file has them. Each pair once, in file order.
     */
    public static List<Pair> read(Path path) {
        var pairs = new ArrayList<Pair>();
        var seen = new HashSet<List<Integer>>();
        for (var r : Cli.readCsv(path)) {
            var status = r.get("Status");
            if (!"Paired".equals(status) && !"Remapped".equals(status)) {
                continue;
            }

            var pair = new Pair(Integer.parseInt(Text.trim(r.get("SourceId"))), Integer.parseInt(Text.trim(r.get("CloneId"))),
                    r.getOrDefault("SourceName", ""), r.getOrDefault("TargetName", ""));
            if (seen.add(List.of(pair.sourceId(), pair.cloneId()))) {
                pairs.add(pair);
            }
        }

        return pairs;
    }

    /** --pairs wins; then --remap-results; then document_pairs.csv in --out if it exists; else remap_results.csv. */
    public static Path resolve(Map<String, String> options, Path outDir) {
        if (options.containsKey("pairs")) {
            return Path.of(options.get("pairs"));
        }

        if (options.containsKey("remap-results")) {
            return Path.of(options.get("remap-results"));
        }

        var paired = outDir.resolve(FILE_NAME);
        return Files.exists(paired) ? paired : outDir.resolve("remap_results.csv");
    }
}
