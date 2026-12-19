using System.Text;
using System.Xml.Linq;

namespace WebiSourceInventory;

/// <summary>
/// Read-only Raylight client. The only non-GET calls are logon, logoff, and the
/// "state = Unused" PUT that closes a document the server opened to answer a GET.
/// </summary>
public sealed class RaylightClient : IDisposable
{
    private const int PageSize = 50; // REST guide 8.1.2: limit range is [0, 50].

    private readonly HttpClient _http;
    private readonly string _baseUrl;      // e.g. http://server:6405/biprws
    private readonly string _raylightUrl;  // {base}/raylight/v1

    public RaylightClient(string baseUrl, HttpClient? http = null)
    {
        _baseUrl = baseUrl.TrimEnd('/');
        _raylightUrl = _baseUrl + "/raylight/v1";
        _http = http ?? new HttpClient { Timeout = TimeSpan.FromMinutes(5) };
        _http.DefaultRequestHeaders.Accept.ParseAdd("application/xml");
    }

    public async Task LogonAsync(string user, string password, string auth, CancellationToken ct)
    {
        XNamespace ns = "http://www.sap.com/rws/bip";
        var body = new XElement(ns + "attrs",
            new XElement(ns + "attr", new XAttribute("name", "userName"), new XAttribute("type", "string"), user),
            new XElement(ns + "attr", new XAttribute("name", "password"), new XAttribute("type", "string"), password),
            new XElement(ns + "attr", new XAttribute("name", "auth"), new XAttribute("type", "string"), auth));

        using var response = await _http.PostAsync(_baseUrl + "/logon/long", XmlContent(body.ToString()), ct).ConfigureAwait(false);
        var text = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode)
        {
            throw new HttpRequestException($"Logon failed: {(int)response.StatusCode} {response.ReasonPhrase}");
        }

        var token = response.Headers.TryGetValues("X-SAP-LogonToken", out var values)
            ? values.FirstOrDefault()?.Trim('"')
            : RaylightXml.ParseLogonToken(text);
        if (string.IsNullOrEmpty(token))
        {
            throw new InvalidOperationException("Logon succeeded but no logon token was returned.");
        }

        // REST guide 4.x: the token value goes between double quotes.
        _http.DefaultRequestHeaders.Remove("X-SAP-LogonToken");
        _http.DefaultRequestHeaders.TryAddWithoutValidation("X-SAP-LogonToken", "\"" + token + "\"");
    }

    public async Task LogoffAsync()
    {
        using var response = await _http.PostAsync(_baseUrl + "/logoff", null).ConfigureAwait(false);
    }

    public async Task<List<DocumentRef>> ListDocumentsAsync(CancellationToken ct)
    {
        var all = new List<DocumentRef>();
        for (var offset = 0; ; offset += PageSize)
        {
            var page = RaylightXml.ParseDocuments(await GetAsync($"/documents?offset={offset}&limit={PageSize}", ct).ConfigureAwait(false));
            all.AddRange(page);
            if (page.Count < PageSize)
            {
                return all;
            }
        }
    }

    public async Task<DocumentRef> GetDocumentAsync(int documentId, CancellationToken ct) =>
        RaylightXml.ParseDocuments(await GetAsync($"/documents/{documentId}", ct).ConfigureAwait(false)).FirstOrDefault()
        ?? new DocumentRef(documentId, string.Empty, string.Empty);

    public async Task<List<DataProviderRef>> GetDataProvidersAsync(int documentId, CancellationToken ct) =>
        RaylightXml.ParseDataProviders(await GetAsync($"/documents/{documentId}/dataproviders", ct).ConfigureAwait(false));

    public async Task<List<DictionaryObject>> GetDictionaryAsync(int documentId, string dataProviderId, CancellationToken ct) =>
        RaylightXml.ParseDictionary(await GetAsync($"/documents/{documentId}/dataproviders/{Uri.EscapeDataString(dataProviderId)}", ct).ConfigureAwait(false));

    /// <summary>Raw details of a data provider: its dictionary and its properties, such as free-hand SQL text (REST guide 8.6.2).</summary>
    public Task<string> GetDataProviderXmlAsync(int documentId, string dataProviderId, CancellationToken ct) =>
        GetAsync($"/documents/{documentId}/dataproviders/{Uri.EscapeDataString(dataProviderId)}", ct);

    /// <summary>The SQL a data provider runs (REST guide 8.6.11).</summary>
    public async Task<QueryPlanDetail> GetQueryPlanAsync(int documentId, string dataProviderId, CancellationToken ct) =>
        RaylightXml.ParseQueryPlan(await GetAsync($"/documents/{documentId}/dataproviders/{Uri.EscapeDataString(dataProviderId)}/queryplan", ct).ConfigureAwait(false));

    /// <summary>The query definition: result objects, filters and query properties (REST guide 8.6.13).</summary>
    public Task<string> GetQuerySpecificationAsync(int documentId, string dataProviderId, CancellationToken ct) =>
        GetAsync($"/documents/{documentId}/dataproviders/{Uri.EscapeDataString(dataProviderId)}/specification", ct, "text/xml");

    /// <summary>The structure of a report tab: its blocks, cells and cell formulas (REST guide 8.2.13).</summary>
    public Task<string> GetReportSpecificationAsync(int documentId, string reportId, CancellationToken ct) =>
        GetAsync($"/documents/{documentId}/reports/{Uri.EscapeDataString(reportId)}/specification", ct, "text/xml");

    /// <summary>
    /// Every merged dimension with the expressions it links, as one &lt;links&gt; document (REST guide 8.1.16).
    /// Null when the endpoint does not exist.
    /// </summary>
    public async Task<string?> GetLinksXmlAsync(int documentId, CancellationToken ct)
    {
        var list = await TryGetRawAsync($"/documents/{documentId}/links", ct).ConfigureAwait(false);
        if (list is null)
        {
            return null;
        }

        var links = new XElement("links");
        foreach (var id in RaylightXml.ParseIds(list, "link"))
        {
            links.Add(XElement.Parse(await GetAsync($"/documents/{documentId}/links/{Uri.EscapeDataString(id)}", ct).ConfigureAwait(false)));
        }

        return links.ToString(SaveOptions.DisableFormatting);
    }

    /// <summary>Custom palettes as returned by the server, colours included; null when the endpoint does not exist.</summary>
    public Task<string?> GetPalettesXmlAsync(int documentId, CancellationToken ct) =>
        TryGetRawAsync($"/documents/{documentId}/palettes", ct);

    /// <summary>Input controls of the document with their details (REST guide 8.5.1.1); null when the endpoint does not exist.</summary>
    public Task<string?> GetDocumentInputControlsXmlAsync(int documentId, CancellationToken ct) =>
        TryGetRawAsync($"/documents/{documentId}/inputcontrols?allInfo=true", ct);

    /// <summary>Input controls of one report tab with their details (REST guide 8.5.2); null when the endpoint does not exist.</summary>
    public Task<string?> GetReportInputControlsXmlAsync(int documentId, string reportId, CancellationToken ct) =>
        TryGetRawAsync($"/documents/{documentId}/reports/{Uri.EscapeDataString(reportId)}/inputcontrols?allInfo=true", ct);

    /// <summary>The data filter of one report tab (REST guide 8.2.12.2); null when the endpoint does not exist.</summary>
    public Task<string?> GetReportDataFilterXmlAsync(int documentId, string reportId, CancellationToken ct) =>
        TryGetRawAsync($"/documents/{documentId}/reports/{Uri.EscapeDataString(reportId)}/datafilter", ct);

    /// <summary>Proposed mapping only (GET). Nothing is applied to the document.</summary>
    public async Task<List<ObjectMapping>> GetProposedMappingsAsync(int documentId, string dataProviderId, string targetDataSourceId, CancellationToken ct) =>
        RaylightXml.ParseMappings(await GetAsync(
            $"/documents/{documentId}/dataproviders/mappings" +
            $"?originDataproviderIds={Uri.EscapeDataString(dataProviderId)}&targetDatasourceId={Uri.EscapeDataString(targetDataSourceId)}",
            ct).ConfigureAwait(false));

    /// <summary>Alerter IDs of a document; null when the endpoint does not exist on this server version.</summary>
    public async Task<List<string>?> GetAlerterIdsAsync(int documentId, CancellationToken ct)
    {
        var xml = await TryGetRawAsync($"/documents/{documentId}/alerters", ct).ConfigureAwait(false);
        return xml is null ? null : RaylightXml.ParseAlerterIds(xml);
    }

    public async Task<AlerterDetail> GetAlerterAsync(int documentId, string alerterId, CancellationToken ct) =>
        RaylightXml.ParseAlerter(await GetAsync($"/documents/{documentId}/alerters/{Uri.EscapeDataString(alerterId)}", ct).ConfigureAwait(false));

    /// <summary>Custom palettes attached to a document; empty when the endpoint does not exist.</summary>
    public async Task<List<PaletteRef>> GetPalettesAsync(int documentId, CancellationToken ct)
    {
        var xml = await TryGetRawAsync($"/documents/{documentId}/palettes", ct).ConfigureAwait(false);
        return xml is null ? [] : RaylightXml.ParsePalettes(xml);
    }

    public async Task<List<VariableDetail>> GetVariablesAsync(int documentId, CancellationToken ct)
    {
        var variables = new List<VariableDetail>();
        foreach (var id in RaylightXml.ParseVariableIds(await GetAsync($"/documents/{documentId}/variables", ct).ConfigureAwait(false)))
        {
            variables.Add(RaylightXml.ParseVariable(await GetAsync($"/documents/{documentId}/variables/{Uri.EscapeDataString(id)}", ct).ConfigureAwait(false)));
        }

        return variables;
    }

    public async Task<List<ReportRef>> GetReportsAsync(int documentId, CancellationToken ct) =>
        RaylightXml.ParseReports(await GetAsync($"/documents/{documentId}/reports", ct).ConfigureAwait(false));

    /// <summary>
    /// Elements of a report. With <paramref name="allInfo"/> the server includes each element's details,
    /// so their colours come back in the same single call (since 4.2 SP04).
    /// </summary>
    public async Task<List<ElementRef>> GetElementsAsync(int documentId, ReportRef report, bool allInfo, CancellationToken ct) =>
        RaylightXml.ParseElements(await GetAsync(
            $"/documents/{documentId}/reports/{Uri.EscapeDataString(report.Id)}/elements{(allInfo ? "?allInfo=true" : string.Empty)}", ct).ConfigureAwait(false), report.Name);

    /// <summary>
    /// Refreshes a document, answering each prompt or context with the value it was last answered with
    /// (REST guide 8.10.2). Runs the document's queries against its database. Nothing is saved.
    /// </summary>
    public async Task<RefreshResult> RefreshWithPreviousAnswersAsync(int documentId, CancellationToken ct)
    {
        var answers = new List<string>();
        string? body = null;
        for (var round = 0; round < 8; round++)
        {
            using var response = await _http.PutAsync($"{_raylightUrl}/documents/{documentId}/parameters?lovInfo=false",
                body is null ? null : XmlContent(body), ct).ConfigureAwait(false);
            await ThrowIfFailedAsync(response, $"PUT /documents/{documentId}/parameters", ct).ConfigureAwait(false);
            var asks = RaylightXml.ParseRefreshResponse(await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false));
            if (asks is null)
            {
                return new RefreshResult(true, "refreshed", string.Join("; ", answers));
            }

            var unanswerable = asks.Where(a => a.Previous.Count == 0 && !a.Optional).ToList();
            if (unanswerable.Count > 0 || asks.Count == 0)
            {
                return new RefreshResult(false,
                    "needs an answer with no previous value: " + string.Join(", ", unanswerable.Select(a => a.Type + " '" + a.Name + "'")),
                    string.Join("; ", answers));
            }

            answers.AddRange(asks.Select(a => $"{a.Name}={string.Join("|", a.Previous.Select(v => v.Text))}"));
            body = new XElement("parameters", asks.Where(a => a.Previous.Count > 0).Select(a => new XElement("parameter",
                new XElement("id", a.Id),
                new XElement("answer", new XElement("values", a.Previous.Select(v =>
                    new XElement("value", v.Id.Length > 0 ? new XAttribute("id", v.Id) : null, v.Text))))))).ToString();
        }

        return new RefreshResult(false, "still asking for parameters after 8 rounds", string.Join("; ", answers));
    }

    public async Task<int> GetFlowCountAsync(int documentId, string dataProviderId, CancellationToken ct) =>
        int.Parse((await GetAsync($"/documents/{documentId}/dataproviders/{Uri.EscapeDataString(dataProviderId)}/flows/count", ct, "text/plain").ConfigureAwait(false)).Trim());

    /// <summary>Raw rows of one data provider flow as semicolon-separated text (REST guide 8.6.9).</summary>
    public Task<string> GetFlowCsvAsync(int documentId, string dataProviderId, int flow, CancellationToken ct) =>
        GetAsync($"/documents/{documentId}/dataproviders/{Uri.EscapeDataString(dataProviderId)}/flows/{flow}", ct, "text/plain");

    /// <summary>Whole report rendered as HTML (REST guide 8.2.9.1, listing mode).</summary>
    public Task<string> ExportReportHtmlAsync(int documentId, string reportId, CancellationToken ct) =>
        GetAsync($"/documents/{documentId}/reports/{Uri.EscapeDataString(reportId)}", ct, "text/html");

    /// <summary>Whole report as displayed, one line per row, comma-separated and double-quoted (REST guide 8.2.9.1).</summary>
    public Task<string> ExportReportCsvAsync(int documentId, string reportId, CancellationToken ct) =>
        GetAsync($"/documents/{documentId}/reports/{Uri.EscapeDataString(reportId)}?textQualifier=%22&columnDelimiter=%2C", ct, "text/csv");

    /// <summary>Whole report as displayed, as plain text (REST guide 8.2.9.1). The fallback when CSV is refused.</summary>
    public Task<string> ExportReportTextAsync(int documentId, string reportId, CancellationToken ct) =>
        GetAsync($"/documents/{documentId}/reports/{Uri.EscapeDataString(reportId)}", ct, "text/plain");

    /// <summary>Whole report as a PDF (REST guide 8.2.9.1).</summary>
    public Task<byte[]> ExportReportPdfAsync(int documentId, string reportId, CancellationToken ct) =>
        GetBytesAsync($"/documents/{documentId}/reports/{Uri.EscapeDataString(reportId)}", ct, "application/pdf");

    /// <summary>One chart rendered as a PNG image (REST guide 8.4.12).</summary>
    public Task<byte[]> ExportElementImageAsync(int documentId, string reportId, string elementId, CancellationToken ct) =>
        GetBytesAsync($"/documents/{documentId}/reports/{Uri.EscapeDataString(reportId)}/elements/{Uri.EscapeDataString(elementId)}", ct, "image/png");

    /// <summary>
    /// Copies a document into a folder and returns the new document's ID (REST guide 8.1.6).
    /// This is the only call in this client that creates something on the server.
    /// </summary>
    public async Task<string> CopyDocumentAsync(int sourceDocumentId, string name, string folderId, CancellationToken ct)
    {
        var body = new XElement("document",
            name.Length > 0 ? new XElement("name", name) : null,
            new XElement("folderId", folderId));

        using var response = await _http.PostAsync(
            $"{_raylightUrl}/documents?sourceId={sourceDocumentId}", XmlContent(body.ToString()), ct).ConfigureAwait(false);
        var text = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode)
        {
            var detail = text.Length > 300 ? text[..300] : text;
            throw new HttpRequestException($"POST /documents?sourceId={sourceDocumentId} -> {(int)response.StatusCode}: {detail}", null, response.StatusCode);
        }

        var id = RaylightXml.ParseCreatedId(text);
        return id.Length > 0
            ? id
            : throw new InvalidOperationException($"Copy of {sourceDocumentId} succeeded but the response carried no new ID.");
    }

    /// <summary>
    /// Applies an explicit object mapping to the given data providers (REST guide 8.6.7.3).
    /// This modifies the open document on the server; nothing is persisted until <see cref="SaveAsync"/>.
    /// </summary>
    public async Task ApplyMappingsAsync(int documentId, string dataProviderIds, string targetDataSourceId, IEnumerable<ObjectMapping> mappings, CancellationToken ct)
    {
        var body = new XElement("mappings", new XElement("content", mappings.Select(m => new XElement("mapping",
            new XElement("source", new XElement("id", m.SourceId)),
            new XElement("target", new XElement("id", m.TargetId))))));

        var url = $"/documents/{documentId}/dataproviders/mappings" +
                  $"?originDataproviderIds={Uri.EscapeDataString(dataProviderIds)}&targetDatasourceId={Uri.EscapeDataString(targetDataSourceId)}";
        using var response = await _http.PostAsync(_raylightUrl + url, XmlContent(body.ToString()), ct).ConfigureAwait(false);
        await ThrowIfFailedAsync(response, "POST " + url, ct).ConfigureAwait(false);
    }

    /// <summary>Saves a modified document: PUT with no body (REST guide 8.1.10).</summary>
    public async Task SaveAsync(int documentId, CancellationToken ct)
    {
        using var response = await _http.PutAsync($"{_raylightUrl}/documents/{documentId}", null, ct).ConfigureAwait(false);
        await ThrowIfFailedAsync(response, $"PUT /documents/{documentId}", ct).ConfigureAwait(false);
    }

    /// <summary>Number of prompts and contexts on a document; null when the endpoint does not exist.</summary>
    public async Task<int?> GetParameterCountAsync(int documentId, CancellationToken ct)
    {
        var xml = await TryGetRawAsync($"/documents/{documentId}/parameters?lovInfo=false", ct).ConfigureAwait(false);
        return xml is null ? null : XDocument.Parse(xml).Descendants().Count(e => e.Name.LocalName == "parameter");
    }

    private static async Task ThrowIfFailedAsync(HttpResponseMessage response, string what, CancellationToken ct)
    {
        if (response.IsSuccessStatusCode)
        {
            return;
        }

        var text = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        var detail = text.Length > 300 ? text[..300] : text;
        throw new HttpRequestException($"{what} -> {(int)response.StatusCode}: {detail}", null, response.StatusCode);
    }

    /// <summary>Closes the document on the server so its memory is released (REST guide 8.1.x, state Unused).</summary>
    public async Task UnloadAsync(int documentId)
    {
        using var response = await _http.PutAsync(
            $"{_raylightUrl}/documents/{documentId}",
            XmlContent("<document><state>Unused</state></document>")).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
    }

    public void Dispose() => _http.Dispose();

    /// <summary>Raw GET of a Raylight resource; null when the server answers 404 (resource not on this version).</summary>
    public async Task<string?> TryGetRawAsync(string relativeUrl, CancellationToken ct)
    {
        try
        {
            return await GetAsync(relativeUrl, ct).ConfigureAwait(false);
        }
        catch (HttpRequestException ex) when (ex.StatusCode == System.Net.HttpStatusCode.NotFound)
        {
            return null;
        }
    }

    private async Task<string> GetAsync(string relativeUrl, CancellationToken ct, string? accept = null)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, _raylightUrl + relativeUrl);
        if (accept is not null)
        {
            request.Headers.Accept.ParseAdd(accept); // Overrides the default application/xml for this call.
        }

        using var response = await _http.SendAsync(request, ct).ConfigureAwait(false);
        var text = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode)
        {
            var detail = text.Length > 300 ? text[..300] : text;
            throw new HttpRequestException($"GET {relativeUrl} -> {(int)response.StatusCode}: {detail}", null, response.StatusCode);
        }

        return text;
    }

    private async Task<byte[]> GetBytesAsync(string relativeUrl, CancellationToken ct, string accept)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, _raylightUrl + relativeUrl);
        request.Headers.Accept.ParseAdd(accept);

        using var response = await _http.SendAsync(request, ct).ConfigureAwait(false);
        if (!response.IsSuccessStatusCode)
        {
            var text = await response.Content.ReadAsStringAsync(ct).ConfigureAwait(false);
            var detail = text.Length > 300 ? text[..300] : text;
            throw new HttpRequestException($"GET {relativeUrl} -> {(int)response.StatusCode}: {detail}", null, response.StatusCode);
        }

        return await response.Content.ReadAsByteArrayAsync(ct).ConfigureAwait(false);
    }

    private static StringContent XmlContent(string xml) => new(xml, Encoding.UTF8, "application/xml");
}
