# WebiSourceInventory (Java)

The same tool as the C# version in [`src/WebiSourceInventory`](../src/WebiSourceInventory), written in Java. It compares
each Web Intelligence document on an Oracle universe with its Snowflake version (`report1` and `report1_SF`) through
the BI platform's Raylight REST API, and suggests a fix for each difference. Every command, option, CSV column, HTML
page and safety rule is the same, so the [C# README](../src/WebiSourceInventory/README.md) is the full manual; this file
only covers what is different.

## Build

Needs a JDK, version 17 or later, and Maven. There are no runtime dependencies: the JDK's HTTP client and XML parser
do the work. JUnit 5 is used for the tests only.

```bash
cd java
mvn package
```

That compiles with every warning treated as an error, runs the tests, and writes `target/webisourceinventory.jar`.

## Run

Replace `dotnet run --` in the C# README with `java -jar target/webisourceinventory.jar`. For example, the
compare-only workflow:

```bash
java -jar target/webisourceinventory.jar pair    --base-url http://SERVER:6405/biprws --user NAME --folder-ids 1234
java -jar target/webisourceinventory.jar inspect --base-url http://SERVER:6405/biprws --user NAME --deep
java -jar target/webisourceinventory.jar verify  --base-url http://SERVER:6405/biprws --user NAME --target-folder-id 5678 --apply --pdf
```

The password comes from the `BO_PASSWORD` environment variable, or is prompted for with masked input. It is never
a command-line argument. A proxy set with the standard `-Dhttp.proxyHost`/`-Dhttps.proxyHost` options is used.

## Layout

| C# | Java (`src/main/java/webisourceinventory`) |
|---|---|
| `Program.cs` | `Main.java` (dispatch) and `InventoryCommand.java` (stage 0) |
| `PairCommand.cs`, `CloneCommand.cs`, `RemapCommand.cs`, `InspectCommand.cs`, `VerifyCommand.cs` | Same names |
| `RaylightClient.cs`, `RaylightXml.cs` | Same names |
| `DocumentPairer.cs` (with `PairsFile`) | `DocumentPairer.java`, `PairsFile.java` |
| `DocumentSnapshot.cs` (with `SnapshotComparer`) | `DocumentSnapshot.java`, `SnapshotComparer.java` |
| `StructureCompare.cs` | `XmlFlattener.java`, `LineDiff.java`, `StructureComparer.java` |
| `VerifyCompare.cs` | `FlowComparer.java`, `ColourHistogram.java` |
| `OutputCompare.cs` | `ReportCellComparer.java`, `PdfInfo.java`, `SideBySidePage.java`, `IndexPage.java` |
| `Models.cs` | `Models.java` (records) |
| `Cli.cs` | `Cli.java`, plus `Args.java` (options, logon/logoff) and `Text.java` (string helpers) |
| `Suggestions.cs`, `OracleSqlScanner.cs`, `WebiFormulaTokenizer.cs`, `FormulaScanner.cs`, `ColourRiskReport.cs`, `ReadinessClassifier.cs`, `ClonePolicy.cs` | Same names |

## Tests

`src/test/java` has every test of the C# project, ported to JUnit 5, plus `StubServerTest`, which runs `pair` and
`inspect` end to end against a small in-process stub of the REST API (logon token, Accept headers, 404 handling,
closing every document, logoff). The stub only knows the shapes from the REST guide's examples; it is not a real
server, so everything in the C# README's [Unverified](../src/WebiSourceInventory/README.md#unverified) list still applies.

```bash
mvn test
```

## Differences from the C# version

- **Ctrl+C** stops the run at once instead of after the current document; a shutdown hook still logs off.
- **Sorting** of providers, reports and colours in the output is by character code. The C# version sorts some of
  these lists by the machine's culture rules, so rows can come out in a slightly different order.
- **Dates in displayed values** (the "time shifted" and "dates differ" suggestions in `verify_cell_diffs.csv`) are
  recognised in the common forms: ISO (`2026-12-18`, `2026-12-18 09:00:00`), US (`12/18/2026`), `18 Dec 2026` and
  `December 18, 2026`. .NET's date parser accepts more forms; a value in another form gets the general suggestion.
- **HTML entities** in the visible-text check are decoded for numeric references and about thirty common named
  ones such as `&amp;` and `&nbsp;`. An unknown entity is compared as written on both sides, so it
  only matters if one export encodes a character and the other does not.
- **XML** from the server is parsed with document type declarations refused, so an answer cannot make the tool read
  local files.
