namespace WebiSourceInventory.Tests;

public sealed class DocumentPairerTests
{
    private static DocumentRef Doc(int id, string name, string folder = "10") => new(id, name, folder);

    [Fact]
    public void Pairs_a_document_with_its_SF_version()
    {
        var (pairs, unpaired) = DocumentPairer.Pair([Doc(1, "report1"), Doc(2, "report1_SF"), Doc(3, "Sales"), Doc(4, "Sales_SF", "20")]);

        Assert.Equal([(1, 2), (3, 4)], pairs.Select(p => (p.Source.Id, p.Target.Id)).OrderBy(p => p.Item1));
        Assert.Empty(unpaired);
    }

    [Fact]
    public void Reports_documents_with_no_partner_on_either_side()
    {
        var (pairs, unpaired) = DocumentPairer.Pair([Doc(1, "report1"), Doc(2, "orphan_SF")]);

        Assert.Empty(pairs);
        Assert.Contains(unpaired, u => u.Document.Id == 1 && u.Reason == DocumentPairer.NoTarget);
        Assert.Contains(unpaired, u => u.Document.Id == 2 && u.Reason == DocumentPairer.NoSource);
    }

    [Fact]
    public void A_case_or_space_difference_is_a_near_match_not_a_pair()
    {
        var (pairs, unpaired) = DocumentPairer.Pair([Doc(1, "report1"), Doc(2, "Report1_sf ")]);

        Assert.Empty(pairs);
        var near = Assert.Single(unpaired, u => u.Document.Id == 1);
        Assert.Equal(DocumentPairer.NearMatch, near.Reason);
        Assert.Contains("(2)", near.Detail);
    }

    [Fact]
    public void A_duplicate_name_is_reported_and_not_guessed()
    {
        var (pairs, unpaired) = DocumentPairer.Pair([Doc(1, "report1", "10"), Doc(5, "report1", "20"), Doc(2, "report1_SF")]);

        Assert.Empty(pairs);
        Assert.All(unpaired.Where(u => u.Document.Name == "report1"), u => Assert.Equal(DocumentPairer.Duplicate, u.Reason));
        Assert.Equal(2, unpaired.Count(u => u.Document.Name == "report1"));
    }

    [Fact]
    public void Two_SF_versions_of_one_document_are_a_duplicate()
    {
        var (pairs, unpaired) = DocumentPairer.Pair([Doc(1, "report1"), Doc(2, "report1_SF", "10"), Doc(3, "report1_SF", "20")]);

        Assert.Empty(pairs);
        var source = Assert.Single(unpaired, u => u.Document.Id == 1);
        Assert.Equal(DocumentPairer.Duplicate, source.Reason);
        Assert.Contains("2, 3", source.Detail);
    }

    [Fact]
    public void Only_the_outermost_suffix_is_removed()
    {
        var (pairs, unpaired) = DocumentPairer.Pair([Doc(1, "x"), Doc(2, "x_SF"), Doc(3, "x_SF_SF")]);

        Assert.Equal((1, 2), (Assert.Single(pairs).Source.Id, pairs[0].Target.Id));
        var left = Assert.Single(unpaired);
        Assert.Equal((3, DocumentPairer.NoSource), (left.Document.Id, left.Reason));
    }

    [Fact]
    public void The_suffix_is_an_option()
    {
        var (pairs, _) = DocumentPairer.Pair([Doc(1, "report1"), Doc(2, "report1 - Snowflake")], " - Snowflake");

        Assert.Single(pairs);
    }

    [Fact]
    public void A_name_that_is_only_the_suffix_is_an_Oracle_name()
    {
        var (pairs, unpaired) = DocumentPairer.Pair([Doc(1, "_SF")]);

        Assert.Empty(pairs);
        Assert.Equal(DocumentPairer.NoTarget, Assert.Single(unpaired).Reason);
    }
}

public sealed class PairsFileTests
{
    [Fact]
    public void Reads_pairs_from_the_pair_command_and_from_stage_2()
    {
        var dir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var paired = Path.Combine(dir, PairsFile.FileName);
            Cli.WriteCsv(paired, PairsFile.Header, [["1", "2", "Paired", "report1", "report1_SF", "10", "10"], ["1", "2", "Paired", "report1", "report1_SF", "10", "10"]]);
            Assert.Equal([(1, 2, "report1", "report1_SF")], PairsFile.Read(paired));

            var remapped = Path.Combine(dir, "remap_results.csv");
            Cli.WriteCsv(remapped, ["SourceId", "CloneId", "Status"], [["3", "4", "Remapped"], ["5", "6", "Failed"]]);
            Assert.Equal([(3, 4, "", "")], PairsFile.Read(remapped));
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void Prefers_the_pairs_file_when_it_exists()
    {
        var dir = Directory.CreateTempSubdirectory().FullName;
        try
        {
            var none = new Dictionary<string, string>();
            Assert.Equal(Path.Combine(dir, "remap_results.csv"), PairsFile.Resolve(none, dir));

            File.WriteAllText(Path.Combine(dir, PairsFile.FileName), "SourceId,CloneId,Status\n");
            Assert.Equal(Path.Combine(dir, PairsFile.FileName), PairsFile.Resolve(none, dir));

            Assert.Equal("x.csv", PairsFile.Resolve(new Dictionary<string, string> { ["remap-results"] = "x.csv" }, dir));
            Assert.Equal("p.csv", PairsFile.Resolve(new Dictionary<string, string> { ["pairs"] = "p.csv", ["remap-results"] = "x.csv" }, dir));
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }
}

public sealed class SuggestionsTests
{
    [Fact]
    public void Every_Oracle_syntax_token_has_a_suggestion()
    {
        var everything = "SELECT ROWNUM, ROWID, SYSDATE, SYSTIMESTAMP, DBMS_LOB.x(a), SYS_CONTEXT('a','b'), WM_CONCAT(a), a || b, " +
                         "TO_CHAR(d, 'YYYY') FROM t@remote, u WHERE t.a = u.a(+) AND b = '' CONNECT BY PRIOR a = b";
        var tokens = OracleSqlScanner.Scan(everything).Select(h => h.Token).ToList();

        Assert.Equal(13, tokens.Count);
        Assert.All(tokens, t => Assert.True(Suggestions.ForSqlToken.ContainsKey(t), $"no suggestion for {t}"));
    }

    [Fact]
    public void A_SQL_finding_gets_the_fix_for_each_token_it_names()
    {
        var hits = OracleSqlScanner.Scan("SELECT NVL(a, 0) FROM t WHERE ROWNUM < 10 AND t.x = u.x(+)");
        var finding = new Finding("High", "FreeHandSql", "Query 1", "moved to connection 7 but uses Oracle syntax Snowflake does not accept as written: " + OracleSqlScanner.Describe(hits));

        var suggestion = Suggestions.For(finding);

        Assert.Contains("LIMIT", suggestion);
        Assert.Contains("LEFT/RIGHT OUTER JOIN", suggestion);
    }

    [Fact]
    public void Free_hand_SQL_left_on_the_Oracle_connection_says_to_repoint_it()
    {
        var suggestion = Suggestions.For(new Finding("Review", "FreeHandSql", "Q", "still on connection 5, the same as the original: not migrated"));

        Assert.StartsWith("point this free-hand SQL at the Snowflake connection", suggestion);
    }

    [Theory]
    [InlineData("Object", "High", "in the original but not in the clone", "missing from the Snowflake universe")]
    [InlineData("Object", "High", "was String/Dimension, now Numeric/Dimension", "data type")]
    [InlineData("Variable", "Review", "formula uses former CHAR object(s): Code", "Trim()")]
    [InlineData("Alerter", "High", "condition no longer bound to an object or variable: X", "rebind")]
    [InlineData("Layout", "High", "2 line(s) differ", "inspect_layout")]
    [InlineData("Layout", "Review", "same content, in a different order", "sorts")]
    [InlineData("InputControls", "High", "1 line(s) differ", "inspect_details.csv")]
    public void Findings_get_a_suggestion(string area, string severity, string detail, string expected)
    {
        Assert.Contains(expected, Suggestions.For(new Finding(severity, area, "item", detail)));
    }

    [Fact]
    public void Info_findings_get_no_suggestion()
    {
        Assert.Equal(string.Empty, Suggestions.For(new Finding("Info", "NotCompared", "original", "not read")));
    }

    [Theory]
    [InlineData("Cell", "ABC   ", "ABC", "trailing spaces")]
    [InlineData("Cell", "abc", "ABC", "letter case")]
    [InlineData("Cell", "ABC", "", "NULL")]
    [InlineData("Cell", "1234.5600001", "1234.56", "rounding")]
    [InlineData("Cell", "1,234.00", "1,300.00", "numbers differ")]
    [InlineData("Cell", "2026-12-18 09:00:00", "2026-12-18 15:00:00", "time zone")]
    [InlineData("Cell", "2026-12-18", "2025-01-02", "dates differ")]
    [InlineData("Cell", "North", "South", "trace the column")]
    [InlineData("Order", "", "", "sort")]
    [InlineData("BaselineOnly", "x", "", "filters")]
    public void Cell_differences_get_a_suggestion_from_the_values(string kind, string baseline, string clone, string expected)
    {
        Assert.Contains(expected, Suggestions.ForCell(kind, baseline, clone));
    }

    [Theory]
    [InlineData("PaddingOnly", "", "trailing spaces")]
    [InlineData("FormatOnly", "", "data types")]
    [InlineData("Different", "columns differ. Baseline: a Clone: b", "different columns")]
    [InlineData("Different", "A;B", "same snapshot")]
    [InlineData("Identical", "", "")]
    public void Data_results_get_a_suggestion(string result, string sample, string expected)
    {
        var suggestion = Suggestions.ForData(result, sample);
        if (expected.Length == 0) { Assert.Equal(string.Empty, suggestion); }
        else { Assert.Contains(expected, suggestion); }
    }
}

public sealed class IndexPageTests
{
    [Fact]
    public void Lists_pairs_worst_first_with_links_and_encoded_names()
    {
        var html = IndexPage.Build("Compared",
        [
            new IndexEntry(1, 2, "fine", "fine_SF", "Match", "all match", "1/side_by_side.html"),
            new IndexEntry(3, 4, "<bad> & co", "<bad> & co_SF", "Different", "2 difference(s)", "3/side_by_side.html"),
            new IndexEntry(5, 6, "", "", "Error", "timeout", null),
        ]);

        Assert.True(html.IndexOf("timeout", StringComparison.Ordinal) < html.IndexOf("2 difference(s)", StringComparison.Ordinal));
        Assert.True(html.IndexOf("2 difference(s)", StringComparison.Ordinal) < html.IndexOf("all match", StringComparison.Ordinal));
        Assert.Contains("&lt;bad&gt; &amp; co (3)", html);
        Assert.DoesNotContain("<bad>", html);
        Assert.Contains("href=\"3/side_by_side.html\"", html);
        Assert.Contains("1 Error, 1 Different, 1 Match", html);
    }
}
