# WebiSourceInventory

A tool for moving SAP BusinessObjects Web Intelligence documents from Oracle-based universes to
Snowflake-based ones (BI platform 4.3 SP2), and for checking that the moved documents still behave the same.

## Layout

| Folder | Contents |
|---|---|
| `src/WebiSourceInventory` | The tool: inventory, clone, remap, inspect and verify, through the BI REST API. Start with its [README](src/WebiSourceInventory/README.md). |
| `tests/WebiSourceInventory.Tests` | xUnit tests for the parts of the tool that need no server. |
| `java` | The same tool in Java (17 or later, no dependencies): every command, option and output file of the C# version. See its [README](java/README.md). |
| `docs` | [universe-comparison-plan.md](docs/universe-comparison-plan.md): the plan for comparing each Oracle WebI document with its `_SF` Snowflake version (read-only, with suggestions), for comparing the universes themselves, and for the first run against a real server. Not built yet. |

## Build and test

From this folder:

```bash
dotnet build
dotnet test
```

Both use `WebiSourceInventory.sln` and need a .NET SDK, version 8 or later. The tests need the xUnit packages from NuGet.

The Java version builds on its own with Maven: `cd java` then `mvn package`. See [java/README.md](java/README.md).

## Run

From `src/WebiSourceInventory`:

```bash
dotnet run -- --base-url http://SERVER:6405/biprws --user NAME --target-datasource-id SNOWFLAKE_UNX_ID
```

That is the read-only inventory. The tool's README covers every stage and option.

## Not in the repository

- SAP's guides. The tool was written against the Web Intelligence REST guide for 4.3 SP2
  (`sbo43sp2_webi_restws_dg_en.pdf`); its section numbers are cited in the tool's README and code comments.
  It is SAP's document: get it from help.sap.com. Local copies in `docs` named `sbo43sp2_*` are ignored by git.
- Build output (`bin`, `obj`) and anything the tool writes (`out` and the folders inside it). The tool's
  output holds report data and SQL.
