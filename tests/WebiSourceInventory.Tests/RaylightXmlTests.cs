namespace WebiSourceInventory.Tests;

/// <summary>Parser tests. The XML samples follow the examples in sbo43sp2_webi_restws_dg_en.pdf.</summary>
public sealed class RaylightXmlTests
{
    [Fact]
    public void ParseLogonToken_reads_namespaced_attr()
    {
        const string xml = """<attrs xmlns="http://www.sap.com/rws/bip"><attr name="userName" type="string">u</attr><attr name="LogonToken" type="string"> TOK=1,2 </attr></attrs>""";

        Assert.Equal("TOK=1,2", RaylightXml.ParseLogonToken(xml));
    }

    [Fact]
    public void ParseLogonToken_returns_null_when_absent() =>
        Assert.Null(RaylightXml.ParseLogonToken("<attrs><attr name=\"userName\">u</attr></attrs>"));

    [Fact]
    public void ParseDocuments_reads_id_name_folder()
    {
        const string xml = "<documents><document><id>6804</id><cuid>A</cuid><name>Doc, one</name><folderId>7611</folderId></document><document><id>6861</id><name>Two</name></document></documents>";

        var documents = RaylightXml.ParseDocuments(xml);

        Assert.Equal([new DocumentRef(6804, "Doc, one", "7611"), new DocumentRef(6861, "Two", "")], documents);
    }

    [Fact]
    public void ParseDataProviders_reads_type_and_source()
    {
        const string xml = "<dataproviders><dataprovider><id>DP0</id><name>Query 1</name><dataSourceId>6187</dataSourceId><dataSourceType>unv</dataSourceType></dataprovider>"
                           + "<dataprovider><id>DP1</id><name>Query 2</name><dataSourceId>6191</dataSourceId><dataSourceType>unx</dataSourceType></dataprovider></dataproviders>";

        var providers = RaylightXml.ParseDataProviders(xml);

        Assert.Equal([new DataProviderRef("DP0", "Query 1", "6187", "unv"), new DataProviderRef("DP1", "Query 2", "6191", "unx")], providers);
    }

    [Fact]
    public void ParseDictionary_reads_attributes_and_ids()
    {
        const string xml = """
            <dataprovider><id>DP1</id><dictionary>
              <expression dataType="String" qualification="Dimension"><id>DP1.DO1</id><name>City</name><dataSourceObjectId>AZ_CITY</dataSourceObjectId></expression>
              <expression dataType="Numeric" qualification="Measure" highPrecision="true"><id>DP1.DO5c</id><name>Order Amount</name><dataSourceObjectId>MCWZ</dataSourceObjectId></expression>
            </dictionary></dataprovider>
            """;

        var objects = RaylightXml.ParseDictionary(xml);

        Assert.Equal(
            [new DictionaryObject("DP1.DO1", "City", "AZ_CITY", "String", "Dimension"), new DictionaryObject("DP1.DO5c", "Order Amount", "MCWZ", "Numeric", "Measure")],
            objects);
    }

    [Fact]
    public void ParseMappings_reads_all_three_statuses()
    {
        const string xml = """
            <mappings><content>
              <mapping status="Ok"><source><id>DS0.DO12</id></source><target><id>DS1.DO12</id></target></mapping>
              <mapping status="Ambiguous"><source><id>DS0.DO84</id></source><target><id>DS1.DO6</id></target></mapping>
              <mapping status="Not found"><source><id>DS0.DO99</id></source><target/></mapping>
            </content></mappings>
            """;

        var mappings = RaylightXml.ParseMappings(xml);

        Assert.Equal(
            [new ObjectMapping("Ok", "DS0.DO12", "DS1.DO12"), new ObjectMapping("Ambiguous", "DS0.DO84", "DS1.DO6"), new ObjectMapping("Not found", "DS0.DO99", "")],
            mappings);
    }

    [Theory]
    [InlineData("<success><message>created</message><id>5875</id></success>", "5875")]
    [InlineData("<error><message>no</message><id>1</id></error>", "")]
    [InlineData("<success><message>created</message></success>", "")]
    public void ParseCreatedId_only_trusts_success(string xml, string expected) =>
        Assert.Equal(expected, RaylightXml.ParseCreatedId(xml));

    [Fact]
    public void ParseAlerter_keeps_operand_whitespace_and_collects_colours()
    {
        const string xml = """
            <alerter><id>3</id><name>Hot</name>
              <rule>
                <conditions>
                  <condition expressionId="DP0.DO93" operator="Equal"><operand>A  </operand><operand>B</operand></condition>
                  <condition expressionId="DP0.DO94" operator="Greater"><target expressionId="DP0.DO95"/></condition>
                </conditions>
                <action><data><formula type="HyperLink">x</formula></data>
                  <style><border><top rgb="#800000"/></border><background><color rgb="#ffff00"/></background><font rgb="#ff0000"/><font rgb="#ff0000"/></style>
                </action>
              </rule>
              <rule><expression>=[City]="NY "</expression></rule>
            </alerter>
            """;

        var alerter = RaylightXml.ParseAlerter(xml);

        Assert.Equal("3", alerter.Id);
        Assert.Equal("Hot", alerter.Name);
        Assert.Equal(2, alerter.Rules.Count);

        var first = alerter.Rules[0];
        Assert.Equal(["A  ", "B"], first.Conditions[0].Operands);
        Assert.Equal("Equal", first.Conditions[0].Operator);
        Assert.Equal("DP0.DO95", first.Conditions[1].TargetExpressionId);
        Assert.Equal(["#800000", "#ffff00", "#ff0000"], first.Colours); // distinct, in document order
        Assert.Equal(string.Empty, first.Formula);

        var second = alerter.Rules[1];
        Assert.Empty(second.Conditions);
        Assert.Empty(second.Colours);
        Assert.Equal("=[City]=\"NY \"", second.Formula);
    }

    [Fact]
    public void ParseAlerterIds_and_palettes()
    {
        Assert.Equal(["1", "2"], RaylightXml.ParseAlerterIds("<alerters><alerter><id>1</id><name>a</name></alerter><alerter><id>2</id></alerter></alerters>"));

        var palettes = RaylightXml.ParsePalettes("""<palettes><palette><id>p1</id><name>custom 1</name><colors><color rgb="#5b5b5b" alpha="100"/><color rgb="#d2d2d2" alpha="100"/></colors></palette></palettes>""");
        Assert.Equal([new PaletteRef("p1", "custom 1", 2)], palettes);
    }

    [Fact]
    public void ParseVariable_reads_definition_untrimmed()
    {
        const string xml = """<variable dataType="Numeric" qualification="Measure"><id>L9</id><name>Threshold Max</name><formulaLanguageId>[Threshold Max]</formulaLanguageId><definition>=[A]*(1+[B])</definition></variable>""";

        Assert.Equal(new VariableDetail("L9", "Threshold Max", "Numeric", "Measure", "=[A]*(1+[B])"), RaylightXml.ParseVariable(xml));
        Assert.Equal(["L6", "L7"], RaylightXml.ParseVariableIds("<variables><variable><id>L6</id><name>a</name></variable><variable><id>L7</id><name>b</name></variable></variables>"));
    }

    [Fact]
    public void ParseElements_with_allInfo_collects_each_elements_own_colours_in_order()
    {
        // Shape of GET .../elements?allInfo=true (REST guide 8.4.2).
        const string xml = """
            <elements>
              <element type="PageZone"><id>1</id><name>Body</name>
                <style><border><top thickness="None" rgb="#000000" style="None"/><bottom thickness="None" rgb="#000000" style="None"/></border>
                  <background><color rgb="#ffffff"/></background></style>
              </element>
              <element type="VTable"><id>7</id><name>Block 1</name><parentId>1</parentId>
                <style><background><color rgb="#ff00ff"/></background></style>
                <content><alternateColor frequency="2" rgb="#f8fbfc"/></content>
              </element>
            </elements>
            """;

        var elements = RaylightXml.ParseElements(xml, "Tab A");

        Assert.Equal(["#000000", "#000000", "#ffffff"], elements[0].Colours);
        Assert.Equal(["#ff00ff", "#f8fbfc"], elements[1].Colours); // includes colours outside <style>
        Assert.Equal(("7", "VTable", "Block 1"), (elements[1].Id, elements[1].Type, elements[1].Name));
    }

    [Fact]
    public void ParseElements_and_reports()
    {
        Assert.Equal([new ReportRef("1", "Cross Tab View")], RaylightXml.ParseReports("<reports><report><id>1</id><name>Cross Tab View</name><reference>1.RS</reference></report></reports>"));

        var elements = RaylightXml.ParseElements("""<elements><element type="Cell"><id>14</id><name>Block 2</name></element><element type="VTable"><id>16</id></element></elements>""", "Tab A");
        Assert.Equal(2, elements.Count);
        Assert.Equal(("Tab A", "14", "Cell", "Block 2"), (elements[0].ReportName, elements[0].Id, elements[0].Type, elements[0].Name));
        Assert.Equal("VTable", elements[1].Type);
        Assert.Empty(elements[0].Colours);
    }

    [Fact]
    public void ParseRefreshResponse_success_means_refreshed() =>
        Assert.Null(RaylightXml.ParseRefreshResponse("<success><message>updated</message><id>1</id></success>"));

    [Fact]
    public void ParseRefreshResponse_reads_previous_values_not_possible_values()
    {
        const string xml = """
            <parameters>
              <parameter optional="false" type="context"><id>0</id><name>Select a context</name>
                <answer constrained="true" type="text">
                  <info cardinality="Single">
                    <values><value id="2">Reservations</value><value id="1">Sales</value></values>
                    <previous><value id="1">Sales</value></previous>
                  </info>
                </answer>
              </parameter>
              <parameter optional="true" type="prompt"><id>1</id><name>Country</name><answer type="text"><info cardinality="Single"/></answer></parameter>
            </parameters>
            """;

        var asks = RaylightXml.ParseRefreshResponse(xml);

        Assert.NotNull(asks);
        Assert.Equal(2, asks.Count);
        Assert.Equal(("0", "Select a context", "context", false), (asks[0].Id, asks[0].Name, asks[0].Type, asks[0].Optional));
        Assert.Equal([("1", "Sales")], asks[0].Previous);
        Assert.True(asks[1].Optional);
        Assert.Empty(asks[1].Previous);
    }
}
