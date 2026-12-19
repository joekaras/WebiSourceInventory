namespace WebiSourceInventory.Tests;

public sealed class FlowComparerTests
{
    private const string Header = "\"Status\";\"City\";\"Amount\"\n";

    [Fact]
    public void Same_rows_in_another_order_are_identical()
    {
        var result = FlowComparer.Compare(
            Header + "\"A\";\"NY\";\"10.5\"\n\"B\";\"LA\";\"7\"\n",
            Header + "\"B\";\"LA\";\"7\"\n\"A\";\"NY\";\"10.5\"\n");

        Assert.Equal("Identical", result.Result);
        Assert.Equal((2, 2), (result.BaselineRows, result.CloneRows));
    }

    [Fact]
    public void Trailing_spaces_only_is_padding_only()
    {
        var result = FlowComparer.Compare(
            Header + "\"A  \";\"NY\";\"10.5\"\n",
            Header + "\"A\";\"NY\";\"10.5\"\n");

        Assert.Equal("PaddingOnly", result.Result);
    }

    [Fact]
    public void Leading_spaces_are_a_real_difference()
    {
        var result = FlowComparer.Compare(
            Header + "\"  A\";\"NY\";\"1\"\n",
            Header + "\"A\";\"NY\";\"1\"\n");

        Assert.Equal("Different", result.Result);
    }

    [Fact]
    public void Number_formatting_only_is_format_only()
    {
        var result = FlowComparer.Compare(
            Header + "\"A\";\"NY\";\"1.0\"\n",
            Header + "\"A\";\"NY\";\"1\"\n");

        Assert.Equal("FormatOnly", result.Result);
    }

    [Fact]
    public void Different_rows_are_counted_per_side_with_a_sample()
    {
        var result = FlowComparer.Compare(
            Header + "\"A\";\"NY\";\"10.5\"\n\"B\";\"LA\";\"7\"\n",
            Header + "\"A\";\"NY\";\"10.50\"\n\"B\";\"LA\";\"8\"\n\"C\";\"SF\";\"1\"\n");

        Assert.Equal("Different", result.Result);
        Assert.Equal((2, 3), (result.BaselineRows, result.CloneRows));
        Assert.Equal((1, 2), (result.OnlyInBaseline, result.OnlyInClone));
        Assert.NotEqual(string.Empty, result.Sample);
    }

    [Fact]
    public void Duplicates_count_as_a_multiset_not_a_set()
    {
        var result = FlowComparer.Compare(
            Header + "\"A\";\"NY\";\"1\"\n\"A\";\"NY\";\"1\"\n\"B\";\"LA\";\"2\"\n",
            Header + "\"A\";\"NY\";\"1\"\n\"B\";\"LA\";\"2\"\n\"B\";\"LA\";\"2\"\n");

        Assert.Equal("Different", result.Result);
        Assert.Equal((1, 1), (result.OnlyInBaseline, result.OnlyInClone));
    }

    [Fact]
    public void Different_columns_are_reported_before_rows()
    {
        var result = FlowComparer.Compare("\"Status\";\"City\"\n\"A\";\"NY\"\n", "\"Status\";\"Town\"\n\"A\";\"NY\"\n");

        Assert.Equal("Different", result.Result);
        Assert.Contains("columns differ", result.Sample);
    }

    [Fact]
    public void Two_empty_flows_are_identical()
    {
        var result = FlowComparer.Compare(Header, Header);

        Assert.Equal("Identical", result.Result);
        Assert.Equal((0, 0), (result.BaselineRows, result.CloneRows));
    }

    [Fact]
    public void A_semicolon_inside_a_quoted_value_stays_one_cell()
    {
        var result = FlowComparer.Compare(
            Header + "\"A;B\";\"NY\";\"1\"\n",
            Header + "\"A;B\";\"NY\";\"1\"\n");

        Assert.Equal("Identical", result.Result);
        Assert.Equal(1, result.BaselineRows);
    }
}

public sealed class ColourHistogramTests
{
    [Fact]
    public void Counts_class_usage_through_css_rules_and_inline_styles()
    {
        const string html = """
            <html><head><style>.c1{background-color:#FFFF00;color:#000000}.c2{color: rgb(0, 0, 0)}.c3{font-size:9pt}</style></head>
            <body><table><tr><td class="c1">a</td><td class="c1 c3">b</td><td class='c2'>c</td><td style="background:#ff0000">x</td></tr></table></body></html>
            """;

        var histogram = ColourHistogram.Count(html);

        Assert.Equal(2, histogram["#ffff00"]);
        Assert.Equal(2, histogram["#000000"]);
        Assert.Equal(1, histogram["rgb(0,0,0)"]);
        Assert.Equal(1, histogram["#ff0000"]);
        Assert.Equal(4, histogram.Count);
    }

    [Fact]
    public void Generated_class_names_do_not_affect_the_counts()
    {
        const string a = """<style>.x1{color:#112233}</style><td class="x1">1</td><td class="x1">2</td>""";
        const string b = """<style>.zz9{color:#112233}</style><td class="zz9">1</td><td class="zz9">2</td>""";

        Assert.Equal(ColourHistogram.Count(a), ColourHistogram.Count(b));
    }

    [Fact]
    public void A_colour_rule_that_stops_firing_changes_the_count()
    {
        const string css = "<style>.hot{background:#ffff00}.cold{background:#ffffff}</style>";
        var before = ColourHistogram.Count(css + """<td class="hot">A</td><td class="hot">A</td><td class="cold">B</td>""");
        var after = ColourHistogram.Count(css + """<td class="cold">A</td><td class="cold">A</td><td class="cold">B</td>""");

        Assert.Equal(2, before["#ffff00"]);
        Assert.False(after.ContainsKey("#ffff00"));
        Assert.Equal(3, after["#ffffff"]);
    }

    [Fact]
    public void No_colours_gives_an_empty_histogram() =>
        Assert.Empty(ColourHistogram.Count("<html><body><p class=\"x\">plain</p></body></html>"));

    [Fact]
    public void VisibleText_drops_tags_scripts_and_styles()
    {
        const string html = "<html><head><style>.a{color:#fff}</style><script>var x = 1;</script></head><body><td>A &amp; B</td>\n  <td>2</td></body></html>";

        Assert.Equal("A & B 2", ColourHistogram.VisibleText(html));
    }
}

public sealed class CliTests
{
    [Fact]
    public void ParseDelimited_handles_quotes_delimiters_and_newlines()
    {
        var records = Cli.ParseDelimited("a,\"b,1\",\"say \"\"hi\"\"\"\r\n\"line1\nline2\",x,\n", ',');

        Assert.Equal(2, records.Count);
        Assert.Equal(["a", "b,1", "say \"hi\""], records[0]);
        Assert.Equal(["line1\nline2", "x", ""], records[1]);
    }

    [Fact]
    public void ParseDelimited_strips_a_byte_order_mark() =>
        Assert.Equal(["h1", "h2"], Cli.ParseDelimited("﻿h1,h2\n", ',')[0]);

    [Fact]
    public void Csv_round_trip_restores_values_that_were_guarded_or_quoted()
    {
        var path = Path.Combine(Path.GetTempPath(), Path.GetRandomFileName() + ".csv");
        try
        {
            Cli.WriteCsv(path, ["Id", "Name"], [["1", "=City"], ["2", "Named, \"Doc\""], ["3", "-5"], ["4", "'quoted"]]);

            Assert.Contains("'=City", File.ReadAllText(path)); // guarded on disk
            var rows = Cli.ReadCsv(path);

            Assert.Equal(["=City", "Named, \"Doc\"", "-5", "'quoted"], rows.Select(r => r["Name"]));
            Assert.Equal(["1", "2", "3", "4"], rows.Select(r => r["Id"]));
        }
        finally
        {
            File.Delete(path);
        }
    }

    [Fact]
    public void AppendCsvRow_writes_the_header_once()
    {
        var path = Path.Combine(Path.GetTempPath(), Path.GetRandomFileName() + ".csv");
        try
        {
            Cli.AppendCsvRow(path, ["SourceId", "CloneId"], ["1", "9001"]);
            Cli.AppendCsvRow(path, ["SourceId", "CloneId"], ["2", "9002"]);

            var rows = Cli.ReadCsv(path);

            Assert.Equal(2, rows.Count);
            Assert.Equal("9002", rows[1]["CloneId"]);
        }
        finally
        {
            File.Delete(path);
        }
    }
}
