namespace WebiSourceInventory.Tests;

internal static class Build
{
    public const string Yellow = "#ffff00";

    public static DocumentInventory Doc(params DataProviderInventory[] providers)
    {
        var doc = new DocumentInventory { Document = new DocumentRef(1, "Doc", "7") };
        doc.DataProviders.AddRange(providers);
        return doc;
    }

    /// <summary>An in-scope UNX provider with a String object DO1 (City) and a Numeric object DO2 (Amount).</summary>
    public static DataProviderInventory Unx(string cityStatus = "Ok", string amountStatus = "Ok", string id = "DP0") => new()
    {
        DataProvider = new DataProviderRef(id, "Query 1", "6191", "unx"),
        InScope = true,
        Dictionary =
        [
            new DictionaryObject(id + ".DO1", "City", "DS0.DO12", "String", "Dimension"),
            new DictionaryObject(id + ".DO2", "Amount", "DS0.DO84", "Numeric", "Measure"),
        ],
        Mappings =
        [
            new ObjectMapping(cityStatus, "DS0.DO12", cityStatus == "Not found" ? "" : "DS1.DO12"),
            new ObjectMapping(amountStatus, "DS0.DO84", "DS1.DO84"),
        ],
    };

    public static DataProviderInventory Other(string type, string id = "DP9") => new()
    {
        DataProvider = new DataProviderRef(id, "Other", "77", type),
        InScope = false,
    };

    public static AlerterDetail Alerter(string expressionId, string operand, bool coloured = true, string name = "Hot") =>
        new("1", name, [new AlerterRule([new AlerterCondition(expressionId, "Equal", [operand], "")], "", coloured ? [Yellow] : [])]);
}

public sealed class ReadinessClassifierTests
{
    [Fact]
    public void All_ok_is_auto() =>
        Assert.Equal(Readiness.Auto, ReadinessClassifier.Classify(Build.Doc(Build.Unx())).Readiness);

    [Fact]
    public void Free_hand_sql_beside_a_clean_unx_provider_does_not_block_auto() =>
        Assert.Equal(Readiness.Auto, ReadinessClassifier.Classify(Build.Doc(Build.Unx(), Build.Other("fhsql"))).Readiness);

    [Theory]
    [InlineData("fhsql")]
    [InlineData("excel")]
    [InlineData("unv")]
    public void No_in_scope_provider_is_out_of_scope(string type) =>
        Assert.Equal(Readiness.OutOfScope, ReadinessClassifier.Classify(Build.Doc(Build.Other(type))).Readiness);

    [Theory]
    [InlineData("Not found")]
    [InlineData("Ambiguous")]
    [InlineData("SomethingNew")]
    public void Any_mapping_that_is_not_ok_is_manual(string status) =>
        Assert.Equal(Readiness.Manual, ReadinessClassifier.Classify(Build.Doc(Build.Unx(cityStatus: status))).Readiness);

    [Fact]
    public void Not_found_is_reported_ahead_of_ambiguous()
    {
        var (readiness, reason) = ReadinessClassifier.Classify(Build.Doc(Build.Unx(cityStatus: "Not found", amountStatus: "Ambiguous")));

        Assert.Equal(Readiness.Manual, readiness);
        Assert.Contains("removed", reason);
    }

    [Fact]
    public void In_scope_provider_without_mappings_is_manual()
    {
        var empty = new DataProviderInventory { DataProvider = new DataProviderRef("DP0", "Q", "6191", "unx"), InScope = true };

        Assert.Equal(Readiness.Manual, ReadinessClassifier.Classify(Build.Doc(empty)).Readiness);
    }

    [Fact]
    public void High_colour_risk_blocks_auto()
    {
        var doc = Build.Doc(Build.Unx());
        doc.Alerters.Add(Build.Alerter("DP0.DO1", "A  "));

        var (readiness, reason) = ReadinessClassifier.Classify(doc);

        Assert.Equal(Readiness.Manual, readiness);
        Assert.Contains("colour", reason);
    }

    [Fact]
    public void Review_colour_risk_and_uninspected_alerters_do_not_block_auto()
    {
        var doc = Build.Doc(Build.Unx());
        doc.Alerters.Add(Build.Alerter("DP0.DO1", "A"));
        doc.AlertersUnavailable = true;

        Assert.Equal(Readiness.Auto, ReadinessClassifier.Classify(doc).Readiness);
    }
}

public sealed class ColourRiskReportTests
{
    private static ColourRisk Single(DocumentInventory doc) => Assert.Single(ColourRiskReport.Evaluate(doc));

    private static DocumentInventory With(AlerterDetail alerter, DataProviderInventory? provider = null)
    {
        var doc = Build.Doc(provider ?? Build.Unx(), Build.Other("fhsql"));
        doc.Alerters.Add(alerter);
        return doc;
    }

    [Fact]
    public void Padded_operand_is_high_and_keeps_the_object_details()
    {
        var risk = Single(With(Build.Alerter("DP0.DO1", "A  ")));

        Assert.Equal(("High", "City", "String", "[A  ]", Build.Yellow), (risk.Risk, risk.ObjectName, risk.DataType, risk.Operands, risk.Colours));
    }

    [Fact]
    public void Plain_string_comparison_is_review() =>
        Assert.Equal("Review", Single(With(Build.Alerter("DP0.DO1", "A"))).Risk);

    [Fact]
    public void Numeric_comparison_is_low() =>
        Assert.Equal("Low", Single(With(Build.Alerter("DP0.DO2", "2000000"))).Risk);

    [Fact]
    public void Rule_without_colour_is_none_even_with_a_padded_operand() =>
        Assert.Equal("None", Single(With(Build.Alerter("DP0.DO1", "A  ", coloured: false))).Risk);

    [Theory]
    [InlineData("Ambiguous")]
    [InlineData("Not found")]
    public void Object_with_a_bad_mapping_is_high(string status) =>
        Assert.Equal("High", Single(With(Build.Alerter("DP0.DO2", "5"), Build.Unx(amountStatus: status))).Risk);

    [Fact]
    public void Object_on_a_provider_that_is_not_moved_is_none() =>
        Assert.Equal("None", Single(With(Build.Alerter("DP9.DO1", "A  "))).Risk);

    [Fact]
    public void Condition_on_a_variable_is_review() =>
        Assert.Equal("Review", Single(With(Build.Alerter("L3", "X"))).Risk);

    [Theory]
    [InlineData("=[City]=\"NY \"", "High")]
    [InlineData("=If([City] InList(\"NY \";\"LA\");1;0)", "High")]
    [InlineData("=[City]=\"NY\"", "Review")]
    [InlineData("=\"A\" + \"B\"", "Review")]            // the gap between two literals is not a literal
    [InlineData("=[City]+\" - \"+[State]", "Review")]    // concatenated text
    [InlineData("=\"Created by \"", "Review")]          // the leading = is not a comparison
    public void Formula_rule_is_rated_by_its_literals(string formula, string expected)
    {
        var doc = With(new AlerterDetail("1", "F", [new AlerterRule([], formula, [Build.Yellow])]));

        var risk = Single(doc);

        Assert.Equal(("AlerterFormula", expected), (risk.Kind, risk.Risk));
    }

    [Fact]
    public void Missing_alerter_endpoint_is_unknown_and_palettes_are_info()
    {
        var doc = Build.Doc(Build.Unx());
        doc.AlertersUnavailable = true;
        doc.Palettes.Add(new PaletteRef("p1", "custom", 2));

        var risks = ColourRiskReport.Evaluate(doc);

        Assert.Equal(["Unknown", "Info"], risks.Select(r => r.Risk));
    }
}

public sealed class ClonePolicyTests
{
    [Theory]
    [InlineData("Auto", true)]
    [InlineData("Manual", true)]
    [InlineData("OutOfScope", false)]
    [InlineData("Error", false)]
    [InlineData("", false)]
    public void Only_auto_and_manual_are_cloned(string readiness, bool expected) =>
        Assert.Equal(expected, ClonePolicy.ShouldClone(new Dictionary<string, string> { ["Readiness"] = readiness }));

    [Fact]
    public void A_row_without_a_readiness_column_is_not_cloned() =>
        Assert.False(ClonePolicy.ShouldClone(new Dictionary<string, string>()));
}

public sealed class SnapshotComparerTests
{
    private static readonly IReadOnlySet<string> NoCharObjects = new HashSet<string>();

    /// <summary>A document with one provider, one variable, one alerter on City, one palette and two elements.</summary>
    private static DocumentSnapshot Snapshot(string dp = "DP0", string cityType = "String", string formula = "=[City]+\"x\"",
        string? alerterExpression = null, string colour14 = "#ff00ff", bool secondElement = true)
    {
        var snapshot = new DocumentSnapshot { DocumentId = 1 };
        snapshot.Objects.Add(("Query 1", new DictionaryObject(dp + ".DO1", "City", "DS0.DO12", cityType, "Dimension")));
        snapshot.Objects.Add(("Query 1", new DictionaryObject(dp + ".DO2", "Status", "DS0.DO13", "String", "Dimension")));
        snapshot.Variables.Add(new VariableDetail("L1", "V1", "String", "Dimension", formula));
        snapshot.Alerters.Add(Build.Alerter(alerterExpression ?? dp + ".DO1", "NY"));
        snapshot.Palettes.Add(new PaletteRef("p", "P1", 1));
        snapshot.Reports.Add(new ReportRef("1", "Tab A"));
        snapshot.Elements.Add(new ElementRef("Tab A", "14", "Cell", "B", [colour14, "#000000"]));
        if (secondElement)
        {
            snapshot.Elements.Add(new ElementRef("Tab A", "16", "Cell", "B", ["#00ff00"]));
        }

        return snapshot;
    }

    [Fact]
    public void Renumbered_provider_ids_alone_are_clean() =>
        Assert.Empty(SnapshotComparer.Compare(Snapshot(), Snapshot(dp: "DP2"), deep: true, NoCharObjects));

    [Fact]
    public void Changed_object_type_is_high()
    {
        var finding = Assert.Single(SnapshotComparer.Compare(Snapshot(), Snapshot(cityType: "Numeric"), deep: false, NoCharObjects));

        Assert.Equal(("High", "Object", "[Query 1].[City]"), (finding.Severity, finding.Area, finding.Item));
    }

    [Fact]
    public void Dropped_object_is_high()
    {
        var clone = Snapshot();
        clone.Objects.RemoveAt(1);

        var finding = Assert.Single(SnapshotComparer.Compare(Snapshot(), clone, deep: false, NoCharObjects));

        Assert.Equal(("High", "Object", "[Query 1].[Status]"), (finding.Severity, finding.Area, finding.Item));
    }

    [Fact]
    public void Changed_formula_is_high()
    {
        var finding = Assert.Single(SnapshotComparer.Compare(Snapshot(), Snapshot(formula: "=[Town]+\"x\""), deep: false, NoCharObjects));

        Assert.Equal(("High", "Variable"), (finding.Severity, finding.Area));
    }

    [Fact]
    public void Alerter_left_on_an_old_id_is_reported_as_unbound()
    {
        var findings = SnapshotComparer.Compare(Snapshot(), Snapshot(dp: "DP2", alerterExpression: "DP0.DO1"), deep: false, NoCharObjects);

        Assert.All(findings, f => Assert.Equal(("High", "Alerter"), (f.Severity, f.Area)));
        Assert.Contains(findings, f => f.Detail.Contains("no longer bound"));
    }

    [Fact]
    public void Static_colour_change_is_only_seen_by_a_deep_comparison()
    {
        var clone = Snapshot(colour14: "#ffffff");

        Assert.Empty(SnapshotComparer.Compare(Snapshot(), clone, deep: false, NoCharObjects));
        var finding = Assert.Single(SnapshotComparer.Compare(Snapshot(), clone, deep: true, NoCharObjects));
        Assert.Equal(("High", "Colour"), (finding.Severity, finding.Area));
    }

    [Fact]
    public void Missing_element_is_high()
    {
        var finding = Assert.Single(SnapshotComparer.Compare(Snapshot(), Snapshot(secondElement: false), deep: false, NoCharObjects));

        Assert.Equal(("High", "Element"), (finding.Severity, finding.Area));
    }

    [Fact]
    public void Padded_literal_and_char_objects_are_review_only()
    {
        const string formula = "=If([Status]=\"A  \";1;0)";
        var charObjects = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { "status", "City" };

        var findings = SnapshotComparer.Compare(Snapshot(formula: formula), Snapshot(formula: formula), deep: false, charObjects);

        Assert.All(findings, f => Assert.Equal("Review", f.Severity));
        Assert.Contains(findings, f => f.Area == "Variable" && f.Detail.Contains("trailing spaces") && f.Detail.Contains("\"A  \""));
        Assert.Contains(findings, f => f.Area == "Variable" && f.Detail.Contains("former CHAR"));
        Assert.Contains(findings, f => f.Area == "Alerter" && f.Detail.Contains("City"));
    }

    [Fact]
    public void Text_with_spaces_that_is_not_compared_is_not_flagged()
    {
        const string formula = "=\"Total: \" + [City] + \" \" + Fill(\" \";30)";

        Assert.Empty(SnapshotComparer.Compare(Snapshot(formula: formula), Snapshot(formula: formula), deep: false, NoCharObjects));
    }

    [Fact]
    public void Alerter_the_original_could_not_resolve_either_is_not_reported_as_unbound()
    {
        // The condition points at an object neither snapshot knows, e.g. a provider whose dictionary was not read.
        var original = Snapshot(alerterExpression: "DP9.DO1");
        var clone = Snapshot(alerterExpression: "DP9.DO1");

        Assert.Empty(SnapshotComparer.Compare(original, clone, deep: false, NoCharObjects));
    }

    [Fact]
    public void Alerter_on_a_non_unx_provider_object_resolves_and_is_clean()
    {
        var original = Snapshot(alerterExpression: "DP9.DO1");
        var clone = Snapshot(dp: "DP2", alerterExpression: "DP9.DO1");
        var excel = ("Sheet 1", new DictionaryObject("DP9.DO1", "Region", "", "String", "Dimension"));
        original.Objects.Add(excel);
        clone.Objects.Add(excel);

        Assert.Empty(SnapshotComparer.Compare(original, clone, deep: false, NoCharObjects));
    }

    [Fact]
    public void Uninspected_alerters_are_info_and_hide_no_other_finding()
    {
        var clone = Snapshot(cityType: "Numeric");
        clone.AlertersUnavailable = true;

        var findings = SnapshotComparer.Compare(Snapshot(), clone, deep: false, NoCharObjects);

        Assert.Equal(["High", "Info"], findings.Select(f => f.Severity).Order());
    }
}
