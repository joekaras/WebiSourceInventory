package webisourceinventory;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import webisourceinventory.Models.AlerterDetail;
import webisourceinventory.Models.DataProviderRef;
import webisourceinventory.Models.DictionaryObject;
import webisourceinventory.Models.DocumentRef;
import webisourceinventory.Models.ElementRef;
import webisourceinventory.Models.ObjectMapping;
import webisourceinventory.Models.PaletteRef;
import webisourceinventory.Models.QueryPlanDetail;
import webisourceinventory.Models.RefreshResult;
import webisourceinventory.Models.ReportRef;
import webisourceinventory.Models.VariableDetail;

/**
 * Raylight client. The calls that change something on the server are logon, logoff, the "state = Unused"
 * PUT that closes a document the server opened to answer a GET, and the copy, mapping, save and refresh
 * calls that the clone, remap and verify commands make on purpose.
 */
public final class RaylightClient implements AutoCloseable {
    private static final int PAGE_SIZE = 50; // REST guide 8.1.2: limit range is [0, 50].
    private static final Duration TIMEOUT = Duration.ofMinutes(5);
    private static final String TOKEN_HEADER = "X-SAP-LogonToken";

    /** An HTTP answer that was not a success. StatusCode is 0 when there was no answer at all. */
    public static final class RaylightHttpException extends IOException {
        private static final long serialVersionUID = 1L;
        private final int statusCode;

        public RaylightHttpException(String message, int statusCode) {
            super(message);
            this.statusCode = statusCode;
        }

        public int statusCode() {
            return statusCode;
        }
    }

    private final HttpClient http;
    private final String baseUrl;      // e.g. http://server:6405/biprws
    private final String raylightUrl;  // {base}/raylight/v1
    private volatile String token;

    public RaylightClient(String baseUrl) {
        this(baseUrl, HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .proxy(ProxySelector.getDefault())
                .connectTimeout(Duration.ofSeconds(30))
                .build());
    }

    public RaylightClient(String baseUrl, HttpClient http) {
        var trimmed = baseUrl;
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }

        this.baseUrl = trimmed;
        this.raylightUrl = trimmed + "/raylight/v1";
        this.http = http;
    }

    public void logon(String user, String password, String auth) throws IOException {
        var body = "<attrs xmlns=\"http://www.sap.com/rws/bip\">"
                + "<attr name=\"userName\" type=\"string\">" + RaylightXml.escape(user) + "</attr>"
                + "<attr name=\"password\" type=\"string\">" + RaylightXml.escape(password) + "</attr>"
                + "<attr name=\"auth\" type=\"string\">" + RaylightXml.escape(auth) + "</attr>"
                + "</attrs>";

        var response = send(request(baseUrl + "/logon/long", "application/xml").POST(xml(body)));
        if (!isSuccess(response)) {
            throw new RaylightHttpException("Logon failed: " + response.statusCode(), response.statusCode());
        }

        var header = response.headers().firstValue(TOKEN_HEADER);
        var value = header.isPresent() ? stripQuotes(header.get()) : RaylightXml.parseLogonToken(text(response));
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("Logon succeeded but no logon token was returned.");
        }

        token = value;
    }

    public void logoff() throws IOException {
        send(request(baseUrl + "/logoff", "application/xml").POST(HttpRequest.BodyPublishers.noBody()));
    }

    public List<DocumentRef> listDocuments() throws IOException {
        var all = new ArrayList<DocumentRef>();
        for (var offset = 0; ; offset += PAGE_SIZE) {
            var page = RaylightXml.parseDocuments(get("/documents?offset=" + offset + "&limit=" + PAGE_SIZE));
            all.addAll(page);
            if (page.size() < PAGE_SIZE) {
                return all;
            }
        }
    }

    public DocumentRef getDocument(int documentId) throws IOException {
        var documents = RaylightXml.parseDocuments(get("/documents/" + documentId));
        return documents.isEmpty() ? new DocumentRef(documentId, "", "") : documents.get(0);
    }

    public List<DataProviderRef> getDataProviders(int documentId) throws IOException {
        return RaylightXml.parseDataProviders(get("/documents/" + documentId + "/dataproviders"));
    }

    public List<DictionaryObject> getDictionary(int documentId, String dataProviderId) throws IOException {
        return RaylightXml.parseDictionary(getDataProviderXml(documentId, dataProviderId));
    }

    /** Raw details of a data provider: its dictionary and its properties, such as free-hand SQL text (REST guide 8.6.2). */
    public String getDataProviderXml(int documentId, String dataProviderId) throws IOException {
        return get("/documents/" + documentId + "/dataproviders/" + esc(dataProviderId));
    }

    /** The SQL a data provider runs (REST guide 8.6.11). */
    public QueryPlanDetail getQueryPlan(int documentId, String dataProviderId) throws IOException {
        return RaylightXml.parseQueryPlan(get("/documents/" + documentId + "/dataproviders/" + esc(dataProviderId) + "/queryplan"));
    }

    /** The query definition: result objects, filters and query properties (REST guide 8.6.13). */
    public String getQuerySpecification(int documentId, String dataProviderId) throws IOException {
        return get("/documents/" + documentId + "/dataproviders/" + esc(dataProviderId) + "/specification", "text/xml");
    }

    /** The structure of a report tab: its blocks, cells and cell formulas (REST guide 8.2.13). */
    public String getReportSpecification(int documentId, String reportId) throws IOException {
        return get("/documents/" + documentId + "/reports/" + esc(reportId) + "/specification", "text/xml");
    }

    /**
     * Every merged dimension with the expressions it links, as one &lt;links&gt; document (REST guide 8.1.16).
     * Null when the endpoint does not exist.
     */
    public String getLinksXml(int documentId) throws IOException {
        var list = tryGetRaw("/documents/" + documentId + "/links");
        if (list == null) {
            return null;
        }

        var links = new StringBuilder("<links>");
        for (var id : RaylightXml.parseIds(list, "link")) {
            var link = get("/documents/" + documentId + "/links/" + esc(id));
            RaylightXml.parse(link); // Fails here, as the C# version does, when an answer is not XML.
            links.append(withoutDeclaration(link));
        }

        return links.append("</links>").toString();
    }

    /** Custom palettes as returned by the server, colours included; null when the endpoint does not exist. */
    public String getPalettesXml(int documentId) throws IOException {
        return tryGetRaw("/documents/" + documentId + "/palettes");
    }

    /** Input controls of the document with their details (REST guide 8.5.1.1); null when the endpoint does not exist. */
    public String getDocumentInputControlsXml(int documentId) throws IOException {
        return tryGetRaw("/documents/" + documentId + "/inputcontrols?allInfo=true");
    }

    /** Input controls of one report tab with their details (REST guide 8.5.2); null when the endpoint does not exist. */
    public String getReportInputControlsXml(int documentId, String reportId) throws IOException {
        return tryGetRaw("/documents/" + documentId + "/reports/" + esc(reportId) + "/inputcontrols?allInfo=true");
    }

    /** The data filter of one report tab (REST guide 8.2.12.2); null when the endpoint does not exist. */
    public String getReportDataFilterXml(int documentId, String reportId) throws IOException {
        return tryGetRaw("/documents/" + documentId + "/reports/" + esc(reportId) + "/datafilter");
    }

    /** Proposed mapping only (GET). Nothing is applied to the document. */
    public List<ObjectMapping> getProposedMappings(int documentId, String dataProviderId, String targetDataSourceId) throws IOException {
        return RaylightXml.parseMappings(get("/documents/" + documentId + "/dataproviders/mappings"
                + "?originDataproviderIds=" + esc(dataProviderId) + "&targetDatasourceId=" + esc(targetDataSourceId)));
    }

    /** Alerter IDs of a document; null when the endpoint does not exist on this server version. */
    public List<String> getAlerterIds(int documentId) throws IOException {
        var xml = tryGetRaw("/documents/" + documentId + "/alerters");
        return xml == null ? null : RaylightXml.parseAlerterIds(xml);
    }

    public AlerterDetail getAlerter(int documentId, String alerterId) throws IOException {
        return RaylightXml.parseAlerter(get("/documents/" + documentId + "/alerters/" + esc(alerterId)));
    }

    /** Custom palettes attached to a document; empty when the endpoint does not exist. */
    public List<PaletteRef> getPalettes(int documentId) throws IOException {
        var xml = tryGetRaw("/documents/" + documentId + "/palettes");
        return xml == null ? List.of() : RaylightXml.parsePalettes(xml);
    }

    public List<VariableDetail> getVariables(int documentId) throws IOException {
        var variables = new ArrayList<VariableDetail>();
        for (var id : RaylightXml.parseVariableIds(get("/documents/" + documentId + "/variables"))) {
            variables.add(RaylightXml.parseVariable(get("/documents/" + documentId + "/variables/" + esc(id))));
        }

        return variables;
    }

    public List<ReportRef> getReports(int documentId) throws IOException {
        return RaylightXml.parseReports(get("/documents/" + documentId + "/reports"));
    }

    /**
     * Elements of a report. With allInfo the server includes each element's details,
     * so their colours come back in the same single call (since 4.2 SP04).
     */
    public List<ElementRef> getElements(int documentId, ReportRef report, boolean allInfo) throws IOException {
        return RaylightXml.parseElements(get("/documents/" + documentId + "/reports/" + esc(report.id()) + "/elements"
                + (allInfo ? "?allInfo=true" : "")), report.name());
    }

    /**
     * Refreshes a document, answering each prompt or context with the value it was last answered with
     * (REST guide 8.10.2). Runs the document's queries against its database. Nothing is saved.
     */
    public RefreshResult refreshWithPreviousAnswers(int documentId) throws IOException {
        var answers = new ArrayList<String>();
        String body = null;
        for (var round = 0; round < 8; round++) {
            var url = raylightUrl + "/documents/" + documentId + "/parameters?lovInfo=false";
            var response = send(request(url, "application/xml").PUT(body == null ? HttpRequest.BodyPublishers.noBody() : xml(body)));
            throwIfFailed(response, "PUT /documents/" + documentId + "/parameters");
            var asks = RaylightXml.parseRefreshResponse(text(response));
            if (asks == null) {
                return new RefreshResult(true, "refreshed", String.join("; ", answers));
            }

            var unanswerable = asks.stream().filter(a -> a.previous().isEmpty() && !a.optional()).toList();
            if (!unanswerable.isEmpty() || asks.isEmpty()) {
                return new RefreshResult(false,
                        "needs an answer with no previous value: " + unanswerable.stream().map(a -> a.type() + " '" + a.name() + "'").collect(Collectors.joining(", ")),
                        String.join("; ", answers));
            }

            for (var a : asks) {
                answers.add(a.name() + "=" + a.previous().stream().map(v -> v.text()).collect(Collectors.joining("|")));
            }

            var sb = new StringBuilder("<parameters>");
            for (var a : asks) {
                if (a.previous().isEmpty()) {
                    continue;
                }

                sb.append("<parameter><id>").append(RaylightXml.escape(a.id())).append("</id><answer><values>");
                for (var v : a.previous()) {
                    sb.append(v.id().isEmpty() ? "<value>" : "<value id=\"" + RaylightXml.escape(v.id()) + "\">")
                            .append(RaylightXml.escape(v.text())).append("</value>");
                }

                sb.append("</values></answer></parameter>");
            }

            body = sb.append("</parameters>").toString();
        }

        return new RefreshResult(false, "still asking for parameters after 8 rounds", String.join("; ", answers));
    }

    public int getFlowCount(int documentId, String dataProviderId) throws IOException {
        return Integer.parseInt(Text.trim(get("/documents/" + documentId + "/dataproviders/" + esc(dataProviderId) + "/flows/count", "text/plain")));
    }

    /** Raw rows of one data provider flow as semicolon-separated text (REST guide 8.6.9). */
    public String getFlowCsv(int documentId, String dataProviderId, int flow) throws IOException {
        return get("/documents/" + documentId + "/dataproviders/" + esc(dataProviderId) + "/flows/" + flow, "text/plain");
    }

    /** Whole report rendered as HTML (REST guide 8.2.9.1, listing mode). */
    public String exportReportHtml(int documentId, String reportId) throws IOException {
        return get("/documents/" + documentId + "/reports/" + esc(reportId), "text/html");
    }

    /** Whole report as displayed, one line per row, comma-separated and double-quoted (REST guide 8.2.9.1). */
    public String exportReportCsv(int documentId, String reportId) throws IOException {
        return get("/documents/" + documentId + "/reports/" + esc(reportId) + "?textQualifier=%22&columnDelimiter=%2C", "text/csv");
    }

    /** Whole report as displayed, as plain text (REST guide 8.2.9.1). The fallback when CSV is refused. */
    public String exportReportText(int documentId, String reportId) throws IOException {
        return get("/documents/" + documentId + "/reports/" + esc(reportId), "text/plain");
    }

    /** Whole report as a PDF (REST guide 8.2.9.1). */
    public byte[] exportReportPdf(int documentId, String reportId) throws IOException {
        return getBytes("/documents/" + documentId + "/reports/" + esc(reportId), "application/pdf");
    }

    /** One chart rendered as a PNG image (REST guide 8.4.12). */
    public byte[] exportElementImage(int documentId, String reportId, String elementId) throws IOException {
        return getBytes("/documents/" + documentId + "/reports/" + esc(reportId) + "/elements/" + esc(elementId), "image/png");
    }

    /**
     * Copies a document into a folder and returns the new document's ID (REST guide 8.1.6).
     * The original is not opened or changed.
     */
    public String copyDocument(int sourceDocumentId, String name, String folderId) throws IOException {
        var body = "<document>" + (name.isEmpty() ? "" : "<name>" + RaylightXml.escape(name) + "</name>")
                + "<folderId>" + RaylightXml.escape(folderId) + "</folderId></document>";

        var response = send(request(raylightUrl + "/documents?sourceId=" + sourceDocumentId, "application/xml").POST(xml(body)));
        var text = text(response);
        if (!isSuccess(response)) {
            throw new RaylightHttpException("POST /documents?sourceId=" + sourceDocumentId + " -> " + response.statusCode() + ": " + first(text, 300),
                    response.statusCode());
        }

        var id = RaylightXml.parseCreatedId(text);
        if (id.isEmpty()) {
            throw new IllegalStateException("Copy of " + sourceDocumentId + " succeeded but the response carried no new ID.");
        }

        return id;
    }

    /**
     * Applies an explicit object mapping to the given data providers (REST guide 8.6.7.3).
     * This modifies the open document on the server; nothing is persisted until {@link #save}.
     */
    public void applyMappings(int documentId, String dataProviderIds, String targetDataSourceId, List<ObjectMapping> mappings) throws IOException {
        var body = new StringBuilder("<mappings><content>");
        for (var m : mappings) {
            body.append("<mapping><source><id>").append(RaylightXml.escape(m.sourceId())).append("</id></source><target><id>")
                    .append(RaylightXml.escape(m.targetId())).append("</id></target></mapping>");
        }

        body.append("</content></mappings>");
        var url = "/documents/" + documentId + "/dataproviders/mappings"
                + "?originDataproviderIds=" + esc(dataProviderIds) + "&targetDatasourceId=" + esc(targetDataSourceId);
        var response = send(request(raylightUrl + url, "application/xml").POST(xml(body.toString())));
        throwIfFailed(response, "POST " + url);
    }

    /** Saves a modified document: PUT with no body (REST guide 8.1.10). */
    public void save(int documentId) throws IOException {
        var response = send(request(raylightUrl + "/documents/" + documentId, "application/xml").PUT(HttpRequest.BodyPublishers.noBody()));
        throwIfFailed(response, "PUT /documents/" + documentId);
    }

    /** Number of prompts and contexts on a document; null when the endpoint does not exist. */
    public Integer getParameterCount(int documentId) throws IOException {
        var xml = tryGetRaw("/documents/" + documentId + "/parameters?lovInfo=false");
        return xml == null ? null : RaylightXml.count(xml, "parameter");
    }

    /** Closes the document on the server so its memory is released (REST guide 8.1.x, state Unused). */
    public void unload(int documentId) throws IOException {
        var response = send(request(raylightUrl + "/documents/" + documentId, "application/xml")
                .PUT(xml("<document><state>Unused</state></document>")));
        if (!isSuccess(response)) {
            throw new RaylightHttpException("Response status code does not indicate success: " + response.statusCode(), response.statusCode());
        }
    }

    @Override
    public void close() {
        // The JDK HTTP client needs no explicit release before Java 21; nothing to do.
    }

    /** Raw GET of a Raylight resource; null when the server answers 404 (resource not on this version). */
    public String tryGetRaw(String relativeUrl) throws IOException {
        try {
            return get(relativeUrl);
        } catch (RaylightHttpException ex) {
            if (ex.statusCode() == 404) {
                return null;
            }

            throw ex;
        }
    }

    private String get(String relativeUrl) throws IOException {
        return get(relativeUrl, "application/xml");
    }

    private String get(String relativeUrl, String accept) throws IOException {
        var response = send(request(raylightUrl + relativeUrl, accept).GET());
        var text = text(response);
        if (!isSuccess(response)) {
            throw new RaylightHttpException("GET " + relativeUrl + " -> " + response.statusCode() + ": " + first(text, 300), response.statusCode());
        }

        return text;
    }

    private byte[] getBytes(String relativeUrl, String accept) throws IOException {
        var response = send(request(raylightUrl + relativeUrl, accept).GET());
        if (!isSuccess(response)) {
            throw new RaylightHttpException("GET " + relativeUrl + " -> " + response.statusCode() + ": " + first(text(response), 300), response.statusCode());
        }

        return response.body();
    }

    private static void throwIfFailed(HttpResponse<byte[]> response, String what) throws RaylightHttpException {
        if (!isSuccess(response)) {
            throw new RaylightHttpException(what + " -> " + response.statusCode() + ": " + first(text(response), 300), response.statusCode());
        }
    }

    private HttpRequest.Builder request(String url, String accept) {
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).header("Accept", accept);
        var current = token;
        if (current != null) {
            // REST guide 4.x: the token value goes between double quotes.
            builder.header(TOKEN_HEADER, "\"" + current + "\"");
        }

        return builder;
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder builder) throws IOException {
        try {
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            var interrupted = new InterruptedIOException("interrupted");
            interrupted.initCause(ex);
            throw interrupted;
        }
    }

    private static HttpRequest.BodyPublisher xml(String body) {
        return HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
    }

    private static boolean isSuccess(HttpResponse<?> response) {
        return response.statusCode() >= 200 && response.statusCode() <= 299;
    }

    /** The body as text, in the charset the server named, UTF-8 when it named none. */
    private static String text(HttpResponse<byte[]> response) {
        var charset = StandardCharsets.UTF_8;
        var contentType = response.headers().firstValue("Content-Type").orElse("");
        for (var part : contentType.split(";")) {
            var p = part.trim();
            if (p.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                try {
                    charset = Charset.forName(stripQuotes(p.substring(8)));
                } catch (IllegalArgumentException ex) {
                    // Unknown charset: keep UTF-8.
                }
            }
        }

        return new String(response.body(), charset);
    }

    private static String first(String text, int length) {
        return text.length() > length ? text.substring(0, length) : text;
    }

    private static String stripQuotes(String value) {
        var v = value;
        while (v.startsWith("\"")) {
            v = v.substring(1);
        }

        while (v.endsWith("\"")) {
            v = v.substring(0, v.length() - 1);
        }

        return v;
    }

    private static String withoutDeclaration(String xml) {
        var s = xml.stripLeading();
        if (s.startsWith("\uFEFF")) {
            s = s.substring(1);
        }

        if (s.startsWith("<?xml")) {
            var end = s.indexOf("?>");
            if (end >= 0) {
                s = s.substring(end + 2);
            }
        }

        return s.strip();
    }

    private static String esc(String value) {
        return Text.escapeDataString(value);
    }
}
