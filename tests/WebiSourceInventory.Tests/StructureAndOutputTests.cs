using System.IO.Compression;
using System.Text;

namespace WebiSourceInventory.Tests;

public sealed class OracleSqlScannerTests
{
    private static List<string> Unsupported(string sql) => OracleSqlScanner.Scan(sql).Where(h => h.Unsupported).Select(h => h.Token).ToList();

    private static List<string> Checks(string sql) => OracleSqlScanner.Scan(sql).Where(h => !h.Unsupported).Select(h => h.Token).ToList();

    [Fact]
    public void Rownum_and_bare_sysdate_are_not_accepted_by_snowflake() =>
        Assert.Equal(["ROWNUM", "SYSDATE"], Unsupported("select * from t where rownum < 10 and d > sysdate - 7"));

    [Fact]
    public void Sysdate_with_parentheses_is_accepted() =>
        Assert.Empty(Unsupported("SELECT SYSDATE() FROM T"));

    [Fact]
    public void Text_inside_literals_and_comments_is_ignored() =>
        Assert.Empty(OracleSqlScanner.Scan("SELECT 'ROWNUM || it''s' AS A /* sysdate */ FROM T -- rowid\nWHERE X = 1"));

    [Fact]
    public void A_webi_prompt_is_not_a_database_link()
    {
        Assert.Empty(Unsupported("SELECT A FROM T WHERE Y = @Prompt('Year','A',,mono,free) AND Z = @Variable('BOUSER')"));
        Assert.Equal(["@dblink"], Unsupported("SELECT A FROM ORDERS@PROD"));
    }

    [Fact]
    public void Concatenation_and_empty_strings_run_but_need_a_check() =>
        Assert.Equal(["||", "''"], Checks("SELECT A || B FROM T WHERE C <> ''"));

    [Fact]
    public void Outer_join_marker_connect_by_and_format_functions_need_a_check() =>
        Assert.Equal(["(+)", "CONNECT BY", "TO_CHAR/TO_DATE/TO_NUMBER/TO_TIMESTAMP"],
            Checks("SELECT TO_CHAR(D, 'YYYY') FROM A, B WHERE A.ID = B.ID (+) CONNECT BY PRIOR A.ID = A.PARENT"));

    [Fact]
    public void Functions_snowflake_also_has_are_not_flagged() =>
        Assert.Empty(OracleSqlScanner.Scan("SELECT NVL(A, 0), DECODE(B, 1, 'x', 'y') FROM DUAL MINUS SELECT 1, 'z' FROM DUAL"));

    [Fact]
    public void Oracle_packages_and_session_functions_are_not_accepted() =>
        Assert.Equal(["DBMS_/UTL_ package", "SYS_CONTEXT/USERENV"], Unsupported("SELECT DBMS_RANDOM.VALUE, SYS_CONTEXT('USERENV', 'OS_USER') FROM T"));
}

public sealed class XmlFlattenerTests
{
    private static List<string> Lines(string xml, FlattenOptions? options = null) => XmlFlattener.Flatten(xml, options).Select(l => l.Line).ToList();

    [Fact]
    public void Namespaces_indentation_and_attribute_order_do_not_matter()
    {
        const string a = """<r xmlns="urn:x"><cell b="2" a="1">v</cell></r>""";
        const string b = "<r>\n   <cell a=\"1\" b=\"2\">v</cell>\n</r>";

        Assert.Equal(Lines(a), Lines(b));
        Assert.Equal(["r", "r/cell @a=1 @b=2 = v"], Lines(a));
    }

    [Fact]
    public void The_key_attribute_goes_into_the_path_of_the_element_and_its_children()
    {
        var lines = Lines("""<REPORT rId="12"><VTABLE bId="21" x="100"><CONTENT>=[Year]</CONTENT></VTABLE></REPORT>""",
            new FlattenOptions { KeyAttributes = ["bId", "rId"] });

        Assert.Equal(["REPORT[12]", "REPORT[12]/VTABLE[21] @x=100", "REPORT[12]/VTABLE[21]/CONTENT = =[Year]"], lines);
    }

    [Fact]
    public void Trailing_spaces_in_a_value_are_kept() =>
        Assert.Equal(["f", "f/value = NY  "], Lines("<f>\n  <value>NY  </value>\n</f>"));

    [Fact]
    public void Ignored_attributes_and_elements_are_left_out()
    {
        var lines = Lines("""<q identifier="x9" name="Query"><id>7</id><obj dataSourceId="DS0" name="Year"/></q>""",
            new FlattenOptions { IgnoreAttribute = n => n is "identifier" or "dataSourceId", IgnoreElement = n => n == "id" });

        Assert.Equal(["q @name=Query", "q/obj @name=Year"], lines);
    }

    [Fact]
    public void Values_and_attributes_go_through_the_mapping() =>
        Assert.Equal(["a @ref=X = X"], Lines("""<a ref="DP0.DO1">DP0.DO1</a>""", new FlattenOptions { MapValue = _ => "X" }));

    [Fact]
    public void The_element_name_is_reported_with_each_line() =>
        Assert.Equal(["TR", "CONTENT"], XmlFlattener.Flatten("<TR><CONTENT>=1</CONTENT></TR>").Select(l => l.Element));
}

public sealed class LineDiffTests
{
    [Fact]
    public void An_inserted_line_is_the_only_difference()
    {
        var diff = LineDiff.Compare(["a", "b", "c"], ["a", "x", "b", "c"]);

        Assert.Empty(diff.OnlyInOriginal);
        Assert.Equal(["x"], diff.OnlyInClone);
        Assert.False(diff.OrderDiffers);
    }

    [Fact]
    public void Repeated_lines_are_counted()
    {
        var diff = LineDiff.Compare(["a", "a", "b"], ["a", "b", "b"]);

        Assert.Equal(["a"], diff.OnlyInOriginal);
        Assert.Equal(["b"], diff.OnlyInClone);
    }

    [Fact]
    public void The_same_lines_in_another_order_are_an_order_difference()
    {
        var diff = LineDiff.Compare(["a", "b"], ["b", "a"]);

        Assert.True(diff.OrderDiffers);
        Assert.False(diff.Same);
        Assert.True(LineDiff.Compare(["a", "b"], ["a", "b"]).Same);
    }
}

public sealed class QueryPlanParsingTests
{
    [Fact]
    public void ParseQueryPlan_reads_statements_their_combination_and_the_custom_flag()
    {
        var plan = RaylightXml.ParseQueryPlan("""
            <queryplan custom="true" editable="true">
                <union>
                    <fullOuterJoin>
                        <statement index="1">SELECT A FROM T</statement>
                        <statement index="2">SELECT B FROM U</statement>
                    </fullOuterJoin>
                    <statement index="3"> SELECT C FROM V </statement>
                </union>
            </queryplan>
            """);

        Assert.True(plan.Custom);
        Assert.Equal("union(fullOuterJoin(statement,statement),statement)", plan.Shape);
        Assert.Equal(["SELECT A FROM T", "SELECT B FROM U", "SELECT C FROM V"], plan.Statements);
    }

    [Fact]
    public void ParseProperty_reads_free_hand_sql_and_is_empty_when_absent()
    {
        const string xml = """<dataprovider><id>DP5</id><properties><property key="sql">SELECT * from country</property><property key="maxRows">-1</property></properties></dataprovider>""";

        Assert.Equal("SELECT * from country", RaylightXml.ParseProperty(xml, "sql"));
        Assert.Equal(string.Empty, RaylightXml.ParseProperty("<dataprovider><id>DP0</id></dataprovider>", "sql"));
    }

    [Fact]
    public void ParseIds_reads_the_id_of_each_named_element() =>
        Assert.Equal(["LB", "L8"], RaylightXml.ParseIds("<links><link><id>LB</id><name>Category</name></link><link><id>L8</id><name>City</name></link></links>", "link"));
}

public sealed class StructureComparerTests
{
    private const string Layout = """<REPORT rId="1"><VTABLE bId="21" x="100"><TDCELL bId="213"><CONTENT>=[City]</CONTENT></TDCELL></VTABLE></REPORT>""";

    /// <summary>A document with one universe provider, a report layout, a query definition and an input control bound to City.</summary>
    private static DocumentSnapshot Snapshot(string dp = "DP0", string dataSource = "100", string layout = Layout,
        string sql = "SELECT CITY FROM T", bool custom = false, string resultObjects = "<resultObjects identifier=\"DS0.DO1\" name=\"City\"/>")
    {
        var snapshot = new DocumentSnapshot { DocumentId = 1 };
        snapshot.DataProviders.Add(new DataProviderRef(dp, "Query 1", dataSource, "unx"));
        snapshot.Objects.Add(("Query 1", new DictionaryObject(dp + ".DO1", "City", "DS0.DO1", "String", "Dimension")));
        snapshot.QueryPlans["Query 1"] = new QueryPlanDetail(custom, "statement", [sql]);
        snapshot.QuerySpecs["Query 1"] = $"<QuerySpec dataProviderId=\"{dp}\"><bOQuery name=\"Query\" identifier=\"_{dp}\">{resultObjects}</bOQuery></QuerySpec>";
        snapshot.ReportSpecs["Tab A"] = layout;
        snapshot.Blobs.Add(new XmlBlob("InputControl", "document", $"<inputcontrols><inputcontrol><id>D.IF0</id><assignedDataObject refId=\"{dp}.DO1\"/></inputcontrol></inputcontrols>"));
        return snapshot;
    }

    private static List<Finding> Findings(DocumentSnapshot original, DocumentSnapshot clone) => StructureComparer.Compare(original, clone).Findings;

    [Fact]
    public void A_repointed_clone_with_renumbered_ids_and_new_sql_is_clean() =>
        Assert.Empty(Findings(Snapshot(), Snapshot(dp: "DP2", dataSource: "200", sql: "SELECT CITY FROM SF.T",
            resultObjects: "<resultObjects identifier=\"DS9.DO77\" name=\"City\"/>")));

    [Fact]
    public void A_changed_cell_formula_is_high_and_listed_line_by_line()
    {
        var (findings, details) = StructureComparer.Compare(Snapshot(), Snapshot(layout: Layout.Replace("=[City]", "=[Town]")));

        var finding = Assert.Single(findings);
        Assert.Equal(("High", "Formula", "Tab A"), (finding.Severity, finding.Area, finding.Item));
        Assert.Contains("=[Town]", finding.Detail);
        Assert.Equal(["Original", "Clone"], details.Select(d => d.Side));
        Assert.All(details, d => Assert.Equal("Formula", d.Area));
    }

    [Fact]
    public void A_moved_block_is_a_layout_difference_not_a_formula_one()
    {
        var finding = Assert.Single(Findings(Snapshot(), Snapshot(layout: Layout.Replace("x=\"100\"", "x=\"250\""))));

        Assert.Equal(("High", "Layout"), (finding.Severity, finding.Area));
    }

    [Fact]
    public void A_dropped_result_object_is_a_query_review()
    {
        var finding = Assert.Single(Findings(
            Snapshot(resultObjects: "<resultObjects identifier=\"a\" name=\"City\"/><resultObjects identifier=\"b\" name=\"State\"/>"), Snapshot()));

        Assert.Equal(("Review", "Query", "Query 1"), (finding.Severity, finding.Area, finding.Item));
        Assert.Contains("State", finding.Detail);
    }

    [Fact]
    public void An_input_control_bound_to_another_object_is_high()
    {
        var clone = Snapshot();
        clone.Objects.Add(("Query 1", new DictionaryObject("DP0.DO2", "State", "DS0.DO2", "String", "Dimension")));
        clone.Blobs[0] = clone.Blobs[0] with { Xml = clone.Blobs[0].Xml.Replace("DP0.DO1", "DP0.DO2") };

        var finding = Assert.Single(Findings(Snapshot(), clone));
        Assert.Equal(("High", "InputControl"), (finding.Severity, finding.Area));
        Assert.Contains("[Query 1].[State]", finding.Detail);
    }

    [Fact]
    public void Oracle_syntax_in_sql_that_now_runs_elsewhere_is_high()
    {
        var finding = Assert.Single(Findings(Snapshot(), Snapshot(dataSource: "200", sql: "SELECT CITY FROM T WHERE ROWNUM < 5")));

        Assert.Equal(("High", "Sql", "Query 1"), (finding.Severity, finding.Area, finding.Item));
        Assert.Contains("ROWNUM", finding.Detail);
    }

    [Fact]
    public void Oracle_syntax_in_a_provider_that_was_not_repointed_is_left_alone() =>
        Assert.Empty(Findings(Snapshot(sql: "SELECT CITY FROM T WHERE ROWNUM < 5"), Snapshot(sql: "SELECT CITY FROM T WHERE ROWNUM < 5")));

    [Fact]
    public void A_different_number_of_statements_is_a_review()
    {
        var clone = Snapshot(dataSource: "200");
        clone.QueryPlans["Query 1"] = new QueryPlanDetail(false, "union(statement,statement)", ["SELECT 1", "SELECT 2"]);

        var finding = Assert.Single(Findings(Snapshot(), clone));
        Assert.Equal(("Review", "Sql"), (finding.Severity, finding.Area));
    }

    [Fact]
    public void Custom_sql_on_a_repointed_provider_is_flagged_for_reading()
    {
        var finding = Assert.Single(Findings(Snapshot(custom: true), Snapshot(dataSource: "200", custom: true, sql: "SELECT A || B FROM T")));

        Assert.Equal(("Review", "Sql"), (finding.Severity, finding.Area));
        Assert.Contains("||", finding.Detail);
    }

    [Fact]
    public void Free_hand_sql_left_on_the_original_connection_is_a_review_with_a_rewrite_list()
    {
        var original = Snapshot();
        var clone = Snapshot();
        original.FreeHandSql.Add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT A FROM T WHERE ROWNUM < 5"));
        clone.FreeHandSql.Add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT A FROM T WHERE ROWNUM < 5"));

        var finding = Assert.Single(Findings(original, clone));
        Assert.Equal(("Review", "FreeHandSql", "FHSQL 1"), (finding.Severity, finding.Area, finding.Item));
        Assert.Contains("not migrated", finding.Detail);
        Assert.Contains("ROWNUM", finding.Detail);
    }

    [Fact]
    public void Free_hand_sql_moved_with_oracle_syntax_is_high()
    {
        var original = Snapshot();
        var clone = Snapshot();
        original.FreeHandSql.Add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT A FROM T WHERE ROWNUM < 5"));
        clone.FreeHandSql.Add(new FreeHandSqlDetail("FHSQL 1", "7000", "SELECT A FROM T WHERE ROWNUM < 5"));

        var finding = Assert.Single(Findings(original, clone));
        Assert.Equal(("High", "FreeHandSql"), (finding.Severity, finding.Area));
    }

    [Fact]
    public void Free_hand_sql_moved_and_rewritten_is_clean()
    {
        var original = Snapshot();
        var clone = Snapshot();
        original.FreeHandSql.Add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT A FROM T WHERE ROWNUM < 5"));
        clone.FreeHandSql.Add(new FreeHandSqlDetail("FHSQL 1", "7000", "SELECT A FROM T LIMIT 4"));

        Assert.Empty(Findings(original, clone));
    }

    [Fact]
    public void A_changed_palette_colour_is_high_even_when_the_palette_id_differs()
    {
        var original = Snapshot();
        var clone = Snapshot();
        var same = Snapshot();
        original.Blobs.Add(new XmlBlob("Palette", "custom palettes", """<palettes><palette><id>g1</id><name>P</name><colors><color rgb="#00ff00" alpha="50"/></colors></palette></palettes>"""));
        same.Blobs.Add(new XmlBlob("Palette", "custom palettes", """<palettes><palette><id>g2</id><name>P</name><colors><color rgb="#00ff00" alpha="50"/></colors></palette></palettes>"""));
        clone.Blobs.Add(new XmlBlob("Palette", "custom palettes", """<palettes><palette><id>g2</id><name>P</name><colors><color rgb="#00fa00" alpha="50"/></colors></palette></palettes>"""));

        Assert.Empty(Findings(original, same));
        var finding = Assert.Single(Findings(original, clone));
        Assert.Equal(("High", "Palette"), (finding.Severity, finding.Area));
        Assert.Contains("#00fa00", finding.Detail);
    }

    [Fact]
    public void What_the_server_refused_is_reported_as_not_compared()
    {
        var clone = Snapshot();
        clone.Unread.Add("layout of report 'Tab A': GET ... -> 500");
        clone.ReportSpecs.Clear();

        var finding = Assert.Single(Findings(Snapshot(), clone));
        Assert.Equal(("Info", "NotCompared", "clone"), (finding.Severity, finding.Area, finding.Item));
    }

    [Fact]
    public void SqlRows_put_both_sides_of_each_statement_on_one_row()
    {
        var original = Snapshot();
        var clone = Snapshot(dataSource: "200", sql: "SELECT CITY FROM SF.T WHERE D > SYSDATE");
        original.FreeHandSql.Add(new FreeHandSqlDetail("FHSQL 1", "6250", "SELECT 1 FROM DUAL"));

        var rows = InspectCommand.SqlRows(original, clone);

        Assert.Equal(2, rows.Count);
        Assert.Equal(["Query 1", "Universe", "1", "100", "200", "SELECT CITY FROM T", "SELECT CITY FROM SF.T WHERE D > SYSDATE"], rows[0].Take(7));
        Assert.Contains("SYSDATE", rows[0][7]);
        Assert.Equal(["FHSQL 1", "FreeHandSql", "1", "", "", "SELECT 1 FROM DUAL", ""], rows[1].Take(7));
    }
}

public sealed class ReportCellComparerTests
{
    private static List<List<string>> Rows(string csv) => ReportCellComparer.ParseRows(csv, "csv");

    [Fact]
    public void The_same_export_is_identical()
    {
        var result = ReportCellComparer.Compare(Rows("\"Year\",\"Revenue\"\n\"2004\",\"$489,666\"\n"), Rows("\"Year\",\"Revenue\"\n\"2004\",\"$489,666\"\n"));

        Assert.Equal("Identical", result.Result);
        Assert.Equal((2, 2), (result.BaselineRows, result.CloneRows));
    }

    [Fact]
    public void Trailing_spaces_only_is_padding_only() =>
        Assert.Equal("PaddingOnly", ReportCellComparer.Compare(Rows("\"NY  \",\"1\"\n"), Rows("\"NY\",\"1\"\n")).Result);

    [Fact]
    public void The_same_rows_in_another_order_is_order_only_with_the_first_place_it_diverges()
    {
        var result = ReportCellComparer.Compare(Rows("\"H\"\n\"a\"\n\"B\"\n"), Rows("\"H\"\n\"B\"\n\"a\"\n"));

        Assert.Equal("OrderOnly", result.Result);
        var diff = Assert.Single(result.Diffs);
        Assert.Equal(("Order", 2, "a", "B"), (diff.Kind, diff.Row, diff.BaselineValue, diff.CloneValue));
    }

    [Fact]
    public void A_changed_value_is_reported_with_its_row_and_column()
    {
        var result = ReportCellComparer.Compare(
            Rows("\"Year\",\"Revenue\"\n\"2004\",\"10.50\"\n\"2005\",\"7\"\n"),
            Rows("\"Year\",\"Revenue\"\n\"2004\",\"10.49\"\n\"2005\",\"7\"\n"));

        Assert.Equal("Different", result.Result);
        Assert.Equal(1, result.DifferentRows);
        var diff = Assert.Single(result.Diffs);
        Assert.Equal(("Cell", 2, 2, "10.50", "10.49"), (diff.Kind, diff.Row, diff.Column, diff.BaselineValue, diff.CloneValue));
    }

    [Fact]
    public void An_extra_row_is_listed_instead_of_shifting_every_later_row()
    {
        var result = ReportCellComparer.Compare(Rows("\"a\"\n\"b\"\n\"c\"\n"), Rows("\"a\"\n\"x\"\n\"b\"\n\"c\"\n"));

        Assert.Equal("Different", result.Result);
        Assert.Equal((0, 1), (result.OnlyInBaseline, result.OnlyInClone));
        var diff = Assert.Single(result.Diffs);
        Assert.Equal(("CloneOnly", 2, "x"), (diff.Kind, diff.Row, diff.CloneValue));
    }

    [Fact]
    public void More_differences_than_the_limit_are_counted_but_not_all_listed()
    {
        var baseline = Enumerable.Range(0, 300).Select(i => new List<string> { "a" + i }).ToList();
        var clone = Enumerable.Range(0, 300).Select(i => new List<string> { "b" + i }).ToList();

        var result = ReportCellComparer.Compare(baseline, clone);

        Assert.Equal(300, result.DifferentRows);
        Assert.Equal(ReportCellComparer.DiffLimit, result.Diffs.Count);
        Assert.True(result.Truncated);
    }

    [Fact]
    public void Plain_text_exports_split_on_tabs_and_drop_the_trailing_blank_line()
    {
        var rows = ReportCellComparer.ParseRows("Report 1\r\nYear\tState\r\n2004\tTexas\r\n\r\n", "text");

        Assert.Equal(3, rows.Count);
        Assert.Equal(["2004", "Texas"], rows[2]);
    }
}

public sealed class PdfInfoTests
{
    [Fact]
    public void Counts_page_objects_but_not_the_page_tree()
    {
        var pdf = Encoding.Latin1.GetBytes("%PDF-1.4\n1 0 obj<</Type /Pages /Kids [2 0 R 3 0 R] /Count 2>>endobj\n2 0 obj<</Type /Page>>endobj\n3 0 obj<</Type/Page /Parent 1 0 R>>endobj\n");

        Assert.Equal(2, PdfInfo.PageCount(pdf));
    }

    [Fact]
    public void Finds_pages_inside_compressed_object_streams()
    {
        using var compressed = new MemoryStream();
        using (var deflater = new ZLibStream(compressed, CompressionMode.Compress, leaveOpen: true))
        {
            deflater.Write(Encoding.Latin1.GetBytes("<</Type /Page>> <</Type /Page>> <</Type /Page>>"));
        }

        var pdf = Encoding.Latin1.GetBytes("%PDF-1.5\n5 0 obj<</Type /ObjStm /Filter /FlateDecode>>\nstream\n")
            .Concat(compressed.ToArray()).Concat(Encoding.Latin1.GetBytes("\nendstream\nendobj\n")).ToArray();

        Assert.Equal(3, PdfInfo.PageCount(pdf));
    }

    [Fact]
    public void Something_that_is_not_a_pdf_has_no_page_count()
    {
        Assert.Null(PdfInfo.PageCount(Encoding.Latin1.GetBytes("<html>error</html>")));
        Assert.Null(PdfInfo.PageCount(Encoding.Latin1.GetBytes("%PDF-1.4\nno pages here")));
    }
}

public sealed class SideBySidePageTests
{
    [Fact]
    public void Report_names_are_encoded_and_both_sides_are_linked()
    {
        var page = SideBySidePage.Build("Doc <1>", [new SideBySideReport("Sales & <b>Cost</b>", "Sales.baseline.html", "Sales.clone.html", null, null, [])]);

        Assert.Contains("Sales &amp; &lt;b&gt;Cost&lt;/b&gt;", page);
        Assert.Contains("<iframe src=\"Sales.baseline.html\">", page);
        Assert.Contains("<iframe src=\"Sales.clone.html\">", page);
        Assert.Contains("Doc &lt;1&gt;", page);
    }

    [Fact]
    public void A_missing_side_and_a_differing_chart_are_shown_as_such()
    {
        var page = SideBySidePage.Build("Doc", [new SideBySideReport("Tab", "Tab.baseline.html", null, "Tab.baseline.pdf", "Tab.clone.pdf",
            [("Revenue", "Tab.chart_7.baseline.png", "Tab.chart_7.clone.png", false)])]);

        Assert.Contains("not available", page);
        Assert.Contains("<iframe src=\"Tab.clone.pdf\">", page);
        Assert.Contains("<img src=\"Tab.chart_7.clone.png\"", page);
        Assert.Contains("image differs", page);
    }
}

public sealed class VerifyMergeTests
{
    [Fact]
    public void A_match_stays_a_match_when_the_output_also_matches() =>
        Assert.Equal("Match", VerifyCommand.Merge("Match", "data and colours match", 0, 0).Verdict);

    [Fact]
    public void An_output_difference_turns_a_match_into_different()
    {
        var (verdict, detail) = VerifyCommand.Merge("Match", "data and colours match", 1, 2);

        Assert.Equal("Different", verdict);
        Assert.Equal("displayed output: 1 difference(s), 2 to review", detail);
    }

    [Fact]
    public void An_output_review_item_turns_a_match_into_review_and_keeps_an_earlier_difference()
    {
        Assert.Equal("Review", VerifyCommand.Merge("Match", "data and colours match", 0, 1).Verdict);

        var (verdict, detail) = VerifyCommand.Merge("Different", "2 difference(s), 0 to review", 0, 1);
        Assert.Equal("Different", verdict);
        Assert.Contains("2 difference(s), 0 to review; displayed output", detail);
    }
}
