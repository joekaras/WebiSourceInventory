package webisourceinventory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import webisourceinventory.Models.ColourRisk;
import webisourceinventory.Models.DataProviderInventory;
import webisourceinventory.Models.DictionaryObject;
import webisourceinventory.Models.DocumentInventory;
import webisourceinventory.Models.DocumentRef;
import webisourceinventory.Models.Readiness;

/**
 * Stage 0: read-only inventory of WebI documents ahead of an Oracle to Snowflake universe repoint.
 * Writes four CSV files; changes nothing on the BI server.
 */
public final class InventoryCommand {
    private InventoryCommand() {
    }

    private static final String USAGE = """
            Usage:
              java -jar webisourceinventory.jar --base-url http://server:6405/biprws --user NAME
                                  --target-datasource-id ID
                                  [--source-datasource-ids ID,ID] [--doc-ids-file FILE]
                                  [--auth secEnterprise] [--out DIR]

              --target-datasource-id   Snowflake universe ID to propose mappings against.
              --source-datasource-ids  Oracle universe IDs. Only providers on these are in scope.
                                       Omitted: every unx provider is in scope.
              --doc-ids-file           One document ID per line. Omitted: all documents the user can see.
              Password: BO_PASSWORD environment variable, otherwise prompted. Never a command-line argument.

              java -jar webisourceinventory.jar pair ...    Pair each Oracle document with its Snowflake version by name (report1, report1_SF). Read-only.
              java -jar webisourceinventory.jar clone ...   Stage 1: copy documents. Run "clone" with no options for its usage.
              java -jar webisourceinventory.jar remap ...   Stage 2: repoint the Auto clones. Run "remap" with no options for its usage.
              java -jar webisourceinventory.jar inspect ... Stage 4: compare each pair without running it: structure, formulas, SQL, with suggested fixes (read-only).
              java -jar webisourceinventory.jar verify ...  Stage 5: refresh copies of both documents of each pair, compare data, displayed values, colours, charts.
            """;

    private record Options(String baseUrl, String user, String auth, String targetDataSourceId,
                           Set<String> sourceDataSourceIds, String docIdsFile, Path outDir) {
    }

    public static int run(String[] args) throws IOException {
        var parsed = Args.parse(args, true);
        if (!parsed.all("base-url", "user", "target-datasource-id")) {
            System.err.print(USAGE);
            return 2;
        }

        var options = new Options(parsed.get("base-url"), parsed.get("user"), parsed.get("auth", "secEnterprise"), parsed.get("target-datasource-id"),
                parsed.set("source-datasource-ids"), parsed.get("doc-ids-file"), Path.of(parsed.get("out", "out")));

        var inventories = Args.loggedOn(options.baseUrl, options.user, options.auth, client -> {
            List<DocumentRef> documents;
            if (options.docIdsFile == null) {
                documents = client.listDocuments();
            } else {
                documents = new ArrayList<>();
                for (var line : Files.readAllLines(Path.of(options.docIdsFile), StandardCharsets.UTF_8)) {
                    var l = Text.trim(line);
                    if (!l.isEmpty()) {
                        documents.add(new DocumentRef(Integer.parseInt(l), "", ""));
                    }
                }
            }

            System.out.println(documents.size() + " document(s) to inventory.");
            var list = new ArrayList<DocumentInventory>();
            for (var document : documents) {
                list.add(inventoryDocument(client, document, options));
            }

            return list;
        });

        Files.createDirectories(options.outDir);
        Map<DocumentInventory, List<ColourRisk>> colourRisks = new IdentityHashMap<>();
        inventories.forEach(doc -> colourRisks.put(doc, ColourRiskReport.evaluate(doc)));

        var documentRows = new ArrayList<List<String>>();
        for (var doc : inventories) {
            var risks = colourRisks.get(doc);
            var classification = doc.error == null
                    ? ReadinessClassifier.classify(doc)
                    : new ReadinessClassifier.Classification(Readiness.Error, "inventory incomplete");
            var anyInScope = doc.dataProviders.stream().anyMatch(dp -> dp.inScope);
            documentRows.add(Args.row(
                    doc.document.id(), doc.document.name(), doc.document.folderId(), classification.readiness().name(), classification.reason(),
                    doc.dataProviders.size(), doc.dataProviders.stream().filter(dp -> dp.inScope).count(), doc.countType("fhsql"),
                    doc.countStatus("Ok"), doc.countStatus("Ambiguous"), doc.countStatus("Not found"),
                    risks.stream().filter(r -> r.risk().equals(ColourRiskReport.HIGH)).count(),
                    risks.stream().filter(r -> r.risk().equals(ColourRiskReport.REVIEW)).count(),
                    doc.error != null || !anyInScope ? "n/a" : doc.alertersUnavailable ? "N" : "Y",
                    doc.error == null ? "" : doc.error));
        }

        Cli.writeCsv(options.outDir.resolve("documents.csv"),
                List.of("DocumentId", "DocumentName", "FolderId", "Readiness", "Reason", "DataProviders", "InScope", "FreeHandSql", "Ok", "Ambiguous", "NotFound",
                        "ColourHigh", "ColourReview", "AlertersInspected", "Error"),
                documentRows);

        var riskRows = new ArrayList<List<String>>();
        for (var doc : inventories) {
            for (var r : colourRisks.get(doc)) {
                riskRows.add(Args.row(doc.document.id(), r.kind(), r.id(), r.name(), r.expressionId(), r.objectName(), r.dataType(), r.operator(),
                        r.operands(), r.colours(), r.risk(), r.reason()));
            }
        }

        Cli.writeCsv(options.outDir.resolve("colour_risks.csv"),
                List.of("DocumentId", "Kind", "Id", "Name", "ExpressionId", "ObjectName", "DataType", "Operator", "Operands", "Colours", "Risk", "Reason"),
                riskRows);

        var providerRows = new ArrayList<List<String>>();
        for (var doc : inventories) {
            for (var dp : doc.dataProviders) {
                providerRows.add(Args.row(doc.document.id(), dp.dataProvider.id(), dp.dataProvider.name(), dp.dataProvider.dataSourceId(),
                        dp.dataProvider.dataSourceType(), dp.inScope ? "Y" : "N"));
            }
        }

        Cli.writeCsv(options.outDir.resolve("dataproviders.csv"),
                List.of("DocumentId", "DataProviderId", "DataProviderName", "DataSourceId", "DataSourceType", "InScope"),
                providerRows);

        var mappingRows = new ArrayList<List<String>>();
        for (var doc : inventories) {
            for (var dp : doc.dataProviders) {
                var byId = new HashMap<String, DictionaryObject>();
                dp.dictionary.stream().filter(o -> !o.dataSourceObjectId().isEmpty()).forEach(o -> byId.putIfAbsent(o.dataSourceObjectId(), o));
                for (var m : dp.mappings) {
                    var obj = byId.get(m.sourceId());
                    mappingRows.add(Args.row(doc.document.id(), dp.dataProvider.id(), m.status(), m.sourceId(),
                            obj == null ? "" : obj.name(), obj == null ? "" : obj.dataType(), obj == null ? "" : obj.qualification(), m.targetId()));
                }
            }
        }

        Cli.writeCsv(options.outDir.resolve("mappings.csv"),
                List.of("DocumentId", "DataProviderId", "Status", "SourceObjectId", "SourceObjectName", "DataType", "Qualification", "TargetObjectId"),
                mappingRows);

        System.out.println("Wrote documents.csv, dataproviders.csv, mappings.csv, colour_risks.csv to " + options.outDir.toAbsolutePath().normalize());
        return inventories.stream().anyMatch(d -> d.error != null) ? 1 : 0;
    }

    private static DocumentInventory inventoryDocument(RaylightClient client, DocumentRef document, Options options) throws InterruptedIOException {
        var inventory = new DocumentInventory(document);
        try {
            if (document.name().isEmpty()) {
                inventory = new DocumentInventory(client.getDocument(document.id()).withId(document.id()));
            }

            for (var dp : client.getDataProviders(document.id())) {
                var isUniverse = dp.dataSourceType().equals("unx"); // Only UNX providers are being moved.
                var inScope = isUniverse && (options.sourceDataSourceIds.isEmpty() || options.sourceDataSourceIds.contains(dp.dataSourceId()));
                inventory.dataProviders.add(new DataProviderInventory(dp, inScope,
                        inScope ? client.getDictionary(document.id(), dp.id()) : List.of(),
                        inScope ? client.getProposedMappings(document.id(), dp.id(), options.targetDataSourceId) : List.of()));
            }

            // Colour inputs are only worth fetching for documents that will actually be repointed.
            if (inventory.dataProviders.stream().anyMatch(dp -> dp.inScope)) {
                var alerterIds = client.getAlerterIds(document.id());
                inventory.alertersUnavailable = alerterIds == null;
                for (var alerterId : alerterIds == null ? List.<String>of() : alerterIds) {
                    inventory.alerters.add(client.getAlerter(document.id(), alerterId));
                }

                inventory.palettes.addAll(client.getPalettes(document.id()));
            }
        } catch (InterruptedIOException ex) {
            throw ex;
        } catch (Exception ex) {
            inventory.error = ex.getMessage();
            System.err.println("[ERROR] Doc " + document.id() + ": " + ex.getMessage());
        } finally {
            // The GETs above open the document on the server; always release it.
            try {
                client.unload(document.id());
            } catch (Exception ex) {
                System.err.println("[WARN] Doc " + document.id() + ": unload failed: " + ex.getMessage());
            }
        }

        return inventory;
    }
}
