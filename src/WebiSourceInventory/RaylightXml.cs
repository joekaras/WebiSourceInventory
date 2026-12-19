using System.Xml.Linq;

namespace WebiSourceInventory;

/// <summary>
/// Pure parsers for the Raylight XML payloads. Elements are matched by local name so that a
/// namespace on the root (which varies by endpoint) does not matter.
/// Shapes are taken from sbo43sp2_webi_restws_dg_en.pdf: 8.1.2, 8.6.1, 8.6.2, 6.6.1.
/// </summary>
public static class RaylightXml
{
    public static string? ParseLogonToken(string xml) =>
        XDocument.Parse(xml).Descendants()
            .FirstOrDefault(e => e.Name.LocalName == "attr" && (string?)e.Attribute("name") == "LogonToken")
            ?.Value.Trim();

    public static List<DocumentRef> ParseDocuments(string xml) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "document")
            .Select(e => new DocumentRef(int.Parse(Child(e, "id")), Child(e, "name"), Child(e, "folderId")))
            .ToList();

    public static List<DataProviderRef> ParseDataProviders(string xml) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "dataprovider")
            .Select(e => new DataProviderRef(Child(e, "id"), Child(e, "name"), Child(e, "dataSourceId"), Child(e, "dataSourceType")))
            .ToList();

    public static List<DictionaryObject> ParseDictionary(string xml) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "expression")
            .Select(e => new DictionaryObject(
                Child(e, "id"),
                Child(e, "name"),
                Child(e, "dataSourceObjectId"),
                (string?)e.Attribute("dataType") ?? string.Empty,
                (string?)e.Attribute("qualification") ?? string.Empty))
            .ToList();

    public static List<ObjectMapping> ParseMappings(string xml) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "mapping")
            .Select(e => new ObjectMapping(
                (string?)e.Attribute("status") ?? string.Empty,
                GrandChild(e, "source", "id"),
                GrandChild(e, "target", "id")))
            .ToList();

    /// <summary>The ID in a &lt;success&gt;&lt;id&gt; creation response; empty when absent.</summary>
    public static string ParseCreatedId(string xml)
    {
        var root = XDocument.Parse(xml).Root;
        return root is not null && root.Name.LocalName == "success" ? Child(root, "id") : string.Empty;
    }

    public static List<string> ParseAlerterIds(string xml) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "alerter")
            .Select(e => Child(e, "id"))
            .Where(id => id.Length > 0)
            .ToList();

    public static AlerterDetail ParseAlerter(string xml)
    {
        var root = XDocument.Parse(xml).Root!;
        var rules = root.Elements().Where(e => e.Name.LocalName == "rule").Select(rule =>
        {
            var conditions = rule.Descendants().Where(e => e.Name.LocalName == "condition").Select(c => new AlerterCondition(
                (string?)c.Attribute("expressionId") ?? string.Empty,
                (string?)c.Attribute("operator") ?? string.Empty,
                // Operand text is kept untrimmed: leading/trailing spaces are the thing being looked for.
                c.Elements().Where(e => e.Name.LocalName == "operand").Select(e => e.Value).ToList(),
                (string?)c.Elements().FirstOrDefault(e => e.Name.LocalName == "target")?.Attribute("expressionId") ?? string.Empty)).ToList();

            var style = rule.Descendants().FirstOrDefault(e => e.Name.LocalName == "style");
            var colours = style is null
                ? []
                : style.DescendantsAndSelf().Select(e => (string?)e.Attribute("rgb")).OfType<string>().Distinct().ToList();

            var formula = rule.Elements().FirstOrDefault(e => e.Name.LocalName == "expression")?.Value ?? string.Empty;
            return new AlerterRule(conditions, formula, colours);
        }).ToList();

        return new AlerterDetail(Child(root, "id"), Child(root, "name"), rules);
    }

    /// <summary>
    /// A PUT .../parameters response: either &lt;success&gt; (refreshed) or the parameters still to be answered
    /// (REST guide 8.10.2). Returns null when refreshed.
    /// </summary>
    public static List<ParameterAsk>? ParseRefreshResponse(string xml)
    {
        var root = XDocument.Parse(xml).Root!;
        if (root.Name.LocalName == "success")
        {
            return null;
        }

        return root.Descendants().Where(e => e.Name.LocalName == "parameter").Select(p =>
        {
            var previous = p.Descendants().FirstOrDefault(e => e.Name.LocalName == "previous");
            var values = previous is null
                ? []
                : previous.Elements().Where(e => e.Name.LocalName == "value")
                    .Select(v => ((string?)v.Attribute("id") ?? string.Empty, v.Value)).ToList();
            return new ParameterAsk(Child(p, "id"), Child(p, "name"), (string?)p.Attribute("type") ?? string.Empty,
                (string?)p.Attribute("optional") == "true", values);
        }).ToList();
    }

    public static List<string> ParseVariableIds(string xml) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "variable")
            .Select(e => Child(e, "id"))
            .Where(id => id.Length > 0)
            .ToList();

    public static VariableDetail ParseVariable(string xml)
    {
        var root = XDocument.Parse(xml).Root!;
        return new VariableDetail(Child(root, "id"), Child(root, "name"),
            (string?)root.Attribute("dataType") ?? string.Empty, (string?)root.Attribute("qualification") ?? string.Empty,
            root.Elements().FirstOrDefault(e => e.Name.LocalName == "definition")?.Value ?? string.Empty);
    }

    public static List<ReportRef> ParseReports(string xml) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "report")
            .Select(e => new ReportRef(Child(e, "id"), Child(e, "name")))
            .ToList();

    /// <summary>
    /// The elements of a report. Colours is every rgb value inside the element, in document order.
    /// The plain list carries none; a list requested with allInfo=true carries each element's style
    /// (REST guide 8.4.2, "Using allInfo=true").
    /// </summary>
    public static List<ElementRef> ParseElements(string xml, string reportName) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "element")
            .Select(e => new ElementRef(reportName, Child(e, "id"), (string?)e.Attribute("type") ?? string.Empty, Child(e, "name"),
                e.Descendants().Select(d => (string?)d.Attribute("rgb")).OfType<string>().ToList()))
            .ToList();

    public static List<PaletteRef> ParsePalettes(string xml) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == "palette")
            .Select(e => new PaletteRef(Child(e, "id"), Child(e, "name"), e.Descendants().Count(c => c.Name.LocalName == "color")))
            .ToList();

    /// <summary>The SQL of a data provider (REST guide 8.6.11): the statements in order, and how they are combined.</summary>
    public static QueryPlanDetail ParseQueryPlan(string xml)
    {
        var root = XDocument.Parse(xml).Root!;
        var statements = root.Descendants().Where(e => e.Name.LocalName == "statement").Select(e => e.Value.Trim()).ToList();
        return new QueryPlanDetail((string?)root.Attribute("custom") == "true", string.Join(",", root.Elements().Select(Shape)), statements);

        static string Shape(XElement e) => e.HasElements
            ? e.Name.LocalName + "(" + string.Join(",", e.Elements().Select(Shape)) + ")"
            : e.Name.LocalName;
    }

    /// <summary>A &lt;property key="..."&gt; value of a data provider, such as the "sql" of a free-hand SQL provider; empty when absent.</summary>
    public static string ParseProperty(string xml, string key) =>
        XDocument.Parse(xml).Descendants()
            .FirstOrDefault(e => e.Name.LocalName == "property" && (string?)e.Attribute("key") == key)?.Value ?? string.Empty;

    /// <summary>The &lt;id&gt; of every element with the given name, for example every "link" of a links list.</summary>
    public static List<string> ParseIds(string xml, string elementName) =>
        XDocument.Parse(xml).Descendants()
            .Where(e => e.Name.LocalName == elementName)
            .Select(e => Child(e, "id"))
            .Where(id => id.Length > 0)
            .ToList();

    private static string Child(XElement parent, string localName) =>
        parent.Elements().FirstOrDefault(e => e.Name.LocalName == localName)?.Value.Trim() ?? string.Empty;

    private static string GrandChild(XElement parent, string childName, string grandChildName)
    {
        var child = parent.Elements().FirstOrDefault(e => e.Name.LocalName == childName);
        return child is null ? string.Empty : Child(child, grandChildName);
    }
}
