package webisourceinventory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import webisourceinventory.Models.AlerterDetail;
import webisourceinventory.Models.DataProviderRef;
import webisourceinventory.Models.ElementRef;
import webisourceinventory.Models.FreeHandSqlDetail;
import webisourceinventory.Models.PaletteRef;
import webisourceinventory.Models.ProviderObject;
import webisourceinventory.Models.QueryPlanDetail;
import webisourceinventory.Models.ReportRef;
import webisourceinventory.Models.VariableDetail;
import webisourceinventory.Models.XmlBlob;

/** Everything stage 4 reads from one document. Built the same way for an original and its clone. */
public final class DocumentSnapshot {
    public final int documentId;

    /** (provider name, object) for every provider's dictionary, of any type. */
    public final List<ProviderObject> objects = new ArrayList<>();

    public final List<VariableDetail> variables = new ArrayList<>();

    public final List<AlerterDetail> alerters = new ArrayList<>();

    public boolean alertersUnavailable;

    public final List<PaletteRef> palettes = new ArrayList<>();

    public final List<ReportRef> reports = new ArrayList<>();

    public final List<ElementRef> elements = new ArrayList<>();

    /** Every data provider, so the comparison can tell which ones now run on another data source. */
    public final List<DataProviderRef> dataProviders = new ArrayList<>();

    /** The SQL of each universe provider, by provider name. */
    public final Map<String, QueryPlanDetail> queryPlans = new LinkedHashMap<>();

    public final List<FreeHandSqlDetail> freeHandSql = new ArrayList<>();

    /** The query definition XML of each UNX provider, by provider name. */
    public final Map<String, String> querySpecs = new LinkedHashMap<>();

    /** The structure XML of each report tab, by report name. */
    public final Map<String, String> reportSpecs = new LinkedHashMap<>();

    /** Merged dimensions, input controls, report filters and palettes, compared as XML. */
    public final List<XmlBlob> blobs = new ArrayList<>();

    /** What could not be read, with the server's reason. Reported instead of failing the whole document. */
    public final List<String> unread = new ArrayList<>();

    public DocumentSnapshot(int documentId) {
        this.documentId = documentId;
    }

    /** Turns an expression ID (DP0.DO93 or a variable ID such as L6) into a name; null when it resolves to nothing. */
    public String resolveName(String expressionId) {
        for (var o : objects) {
            if (o.object().id().equals(expressionId)) {
                return "[" + o.provider() + "].[" + o.object().name() + "]";
            }
        }

        for (var v : variables) {
            if (v.id().equals(expressionId)) {
                return "[" + v.name() + "]";
            }
        }

        return null;
    }

    public static DocumentSnapshot read(RaylightClient client, int documentId, boolean deep) throws IOException {
        var snapshot = new DocumentSnapshot(documentId);
        try {
            // Every provider type is read, not only UNX: an alerter or variable may use an object from an
            // Excel, UNV or free-hand SQL provider, and it must still resolve to a name.
            snapshot.dataProviders.addAll(client.getDataProviders(documentId));
            for (var dp : snapshot.dataProviders) {
                try {
                    var detail = client.getDataProviderXml(documentId, dp.id());
                    for (var o : RaylightXml.parseDictionary(detail)) {
                        snapshot.objects.add(new ProviderObject(dp.name(), o));
                    }

                    if (dp.dataSourceType().equals("fhsql")) {
                        snapshot.freeHandSql.add(new FreeHandSqlDetail(dp.name(), dp.dataSourceId(), RaylightXml.parseProperty(detail, "sql")));
                    }
                } catch (IOException ex) {
                    if (dp.dataSourceType().equals("unx")) {
                        throw ex;
                    }

                    System.err.println("[WARN] Doc " + documentId + ": dictionary of " + dp.dataSourceType() + " provider " + dp.id() + " not read: " + ex.getMessage());
                }

                if (dp.dataSourceType().equals("unx") || dp.dataSourceType().equals("unv")) {
                    snapshot.tryRead("SQL of provider '" + dp.name() + "'",
                            () -> snapshot.queryPlans.put(dp.name(), client.getQueryPlan(documentId, dp.id())));
                }

                if (dp.dataSourceType().equals("unx")) {
                    snapshot.tryRead("query definition of provider '" + dp.name() + "'",
                            () -> snapshot.querySpecs.put(dp.name(), client.getQuerySpecification(documentId, dp.id())));
                }
            }

            snapshot.variables.addAll(client.getVariables(documentId));

            var alerterIds = client.getAlerterIds(documentId);
            snapshot.alertersUnavailable = alerterIds == null;
            for (var id : alerterIds == null ? List.<String>of() : alerterIds) {
                snapshot.alerters.add(client.getAlerter(documentId, id));
            }

            var palettes = client.getPalettesXml(documentId);
            if (palettes != null) {
                snapshot.palettes.addAll(RaylightXml.parsePalettes(palettes));
                snapshot.blobs.add(new XmlBlob("Palette", "custom palettes", palettes));
            }

            snapshot.tryReadBlob("Link", "merged dimensions", () -> client.getLinksXml(documentId));
            snapshot.tryReadBlob("InputControl", "document", () -> client.getDocumentInputControlsXml(documentId));

            snapshot.reports.addAll(client.getReports(documentId));
            for (var report : snapshot.reports) {
                // A deep inspection asks for allInfo, which returns every element's style in this one call.
                snapshot.elements.addAll(client.getElements(documentId, report, deep));

                snapshot.tryRead("layout of report '" + report.name() + "'",
                        () -> snapshot.reportSpecs.put(report.name(), client.getReportSpecification(documentId, report.id())));
                snapshot.tryReadBlob("Filter", report.name(), () -> client.getReportDataFilterXml(documentId, report.id()));
                snapshot.tryReadBlob("InputControl", report.name(), () -> client.getReportInputControlsXml(documentId, report.id()));
            }

            return snapshot;
        } finally {
            try {
                client.unload(documentId);
            } catch (Exception ex) {
                System.err.println("[WARN] Doc " + documentId + ": unload failed: " + ex.getMessage());
            }
        }
    }

    @FunctionalInterface
    private interface Read {
        void run() throws IOException;
    }

    @FunctionalInterface
    private interface ReadXml {
        String get() throws IOException;
    }

    /** Runs one optional read. A refusal by the server is recorded in {@link #unread} and the rest goes on. */
    private void tryRead(String what, Read read) throws IOException {
        try {
            read.run();
        } catch (java.io.InterruptedIOException ex) {
            throw ex;
        } catch (IOException | RaylightXml.XmlParseException ex) {
            unread.add(what + ": " + ex.getMessage());
        }
    }

    /** Reads one XML payload to compare as it is. Nothing is kept when the endpoint does not exist (null). */
    private void tryReadBlob(String area, String item, ReadXml read) throws IOException {
        tryRead(area + " (" + item + ")", () -> {
            var xml = read.get();
            if (xml != null) {
                blobs.add(new XmlBlob(area, item, xml));
            }
        });
    }
}
