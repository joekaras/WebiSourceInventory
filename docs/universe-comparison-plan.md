# Plan: compare Oracle and Snowflake WebI documents, and their universes

Status: **Part P, suggestions, the index page and the verify change are built** (19 December 2026; tested
without a server, 227 tests). Parts A to D are not started. Sections say "already built" where that applies.

This plan is meant to be picked up on a different machine from the one the tool was written on: one with
a licensed SAP BusinessObjects BI 4.3 installation to test against. It assumes nothing beyond this
repository.

## 0. Goal and what we know about the universes

**This project compares; it does not migrate.** Each Web Intelligence document already exists twice in
SAP BO: the Oracle version, for example `report1`, and the Snowflake version, `report1_SF`. The tool reads
both, shows how each renders side by side, reports every difference (data, displayed values, layout,
colours, charts, embedded and free-hand SQL, data types) and suggests how to fix each one. It never changes
the originals, the `_SF` documents, the universes or the data.

What that means for the existing tool:

- **Stages 1 (`clone`) and 2 (`remap`) are not used.** The Snowflake documents already exist. Those commands
  stay in the code for now but are out of scope; whether to remove them is the owner's call.
- **Pairs come from document names, not from `remap_results.csv`.** A new `pair` step (section 6, Part P)
  writes the pairs file that `inspect` and `verify` read.
- **Every finding gets a suggestion.** See "Suggestions" in section 6.
- Universe comparison (Parts B to D) is a supporting aid: it explains *why* a pair differs and finds
  universe-level problems once instead of document by document.

Answers to the questions this plan first asked (December 2026):

- **Each Oracle universe has exactly one Snowflake universe** (one-to-one).
- **The Snowflake universes were made by copying the Oracle ones and editing them.** Object IDs carry over,
  so objects are matched by ID first (section 7, Matching).
- **Folder and object names are the same** in both universes. A name or path difference is therefore a
  finding, not something to tolerate.
- **Scale: about 100 universe pairs and thousands of documents.** Every command must run over a list of
  pairs or documents, not just one, and must be safe to re-run after a failure part-way.

## 1. Why this is needed

The tool moves Web Intelligence documents from an Oracle-based universe to a Snowflake-based one and
checks the documents afterwards. It never looks at the universes themselves. If an object in the Snowflake
universe has different SQL, a missing join or leftover Oracle syntax, the tool only notices indirectly,
one document at a time, when data differs.

Comparing the two universes directly finds those problems once, at the source, and says which documents
each one affects.

## 2. What can be read, and how

| | BI REST API (`/raylight/v1/universes`) | BI Semantic Layer Java SDK |
|---|---|---|
| Folders, object names, object paths | Yes | Yes |
| Object kind, data type, aggregation function, list-of-values flag | Yes | Yes |
| Row and time limits of the universe | Yes | Yes |
| Object SELECT and WHERE SQL | **No** | Yes |
| Tables, alias and derived tables (with their SQL) | **No** | Yes |
| Joins, cardinalities, contexts | **No** | Yes |
| Predefined filters, prompts, lists of values | Names only | With definitions |

- REST source: the 4.3 SP2 REST guide, sections 6.8 (schema) and 8.16.2 (`GET /universes/<id>?aggregated=true`).
  The response is the outline only.
- The Semantic Layer SDK is Java only. There is no .NET version, which is why this plan adds a small
  Java program to a C# repository.

## 3. Design

Three parts. Each is useful without the next.

```
Part B  REST outline comparison      C#, in the existing tool      needs only a BI server
Part C  Universe extractor           Java, standalone, thin        needs BI Client Tools + JDK
Part D  Full comparison              C#, in the existing tool      needs only Part C's output files
```

The Java program only reads a universe and writes it to a JSON file. All comparing, the Oracle syntax
scan and the reporting stay in C#, where the scanner, the CSV writer and the tests already are.

Part A, before any of that, is the first run of the existing tool against a real server, because this
machine is the first place that is possible.

## 4. Order of work

| Step | Part | Outcome |
|---|---|---|
| 1 | Machine set-up (section 5) | Repository builds, 227 tests pass, server reachable |
| 2 | P (section 6) | `pair` lists every `report1` / `report1_SF` pair and every document left unpaired |
| 3 | A (section 6) | Existing `inspect` and `verify` checked against the real server on a few pairs; README "Unverified" list resolved. **This is the main deliverable.** |
| 4 | A, at scale (section 6) | Document comparison run over a whole universe's documents, then all of them |
| 5 | B (section 7) | `universe` command compares the outlines of every pair in `universe_pairs.csv` |
| 6 | C (section 8) | One JSON file per universe, all pairs in one run |
| 7 | D (section 9) | `universe` command compares the JSON files and names affected documents |

Steps 2 to 5 do not need the Client Tools, and none of them change anything on the server except creating scratch copies for `verify` (Part A). Do them first.

## 5. Machine set-up

### For everything

- [ ] Git, and a clone of this repository.
- [ ] .NET SDK 8 or later. Check: `dotnet --version`.
- [ ] From the repository root: `dotnet test`. Expect `total: 227, failed: 0`.
- [ ] The BI REST service reachable. Check in a browser or with curl: `http://SERVER:6405/biprws/logon/long`
      should answer with a logon template (port 6405 is the default; yours may differ).
- [ ] A BI account that can view the documents and universes involved, and a folder ID it may copy
      documents into. Use a non-production server if there is one.
- [ ] The password in the `BO_PASSWORD` environment variable for the session, or be ready to type it at the
      prompt. The tool never takes it as an argument.

### For Part C only

- [ ] SAP BusinessObjects BI platform **4.3 Client Tools** installed, with the developer components for
      the Semantic Layer SDK selected in the installer. This needs a licensed download from SAP.
- [ ] After installation, a folder named `SL SDK` exists under the BI install directory, containing
      `java\sl_sdk.jar` and `SDK Samples\com.sap.sl.sdk.authoring.samples.source.jar`.
- [ ] A **64-bit** JDK. From 4.3 on the client tools are 64-bit; a 32-bit JVM will not load the native
      connection libraries. Start with the JDK version the Client Tools themselves ship with
      (look for a `sapjvm` or `jre` folder in the install directory and run its `java -version`).
- [ ] Note the install path. This plan calls it `BOBJ_HOME`, for example
      `C:\Program Files (x86)\SAP BusinessObjects\SAP BusinessObjects Enterprise XI 4.0`.

Known set-up problems with the SDK on 4.3, and where to look:

| Symptom | Cause and fix |
|---|---|
| `Interface requested not found : csLIB`, or `Invalid network layer` | The native connection-server libraries are not found. Put `BOBJ_HOME\win64_x64` on `PATH` (not `win32_x86`). SAP note 3123305. |
| Connection or driver errors when loading a universe | Missing JVM argument `-Dbusinessobjects.connectivity.directory="BOBJ_HOME\dataAccess\connectionServer"`. |
| Class not found at start | The classpath needs `SL SDK\java\sl_sdk.jar` and the jars in `java\lib`. SAP note 3732550 describes the standalone Windows set-up. |

## 6. Part P: pair the documents by name, then Part A

### Part P: `pair` command (read-only) — already built

```bash
dotnet run -- pair --base-url http://SERVER:6405/biprws --user NAME --suffix _SF [--folder-id ID]
```

1. Lists the WebI documents (in `--folder-id` and its subfolders, or everywhere the user can see).
2. Pairs `X` with `X_SF`. The suffix is an option, default `_SF`. Compare names exactly first; report a
   match that differs only in letter case or surrounding spaces as Review, not as a pair.
3. Writes `document_pairs.csv` with the columns `inspect` and `verify` already read from
   `remap_results.csv` (`SourceId, CloneId, Status`, with `Status` = `Remapped`), plus `SourceName,
   TargetName, SourceFolder, TargetFolder`. `inspect` and `verify` get a `--pairs` option that reads it;
   `--remap-results` keeps working.
4. Writes `unpaired.csv`: Oracle documents with no `_SF` partner, `_SF` documents with no original, and
   names that occur more than once (which pair is meant is ambiguous; report, don't guess).

Pure parts with tests: the name matcher (suffix, case, duplicates, a name that itself ends in `_SF_SF`).

### Suggestions — already built

Every row in `inspect_findings.csv`, `verify_*.csv` and the universe findings gets a `Suggestion` column:
a short, fixed text per kind of finding, kept in one table in the code (`Suggestions.cs`) with a test that
every finding kind has one. Examples:

| Finding | Suggestion |
|---|---|
| Free-hand SQL holds Oracle syntax Snowflake rejects (`NVL`, `DECODE`, `(+)`, `SYSDATE`, `ROWNUM`) | Name the Snowflake equivalent (`COALESCE`/`IFNULL`, `CASE`/`DECODE`, ANSI join, `CURRENT_TIMESTAMP`, `LIMIT`/`ROW_NUMBER()`) |
| Values differ only by trailing spaces | Former Oracle `CHAR` column; trim in the universe object or compare with `Trim()` in the variable |
| Number differs in the last decimals | Data type precision changed (`NUMBER` to `FLOAT`/`NUMBER(p,s)`); check the Snowflake column type or round in the object |
| Dates differ by hours | Time zone or `TIMESTAMP_NTZ`/`LTZ` difference; fix the column type or the session time zone |
| Sort order of text differs | Collation differs; set a collation on the Snowflake column or sort explicitly |
| Object missing in the `_SF` document | Object not in the Snowflake universe or renamed; see the universe findings |
| Colour or alerter differs | Alerter condition depends on a value that changed type; see the related data finding |

Suggestions are advice in the report; the tool never applies them.

### Side by side — index page already built

`verify` already writes `verify_html/<pair>/side_by_side.html`: both versions of each report tab, PDF and
charts next to each other, as BO renders them. Add an `index.html` listing every pair with its worst
finding, linking to each side-by-side page, so thousands of pairs can be browsed.

### Part A: first real run of the existing tool

Run on pairs from Part P. **Already built:** `verify` used to refresh a copy of the original but the
clone itself. For this project neither the original nor the `_SF` document may be touched, so `verify` now copies
**both** into a scratch folder (`--target-folder-id`) and refreshes only the copies. Refreshing runs the
queries against Oracle and Snowflake but changes no data. The scratch copies can be deleted afterwards.

The checks added to `inspect` and `verify` in December 2026 have only run against a stand-in server.
The tool's README lists what is unverified. This part settles each item. Use two or three small documents.

Follow "Suggested first run" in `src/WebiSourceInventory/README.md`, skipping its clone and remap steps (use Part P's
document_pairs.csv instead), and record the answer to each of
these as you go:

| # | Question | How to tell | If the answer is no |
|---|---|---|---|
| A1 | Does a copy keep element IDs and block IDs (`bId`)? | Run `inspect --deep` on an untouched clone. Open a pair from `out\inspect_layout\`. | Every layout line shows as different. The layout comparison must match blocks by name and position instead of ID: change `KeyAttributes` in `StructureComparer` and add tests. |
| A2 | What does the report structure (8.2.13) contain? | Read one file in `out\inspect_layout\`. Look for sorts, breaks, filters, colours. | Note what is absent; those things are then not compared by the Layout check. Update the README. |
| A3 | Can the query plan (8.6.11) be read for a query with prompts? | `inspect_findings.csv`: any `NotCompared` rows for SQL? | Answer the prompts first, or read the plan after the refresh in `verify`. |
| A4 | Does a report tab export as CSV? With which quoting? | Open a pair of `.csv` files in `out\verify_html\<id>\`. Is `Format` in `verify_cells.csv` `csv` or `text`? Do rows and columns line up? | Adjust `ExportReportCsvAsync` parameters or `ReportCellComparer.ParseRows`. |
| A5 | Do identical charts give identical PNG bytes? | `verify_charts.csv` on a document whose data did not change. | Charts that look the same are reported as `Differs`. Downgrade the chart check to "saved for viewing only". |
| A6 | How does the HTML export encode colours? | `verify_colours.csv`: is there a "no colours found" row? | Fix `ColourHistogram`. |
| A7 | Does the dictionary's `dataSourceObjectId` (for example `DS0.DO84`) end with the universe outline's object ID (`DO84`)? | Compare `mappings.csv` with a universe outline from Part B. | Part D's "which documents use this object" join needs another key: fall back to object name plus folder path. |

Outcome of Part A: the README's "Unverified" section rewritten as facts, and any fixes committed with tests.

### Part A at scale

With thousands of documents, once A1 to A7 are settled on a few documents:

1. Run `inspect` and `verify` over every document of **one** universe pair. Time it, and note the slowest
   documents and any that time out.
2. Check that a run interrupted part-way can be restarted without redoing finished documents (the way
   `clone_map.csv` protects stage 1). If not, add that before going further.
3. Add a roll-up: one row per document with its worst finding, so thousands of results can be sorted and
   triaged, and one row per universe pair with counts. Write it next to the existing findings files.
4. Then run all pairs, in batches the server tolerates. Agree the load with whoever runs the BI server.

## 7. Part B: REST outline comparison (C#)

### Command

```bash
dotnet run -- universe --base-url http://SERVER:6405/biprws --user NAME --pairs universe_pairs.csv
dotnet run -- universe --base-url http://SERVER:6405/biprws --user NAME --source-universe-id ORACLE_UNX_ID --target-universe-id SNOWFLAKE_UNX_ID
```

Read-only. Two GET requests per pair. Same common options as the other stages (`--auth`, `--out`).
Universe IDs come from `GET /universes?type=unx` or from `dataproviders.csv` (`DataSourceId`).

### Pairs file

About 100 pairs means a pairs file, not hand-typed IDs. `universe_pairs.csv`:
`SourceUniverseId, TargetUniverseId, Name` (the name is a label for reports). Add a `--list-universes`
mode that writes every UNX universe's ID, name and path to `universes.csv`, so the pairs file can be built
from it in a spreadsheet.

Universe names do **not** follow the documents' `_SF` rule, so pair universes from the document pairs
instead: add `--from-document-pairs out/document_pairs.csv`. For each document pair, read the UNX data
providers of both documents (`dataproviders.csv`, `DataSourceId`) and pair the Oracle document's universe
with the `_SF` document's universe, provider by provider. Count how many document pairs support each
universe pair. Write `universe_pairs.csv`, and report as Review any Oracle universe that maps to more than
one Snowflake universe (or the reverse), since the mapping is meant to be one-to-one; the count shows which
one most documents use. Universes used by no paired document are listed but not compared.

A failure on one pair is recorded in `universe_findings.csv` and the run continues with the next pair.

### REST call

`GET /raylight/v1/universes/<id>?aggregated=true`, `Accept: application/xml` (guide 8.16.2).
Shape (guide 6.8):

```xml
<universe>
  <id/> <cuid/> <name/> <description/> <type/> <folderId/> <path/>
  <maxRowsRetrieved/> <maxRetrievalTime/> <connected/>
  <outline aggregated="true">
    <folder>
      <id/> <name/> <description/>
      <item type="Dimension" dataType="String" hasLov="true" forResult="true" forFilter="true" forSort="true">
        <id>DO84</id> <name>Country</name> <description/> <path>Geography|folder\Country|dimension</path>
        <aggregationFunction/>            <!-- measures only -->
        <item type="Attribute" ...>...</item>   <!-- items nest: attributes under a dimension -->
      </item>
      <folder>...</folder>                <!-- folders nest -->
    </folder>
  </outline>
</universe>
```

Item types seen in the guide: `Dimension`, `Measure`, `Attribute`, `Filter`, `Hierarchy`, `Level`.

### Matching

The Snowflake universes are copies, so match objects by `<id>` first. Then check the `<path>`: names and
folders were kept, so for a matched ID the path must be identical. An ID match with a different path is a
**renamed or moved** finding. Objects left unmatched by ID are then matched by path, to catch objects that
were deleted and re-created (a new ID); report those as Review, since documents bound to the old ID will
not remap automatically. Compare paths case-sensitively; report a case-only match separately.

### Findings

| Finding | Severity | Why it matters |
|---|---|---|
| Object in the source universe, not in the target | High | `remap` will mark it `Not found` and removing it from documents is destructive |
| Same ID, different path (renamed or moved) | High | Names were meant to be kept; documents and formulas that show the name change |
| Same path, different ID (object re-created) | Review | Documents bound to the old ID may not remap |
| Same path, different kind | High | A dimension that became a measure changes every aggregation |
| Same path, different data type | High | Formulas, comparisons and alerters on it change behaviour |
| Same name found under a different folder in the target | Review | Probably moved; `remap` may report `Ambiguous` |
| Same name more than once in the target | Review | `Ambiguous` mappings |
| Aggregation function differs | Review | Totals change |
| `hasLov`, `forResult`, `forFilter` or `forSort` differs | Review | Prompts and query panels behave differently |
| `maxRowsRetrieved` or `maxRetrievalTime` differs | Review | A lower limit silently truncates data |
| Paths that differ only in letter case | Review | |
| Description differs | Info | |
| Object only in the target | Info | |

### Output

| File | Contents |
|---|---|
| `universe_objects.csv` | Every object of either universe: `Path, Name, Kind, SourceId, TargetId, SourceDataType, TargetDataType, Status` |
| `universe_findings.csv` | `Severity, Area, Item, Detail`, the same shape as `inspect_findings.csv` |
| `universe_summary.csv` | One row per pair: `Name, SourceId, TargetId, Objects, High, Review, Info, Error` |

With `--pairs`, the per-object files gain `SourceUniverse` and `TargetUniverse` columns.

Exit code 1 when there is any High finding, as the other stages do.

### Files

| File | Change |
|---|---|
| `src/WebiSourceInventory/UniverseOutline.cs` | New. Records (`UniverseObject`, `UniverseOutline`), `RaylightXml`-style pure parser, `UniverseOutlineComparer` (pure). |
| `src/WebiSourceInventory/UniverseCommand.cs` | New. Argument parsing, logon, two GETs, CSV output. Copy the structure of `InspectCommand.cs`. |
| `src/WebiSourceInventory/RaylightClient.cs` | Add `GetUniverseXmlAsync(int universeId, CancellationToken ct)`. |
| `src/WebiSourceInventory/Program.cs` | Dispatch `universe`; add a usage line. |
| `tests/WebiSourceInventory.Tests/UniverseOutlineTests.cs` | New. See below. |
| `src/WebiSourceInventory/README.md` | New section; add the command to the stage table. |

### Tests (no server needed)

- Parser: nested folders; an attribute nested under a dimension; a measure with an aggregation function;
  a filter with no data type; a namespace on the root.
- Comparer: identical outlines give no findings; each row of the findings table above has one test;
  an object moved to another folder is reported once as "moved", not as "missing" plus "added";
  matching by ID wins over matching by path.
- Pairs file: parsing; a pair that fails is reported and the next pair still runs.

### Done when

- `dotnet test` passes with the new tests.
- Run against the real Oracle and Snowflake universes, the objects marked missing match what stage 0's
  `mappings.csv` reports as `Not found` for documents on that universe.

## 8. Part C: universe extractor (Java)

### Purpose and limits

One command-line program. Input: a BI server, a user, one or more universe IDs or repository paths, or
`--pairs universe_pairs.csv` to extract both sides of every pair in one logon (about 200 universes).
Skip universes whose JSON file already exists unless `--force` is given, so a long run can be restarted.
Output: one JSON file per universe. It does not compare, does not modify anything on the server, and does
not connect to Oracle or Snowflake.

### Location and build

```
tools/universe-extractor/
  src/UniverseExtractor.java     one source file to start with
  build.cmd                      javac against the jars in BOBJ_HOME
  run.cmd                        sets PATH, classpath and the JVM argument, then runs
  README.md                      set-up, usage, troubleshooting
```

- No Maven or Gradle: the SAP jars are not in any public repository, so a build tool adds nothing.
- `build.cmd` and `run.cmd` take the install location from a `BOBJ_HOME` environment variable.
- **Never commit SAP's jars, samples or javadoc.** Add `tools/universe-extractor/lib/` and `*.jar` to
  `.gitignore` before the first build.
- JSON is written by hand (a small escaping function), so there is no third-party dependency.

`run.cmd` in outline:

```bat
set PATH=%BOBJ_HOME%\win64_x64;%PATH%
set CP=build;%BOBJ_HOME%\SL SDK\java\sl_sdk.jar;%BOBJ_HOME%\java\lib\*
java -Dbusinessobjects.connectivity.directory="%BOBJ_HOME%\dataAccess\connectionServer" -cp "%CP%" UniverseExtractor %*
```

Usage:

```bat
set BO_PASSWORD=...
run.cmd --cms SERVER:6400 --user NAME --auth secEnterprise --universe "/Universes/Sales/Sales Oracle.unx" --out ..\..\out\universes
```

The password comes from `BO_PASSWORD` or a console prompt, never an argument, as in the C# tool.

### Step C1: confirm the SDK's API before writing code

The class and method names below are from the SDK's 4.1 documentation and from SAP community examples.
**Treat them as expected, not confirmed.** First:

1. Unpack `SL SDK\SDK Samples\com.sap.sl.sdk.authoring.samples.source.jar` somewhere outside the repository
   and read the samples that retrieve a universe and walk a business layer.
2. Build and run one sample unchanged against the server. This proves the environment (section 5) before
   any of our code is involved.
3. List what is really there: `jar tf sl_sdk.jar | findstr businesslayer` and
   `javap -cp sl_sdk.jar com.sap.sl.sdk.authoring.businesslayer.RelationalBusinessLayer`. Do the same for
   the data foundation package.
4. Correct the table below, in this file, before writing the extractor.

### Expected API

| Task | Expected call |
|---|---|
| Log on | `CrystalEnterprise.getSessionMgr().logon(user, password, cms, auth)` gives an `IEnterpriseSession` |
| Create the SDK context | `SlContext context = SlContext.create();` then attach the session: `context.getService(CmsSessionService.class).setSession(enterpriseSession)` |
| Download a universe | `String blxPath = context.getService(CmsResourceService.class).retrieveUniverse(universeCmsPath, localFolder, true);` |
| Load the business layer | `RelationalBusinessLayer bl = (RelationalBusinessLayer) context.getService(LocalResourceService.class).load(blxPath);` |
| Walk folders and objects | `bl.getRootFolder()`, then children; kinds `Folder`, `Dimension`, `Measure`, `Attribute`, `Filter` |
| Object SQL | The object's binding: `((RelationalBinding) item.getBinding()).getSelect()` and `.getWhere()` |
| Load the data foundation | `bl.getDataFoundationPath()`, then `LocalResourceService.load(...)` gives a `DataFoundation` |
| Tables | `dataFoundation.getTables()`; kinds `DatabaseTable`, `AliasTable`, `DerivedTable` (`getExpression()` for its SQL) |
| Joins | `dataFoundation.getJoins()`; `SQLJoin.getExpression()`, `getCardinality()`, `getOuterType()` |
| Contexts | `dataFoundation.getContexts()`; included and excluded joins |
| Clean up | `context.close()` and `enterpriseSession.logoff()` in a `finally` block |

Retrieve into a temporary folder and delete it afterwards: the downloaded `.blx`, `.dfx` and `.cnx` files
are the universe itself.

### Output: `out/universes/<name>.universe.json`

Keep this shape stable; Part D reads it. Omit a field the SDK does not provide; do not invent a value.

```json
{
  "schemaVersion": 1,
  "extractedUtc": "2026-12-18T23:00:00Z",
  "universe": {
    "cmsPath": "/Universes/Sales/Sales Oracle.unx",
    "name": "Sales Oracle",
    "id": 9100,
    "cuid": "AftJgs7F...",
    "connection": "Sales Oracle connection",
    "queryLimits": { "maxRows": 90000, "maxTimeSeconds": 300 }
  },
  "businessLayer": {
    "items": [
      {
        "path": "Geography\\Country",
        "name": "Country",
        "kind": "Dimension",
        "id": "DO84",
        "dataType": "String",
        "state": "Active",
        "description": "",
        "select": "COUNTRY.COUNTRY_NAME",
        "where": "",
        "aggregation": "",
        "listOfValues": "Country LOV"
      }
    ],
    "listsOfValues": [ { "name": "Country LOV", "kind": "Sql", "sql": "SELECT ..." } ],
    "parameters":    [ { "name": "Year", "promptText": "Enter year", "dataType": "Numeric", "multiple": false } ]
  },
  "dataFoundation": {
    "tables": [
      { "name": "COUNTRY", "kind": "Table",   "qualifier": "", "owner": "SALES" },
      { "name": "C2",      "kind": "Alias",   "aliasOf": "COUNTRY" },
      { "name": "TOP_CUSTOMERS", "kind": "Derived", "sql": "SELECT ... WHERE ROWNUM <= 10" }
    ],
    "joins": [
      { "expression": "ORDERS.CUST_ID=CUSTOMER.CUST_ID", "cardinality": "N-1", "outer": "None", "shortcut": false }
    ],
    "contexts": [ { "name": "Sales", "includedJoins": ["ORDERS.CUST_ID=CUSTOMER.CUST_ID"], "excludedJoins": [] } ],
    "sqlParameters": { "ANSI92": "No" }
  }
}
```

- `path` uses the folder names joined by a backslash, then the object name. Part D maps it to the REST
  outline path where needed.
- Items appear in business-layer order, folders included (`"kind": "Folder"`), so the file diffs well.
- Write UTF-8 without a byte order mark.

### Done when

- Running it for the Oracle universe and the Snowflake universe produces two files.
- Spot check five objects, one derived table and three joins against the Information Design Tool.
- A second run of the same universe gives a byte-identical file apart from `extractedUtc`.

## 9. Part D: full comparison (C#)

### Command

```bash
dotnet run -- universe --source-file out/universes/Sales_Oracle.universe.json --target-file out/universes/Sales_Snowflake.universe.json --name-map names.csv --mappings out/mappings.csv
dotnet run -- universe --pairs universe_pairs.csv --universe-dir out/universes --name-map names.csv --mappings out/mappings.csv
```

No server needed. `--source-file`/`--target-file` and `--source-universe-id`/`--target-universe-id`
(Part B) are alternative inputs to the same command; the file form adds the checks below.

### SQL comparison

Oracle and Snowflake SQL are expected to differ, so comparing raw text would flag everything.
Before comparing two pieces of SQL:

1. Collapse whitespace; ignore letter case outside string literals.
2. Apply `--name-map`: a two-column CSV of qualifier replacements, for example `SALES.` to
   `ANALYTICS.SALES.`, applied to the source side.
3. Compare. Equal after this is `Same`.

For SQL that is still different, and for all target SQL regardless, run the existing `OracleSqlScanner`
on the **target** text.

### Findings (in addition to Part B's, which apply to the JSON too)

| Finding | Severity |
|---|---|
| Target object, derived table, list of values or join uses syntax Snowflake does not accept (`OracleSqlScanner`, "unsupported" class) | High |
| Join in the source with no counterpart in the target | High |
| Join cardinality or outer type differs | High |
| Context missing, or its joins differ | High |
| Table, alias or derived table missing in the target | High |
| Object SELECT or WHERE differs after normalisation | Review, with both texts |
| Derived table or list-of-values SQL differs after normalisation | Review, with both texts |
| Target SQL has syntax to check (`OracleSqlScanner`, "check" class: `\|\|`, `''`, `(+)`, `CONNECT BY`, format models) | Review |
| SQL parameter differs (for example `ANSI92`) | Review |
| Object state differs (active, hidden, deprecated) | Review |
| Prompt text, data type or multiplicity differs | Review |

Match joins by their normalised expression. Match tables by name after the name map.

### Which documents are affected

With `--mappings out/mappings.csv` (written by stage 0) and `dataproviders.csv` in the same folder, add a
`Documents` column to every object-level finding: the documents whose dictionaries use that object.
The join key is the universe object ID: the dictionary's `dataSourceObjectId` is the outline ID with a
data-source prefix (`DS0.DO84` and `DO84`). Check this in Part A, item A7. If it does not hold, join on
object name and folder path.

### Output

| File | Contents |
|---|---|
| `universe_objects.csv` | As Part B, plus `SourceSelect, TargetSelect, SourceWhere, TargetWhere, SqlResult, OracleSyntaxInTarget, Documents` |
| `universe_foundation.csv` | Tables, joins and contexts side by side with a `Result` column |
| `universe_findings.csv` | As Part B, plus a `Documents` column |
| `universe_sql/` | `<object path>.source.sql` and `.target.sql` for every pair that differs, for a diff tool |

All of these hold table names and SQL. They stay under `out/`, which git ignores.

### Files

| File | Change |
|---|---|
| `src/WebiSourceInventory/UniverseDump.cs` | New. Records for the JSON, read with `System.Text.Json` (in the framework; no package needed). |
| `src/WebiSourceInventory/UniverseCompare.cs` | New. `SqlNormaliser`, `UniverseComparer` (pure). |
| `src/WebiSourceInventory/UniverseCommand.cs` | Extend: file inputs, name map, document join, new outputs. |
| `tests/WebiSourceInventory.Tests/UniverseCompareTests.cs` | New. |
| `src/WebiSourceInventory/README.md` | Extend the section from Part B. |

### Tests (no server needed)

- `SqlNormaliser`: whitespace and case; a literal is left alone; the name map applies only to qualifiers.
- One test per row of the findings table, each from two small hand-written JSON documents.
- Unknown or missing JSON fields do not fail the read (`schemaVersion` 1 with fields omitted).
- The document join: an object used by two documents lists both; an unused object lists none.

### Done when

- `dotnet test` passes.
- On the real pair of universes, every High finding has been looked at in the Information Design Tool and
  is either a real problem or a rule to refine (with a test).

## 10. Rules for whoever continues this

Code:

- `src/WebiSourceInventory` has no NuGet dependencies and builds with warnings as errors. Keep both.
- Parsers and comparers are pure static classes with tests; commands do the I/O. Follow that split.
- Anything that changes the server is a dry run unless `--apply` is given. Parts P, B and D only read.
- The originals and the `_SF` documents are never modified, saved or refreshed in place; only scratch copies are.
- CSV goes through `Cli.WriteCsv`, which guards against spreadsheet formula injection.
- Passwords come from `BO_PASSWORD` or a prompt, never from an argument or a file.
- Update the README in the same commit as the behaviour.

This repository is public:

- No SAP jars, samples, javadoc or guides. No universe files (`.unx`, `.blx`, `.dfx`, `.cnx`).
- Nothing under `out/`. No server names, document names, table names, SQL or screenshots from a real system,
  in code, tests, commit messages or issues. Test data is invented.
- No credentials and no organisation-internal names.

## 11. Picking this up with an AI assistant

Open the repository folder and say which step of section 4 you are on. Useful things to paste:

- the exact command and its full console output when something fails;
- the first 30 lines of an output file that looks wrong, with real names replaced;
- for Part C, the output of the `javap` commands in step C1.

The assistant cannot see the server or the Client Tools. It can only work from what is pasted.

## 12. Answered questions

Answered in December 2026; see section 0. Copied universes, one-to-one, same names, about 100 pairs and
thousands of documents. Still to find out on the real system: whether the Snowflake data foundation is
single-source and uses ANSI-92 joins (it decides how joins are written and matched in Part D).

Universe names do not use the `_SF` suffix, so universe pairs are derived from the document pairs
(section 7, Pairs file).

Answered later the same day: the project only compares. Documents are paired by name, `report1` with
`report1_SF`; nothing is migrated (section 0).
