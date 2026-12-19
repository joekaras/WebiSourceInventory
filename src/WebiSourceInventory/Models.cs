namespace WebiSourceInventory;

/// <summary>One row of GET /documents.</summary>
public sealed record DocumentRef(int Id, string Name, string FolderId);

/// <summary>One row of GET /documents/{id}/dataproviders.</summary>
public sealed record DataProviderRef(string Id, string Name, string DataSourceId, string DataSourceType);

/// <summary>One dictionary expression of GET /documents/{id}/dataproviders/{dpId}.</summary>
public sealed record DictionaryObject(string Id, string Name, string DataSourceObjectId, string DataType, string Qualification);

/// <summary>
/// One mapping of GET /documents/{id}/dataproviders/mappings.
/// Status is "Ok", "Ambiguous" or "Not found" (REST guide 6.6.1). A "Not found" object is removed
/// from the document if the mapping is later POSTed.
/// </summary>
public sealed record ObjectMapping(string Status, string SourceId, string TargetId);

/// <summary>One condition of an alerter rule (REST guide 8.1.17). ExpressionId is a dictionary ID such as DP0.DO93.</summary>
public sealed record AlerterCondition(string ExpressionId, string Operator, IReadOnlyList<string> Operands, string TargetExpressionId);

/// <summary>One rule of an alerter: either conditions or a formula, plus the rgb values its action applies.</summary>
public sealed record AlerterRule(IReadOnlyList<AlerterCondition> Conditions, string Formula, IReadOnlyList<string> Colours);

public sealed record AlerterDetail(string Id, string Name, IReadOnlyList<AlerterRule> Rules);

/// <summary>One custom palette attached to the document (REST guide 8.1.14.3).</summary>
public sealed record PaletteRef(string Id, string Name, int ColourCount);

/// <summary>A document variable with its formula (REST guide 8.1.15.3 and 8.1.15.4).</summary>
public sealed record VariableDetail(string Id, string Name, string DataType, string Qualification, string Definition);

public sealed record ReportRef(string Id, string Name);

/// <summary>One report element. Colours is filled only by a deep inspection: every rgb value in the element, in order.</summary>
public sealed record ElementRef(string ReportName, string Id, string Type, string Name, IReadOnlyList<string> Colours);

/// <summary>A prompt or context the server asked for during a refresh, with the values it was last answered with.</summary>
public sealed record ParameterAsk(string Id, string Name, string Type, bool Optional, IReadOnlyList<(string Id, string Text)> Previous);

/// <summary>Outcome of a refresh. Answers lists what each prompt/context was answered with, for a like-for-like check.</summary>
public sealed record RefreshResult(bool Refreshed, string Detail, string Answers);

/// <summary>
/// The SQL a data provider runs (REST guide 8.6.11). Shape is the tree of operators that combine the
/// statements, for example union(statement,statement). Custom is true when the SQL was edited by hand.
/// </summary>
public sealed record QueryPlanDetail(bool Custom, string Shape, IReadOnlyList<string> Statements);

/// <summary>A free-hand SQL provider: the connection it runs on and its statement (REST guide 8.6.2).</summary>
public sealed record FreeHandSqlDetail(string Provider, string ConnectionId, string Sql);

/// <summary>An XML payload compared as it is between the original and the clone, such as links or input controls.</summary>
public sealed record XmlBlob(string Area, string Item, string Xml);

/// <summary>One row of inspect_details.csv: a line found on one side only. Side is Original or Clone.</summary>
public sealed record DetailLine(string Area, string Item, string Side, string Line);

/// <summary>One row of inspect_findings.csv. Severity is High, Review or Info.</summary>
public sealed record Finding(string Severity, string Area, string Item, string Detail);

/// <summary>One row of colour_risks.csv. Risk is High, Review, Low, None, Info or Unknown.</summary>
public sealed record ColourRisk(
    string Kind, string Id, string Name, string ExpressionId, string ObjectName, string DataType,
    string Operator, string Operands, string Colours, string Risk, string Reason);

public sealed class DataProviderInventory
{
    public required DataProviderRef DataProvider { get; init; }

    /// <summary>True when this provider is a universe provider on one of the source data sources.</summary>
    public required bool InScope { get; init; }

    public IReadOnlyList<DictionaryObject> Dictionary { get; init; } = [];

    public IReadOnlyList<ObjectMapping> Mappings { get; init; } = [];
}

public sealed class DocumentInventory
{
    public required DocumentRef Document { get; init; }

    public List<DataProviderInventory> DataProviders { get; } = [];

    public List<AlerterDetail> Alerters { get; } = [];

    public List<PaletteRef> Palettes { get; } = [];

    /// <summary>True when the server answered 404 for the alerter list (the guide dates that endpoint 4.3).</summary>
    public bool AlertersUnavailable { get; set; }

    /// <summary>Set when any REST call for this document failed; the inventory is then incomplete.</summary>
    public string? Error { get; set; }

    public IEnumerable<ObjectMapping> AllMappings => DataProviders.SelectMany(dp => dp.Mappings);

    public int CountStatus(string status) =>
        AllMappings.Count(m => string.Equals(m.Status, status, StringComparison.OrdinalIgnoreCase));

    public int CountType(string dataSourceType) =>
        DataProviders.Count(dp => string.Equals(dp.DataProvider.DataSourceType, dataSourceType, StringComparison.OrdinalIgnoreCase));
}

public enum Readiness
{
    /// <summary>Stage 2 may POST the default mapping without a person looking at it.</summary>
    Auto,

    /// <summary>A person must review this document before any write stage touches it.</summary>
    Manual,

    /// <summary>Nothing in this document points at a source data source.</summary>
    OutOfScope,

    /// <summary>The inventory itself failed, so nothing can be concluded.</summary>
    Error,
}
