# WebiSourceInventory

Compares each Web Intelligence document built on an Oracle universe with its Snowflake version, through the
BI platform's Raylight REST API: how the two render side by side, every difference in data, displayed values,
layout, colours, charts and SQL, and a suggested fix for each. Pairs are found by name: `report1` (Oracle) and
`report1_SF` (Snowflake). Neither document is ever changed; `verify` refreshes copies of both.

**Compare-only workflow:** `pair`, then `inspect`, then `verify`. Stages 0 to 2 (inventory, clone, remap) are
from an earlier migration workflow; they still work but are not needed when the `_SF` documents already exist.

**Status of the latest additions.** The checks added to stages 4 and 5 in December 2026 (generated and
free-hand SQL, query definitions, layout and cell formulas, merged dimensions, input controls, report filters,
palette colours, displayed cell values, chart images, PDF) have only been exercised against a local stub server
built from the examples in the REST guide. See [Unverified](#unverified) before relying on them.

## Scope

- Stage 2 moves only **UNX** data providers. Free-hand SQL, UNV, Excel and other providers are listed but left alone.
- Free-hand SQL is **checked, not converted**: stage 4 shows each statement, says whether it still runs on the
  original connection and lists the Oracle syntax in it; stage 5 compares its rows. Rewriting it is manual.
- Written against SAP's "Business Intelligence Platform RESTful Web Service Developer Guide for Web
  Intelligence and the BI Semantic Layer", 4.3 SP2 (`sbo43sp2_webi_restws_dg_en.pdf` on help.sap.com).
  Section numbers below refer to it.
- Targets `net8.0`. `dotnet run` needs a .NET SDK (8 or later) and the .NET 8 runtime. No NuGet dependencies.
- The commands below are run from this folder, `src/WebiSourceInventory`.

## The stages

| Stage | Command | What it does | Changes on the server |
|---|---|---|---|
| P | `pair` | Pairs each Oracle document with its `_SF` Snowflake version by name | None |
| 0 | *(none)* | Inventory: lists providers, proposes the object mapping, rates colour risk, classifies each document | None |
| 1 | `clone` | Copies Auto and Manual documents into a migration folder | Creates copies (`--apply`) |
| 2 | `remap` | Repoints the UNX providers of the Auto clones and saves them | Modifies clones (`--apply`) |
| 4 | `inspect` | Compares each pair without running it: structure, formulas, SQL; suggests fixes | None |
| 5 | `verify` | Refreshes copies of both documents of each pair, compares data, displayed values, colours, charts, PDF; suggests fixes | Creates scratch copies; runs queries (`--apply`) |

There is no stage 3. It was planned for rewriting free-hand SQL, which is out of scope.

Stages 1, 2 and 5 are **dry runs unless `--apply` is given**. `pair` and stages 0 and 4 only read.

`inspect` and `verify` read their pairs from `--pairs` (default: `document_pairs.csv` in `--out` if it exists,
otherwise stage 2's `remap_results.csv`). In their output, *original* and *baseline* mean the Oracle side and
*clone* means the Snowflake side.

## Pair: find the Oracle and Snowflake versions

```bash
dotnet run -- pair --base-url http://SERVER:6405/biprws --user NAME [--suffix _SF] [--folder-ids ID,ID]
```

Lists the documents (only those directly in `--folder-ids`, if given) and pairs `X` with `X` + suffix. Names
must match exactly. Read-only.

| File | Contents |
|---|---|
| `document_pairs.csv` | `SourceId, CloneId, Status (Paired), SourceName, TargetName, SourceFolderId, TargetFolderId` |
| `unpaired.csv` | Every document not paired, with a reason: `NoSnowflakeVersion`, `NoOracleVersion`, `NearMatch` (a name that differs only in letter case or surrounding spaces; never paired automatically), `DuplicateName` (two documents with the same name, so the pair is ambiguous) |

`document_pairs.csv` can be edited by hand: delete rows to compare fewer documents, or add a pair the names
did not find.

## Common options

| Option | Meaning |
|---|---|
| `--base-url` | BI REST root, for example `http://SERVER:6405/biprws` |
| `--user` | BI user name |
| `--auth` | Authentication type. Default `secEnterprise` |
| `--out` | Folder for all CSV output and the files that link the stages. Default `out` |

The password is read from the `BO_PASSWORD` environment variable, or prompted for with masked input.
It is never accepted as a command-line argument. Use the same `--out` folder for every stage of a run.

## Stage 0: inventory

```bash
dotnet run -- --base-url http://SERVER:6405/biprws --user NAME --target-datasource-id SNOWFLAKE_UNX_ID --source-datasource-ids ORACLE_UNX_ID --doc-ids-file ids.txt
```

- `--target-datasource-id`: the Snowflake universe to propose mappings against.
- `--source-datasource-ids`: the Oracle universe IDs, comma-separated. Omitted: every UNX provider is in scope.
- `--doc-ids-file`: one document ID per line. Omitted: every document the user can see.

Output:

| File | Contents |
|---|---|
| `documents.csv` | One row per document: readiness, reason, mapping counts, colour-risk counts, error |
| `dataproviders.csv` | Every provider, its type, and whether it is in scope |
| `mappings.csv` | Every proposed object mapping with its status (`Ok`, `Ambiguous`, `Not found`) |
| `colour_risks.csv` | Every alerter rule and custom palette, with a risk rating |

Readiness (`ReadinessClassifier.cs`):

| Readiness | When |
|---|---|
| Auto | Every in-scope mapping is `Ok` and there is no High colour risk |
| Manual | Any `Not found` or `Ambiguous` mapping, a provider with no mappings, or a High colour risk |
| OutOfScope | No UNX provider on a source universe |
| Error | The inventory failed for this document |

A `Not found` mapping is destructive if applied: the object is removed from the document (guide 6.6.1).

Colour risk (`ColourRiskReport.cs`): **High** when an alerter condition's operand has leading or trailing
spaces, a formula rule compares against a literal with trailing spaces, or the alerter's object maps
`Ambiguous` or `Not found`. **Review** for other string comparisons,
formula rules and conditions on variables. Only High blocks Auto. If the alerter endpoint returns 404 the
document keeps its readiness and is flagged `AlertersInspected = N`.

## Stage 1: clone

```bash
dotnet run -- clone --base-url http://SERVER:6405/biprws --user NAME --documents-csv out/documents.csv --target-folder-id FOLDER_ID --name-suffix " (SF)"
```

Copies every `Auto` and `Manual` document from `documents.csv` into the target folder with
`POST /documents?sourceId=` (guide 8.1.6). `OutOfScope` and `Error` rows are skipped.

- `--target-folder-id` is required, so copies never land beside the originals.
- Each copy is appended to `clone_map.csv` as soon as it succeeds. Sources already listed there are skipped,
  so a re-run is safe. **Deleting `clone_map.csv` removes that protection** and a re-run creates second copies.

## Stage 2: remap

```bash
dotnet run -- remap --base-url http://SERVER:6405/biprws --user NAME --documents-csv out/documents.csv --target-datasource-id SNOWFLAKE_UNX_ID --source-datasource-ids ORACLE_UNX_ID
```

Processes only clones whose source document is `Auto`. For each one:

1. Finds the UNX providers on the source universes. Skips if there are none, or if they span more than one source universe.
2. Re-fetches the proposed mapping on the clone. Skips unless every mapping is still `Ok`.
3. With `--apply`: POSTs that exact mapping for all providers in one call (guide 8.6.7.3).
4. Re-reads the providers. Saves only if none is still on a source universe and the target is in use.
5. Closes the clone and appends the outcome to `remap_results.csv`.

Outcomes: `Remapped`, `Skipped`, `Failed`. `Remapped` clones are skipped on later runs; `Failed` ones are
retried. The clone is **not refreshed**: it still holds the data it was copied with.

## Stage 4: inspect

```bash
dotnet run -- inspect --base-url http://SERVER:6405/biprws --user NAME --deep --char-objects-file char_objects.txt
```

Reads the same snapshot from the original and from each `Remapped` clone, then reports the differences.
Nothing is changed or patched.

| Area | High | Review |
|---|---|---|
| Objects | Dropped, or data type/qualification changed | |
| Variables | Missing, formula changed, type changed | Compares against a literal with trailing spaces; uses a former CHAR object |
| Alerters | Missing, condition no longer bound, rules or colours changed | Colour depends on a former CHAR object |
| Palettes | | Missing, or colour count changed |
| Reports, elements | Tab or element missing, element type changed | |
| Static colours (`--deep`) | An element's colour list differs | |
| Layout | A line of the report structure differs: a block, cell, position, size, sort, break, or any colour held there | Same lines in a different order |
| Formula | A cell's formula differs | |
| Sql | Custom SQL switched on or off; Oracle syntax Snowflake rejects in SQL that now runs on the new data source | Different number of statements, or combined differently; custom SQL (not regenerated, so read it) |
| FreeHandSql | Missing in the clone; moved to another connection but still holds Oracle syntax Snowflake rejects | Still on the original connection (not migrated), with the syntax to rewrite; moved, with syntax to check |
| Query | | Query definition differs: result objects, filters, prompts, query properties |
| Link | Merged dimensions differ: a link missing, or linking other objects | |
| InputControl | An input control of the document or a report tab differs | |
| Filter | A report tab's data filter differs | |
| Palette | A palette's colours (RGB or alpha) differ | Missing, or colour count changed |
| NotCompared | | *(Info)* The server refused one of the reads; the reason is given |

Layout, Formula, Query, Link, InputControl, Filter and Palette are compared as XML, one line per element.
Dictionary IDs such as `DP0.DO1` are replaced by `[provider].[object]` first, and universe identifiers are
left out of query definitions, so a repoint that only renumbers objects produces no finding.

**Oracle syntax** (`OracleSqlScanner.cs`) is found by pattern matching, with comments and string literals
ignored. It is a prompt to read the statement, not a verdict, and a clean result does not prove the SQL is valid.

| Snowflake does not accept it as written | It runs, but check the result |
|---|---|
| `ROWNUM`, `ROWID` | <code>&#124;&#124;</code>: a NULL operand makes the result NULL (Oracle treats it as empty) |
| `SYSDATE`, `SYSTIMESTAMP` without parentheses (and `SYSDATE()` is UTC) | `''`: an empty string is not NULL on Snowflake |
| `DBMS_...`, `UTL_...` packages, `SYS_CONTEXT`, `USERENV` | `(+)` outer joins, `CONNECT BY` |
| `WM_CONCAT`, `LENGTHB`, `SUBSTRB`, `INSTRB`, `NLSSORT` | `TO_CHAR`, `TO_DATE`, `TO_NUMBER`, `TO_TIMESTAMP` format models |
| `table@dblink` | |

`NVL`, `DECODE`, `DUAL` and `MINUS` are not flagged: Snowflake has them. Generated universe SQL is only checked
for the left column, and only when its provider is on a different data source from the original's.

- `--deep` fetches the style of every report element from both documents with `allInfo=true` (guide 8.4.2,
  available since 4.2 SP04): one request per report tab. It is the direct check that static colours survived.
- `--char-objects-file` lists object names (one per line) that were `CHAR` columns in Oracle. BO only
  knows them as String, so the tool cannot work this out itself.

Output:

| File | Contents |
|---|---|
| `inspect_summary.csv` | Verdict per pair, with both names: `Clean`, `Review`, `Problems`, `Error` |
| `inspect_findings.csv` | One row per finding, with a count and up to three sample lines, and a `Suggestion` (see below) |
| `inspect_details.csv` | Every line that exists on one side only, for Layout, Formula, Query, Link, InputControl, Filter, Palette |
| `inspect_sql.csv` | One row per statement: both data source IDs, the original's SQL, the clone's SQL, Oracle syntax found in the clone's |
| `inspect_sql/<sourceId>/` | `<provider>.original.sql` and `<provider>.clone.sql`, to open as a pair in a diff tool |
| `inspect_layout/<sourceId>/` | `<report>.original.xml` and `<report>.clone.xml`: the report structure as the server returned it |

The SQL files contain table and column names, and literals from query filters; handle them like the reports.

**Suggestions** (`Suggestions.cs`) are fixed advice per kind of finding, written next to it; the tool never
applies them. For SQL they name the Snowflake form of each Oracle construct found (for example `ROWNUM` to
`LIMIT` or `ROW_NUMBER()`, `(+)` to an ANSI outer join, `SYSDATE` to `CURRENT_DATE`). For displayed values in
`verify_cell_diffs.csv` the suggestion comes from the two values: trailing spaces only (former `CHAR`),
letter case, empty on one side (NULL handling), rounding (column precision), a time shift (time zone or
timestamp type), or a real difference to trace.

## Stage 5: verify

```bash
dotnet run -- verify --base-url http://SERVER:6405/biprws --user NAME --target-folder-id FOLDER_ID --pdf
```

For each pair:

1. Copies **both** documents into the target folder, a scratch folder (recorded in `baseline_map.csv`, one row
   per copied document, and reused on a re-run). Neither document of the pair is ever refreshed, because the
   guide is inconsistent on whether closing a refreshed document discards or keeps the change (8.1.10). The
   copies can be deleted once the run is reviewed.
2. Refreshes the two copies, answering each prompt or context with its previous value (8.10.2).
3. Downloads every UNX and free-hand SQL provider's rows from both (8.6.9) and compares them as unordered sets.
4. Exports every report tab as HTML from both (8.2.9.1), saves the files under `verify_html/`, and compares
   how often each colour is used.
5. Exports every report tab as CSV from both (plain text if the server refuses CSV) and compares the
   displayed values cell by cell, in display order. This is where variables, totals and breaks are checked.
6. Exports every chart as a PNG from both (8.4.12) and compares the image bytes.
7. With `--pdf`: exports every report tab as PDF from both and compares the page counts.
8. Writes `verify_html/<sourceId>/side_by_side.html`: the Oracle and Snowflake versions next to each other for
   each report tab, its PDF and its charts.
9. After the last pair, writes `verify_html/index.html`: every pair with its verdict, worst first, linking to
   its side-by-side page.

`verify_data.csv`, `verify_colours.csv`, `verify_cell_diffs.csv`, `verify_charts.csv` and `verify_pdf.csv`
each end with a `Suggestion` column.

Data results in `verify_data.csv`:

| Result | Meaning | Verdict |
|---|---|---|
| Identical | Same rows, in any order | Match |
| PaddingOnly | Same once trailing spaces are ignored: the CHAR to VARCHAR difference | Review |
| FormatOnly | Same once number formatting is also ignored (`1.0` and `1`) | Review |
| Different | Rows without a partner; counts and one sample row are given | Different |

`SameDataSource = Y` in `verify_data.csv` means both sides ran that provider on the same data source, so
matching rows say nothing about the migration. For a free-hand SQL provider that is a review item: it has
not been migrated yet.

Displayed values in `verify_cells.csv`, one row per report tab:

| Result | Meaning | Verdict |
|---|---|---|
| Identical | Same cells in the same order | Match |
| PaddingOnly | Same once trailing spaces are ignored | Review |
| OrderOnly | Same rows, displayed in a different order | Review |
| Different | Cells changed, or rows added or dropped | Different |
| NotCompared | The export failed on one side; the `Note` column says why | Review |

`verify_cell_diffs.csv` lists the differences, up to 200 per report tab (`DiffsTruncated = Y` when there were
more): `Cell` with row and column when both exports have the same number of rows, otherwise `BaselineOnly`
and `CloneOnly` rows. Row numbers are line numbers in the saved export files.

`verify_charts.csv` has one row per chart: `Identical` or `Differs` (review). `verify_pdf.csv` has one row
per report tab: `SamePageCount`, `PageCountDiffers` (review) or `PagesNotCounted` (review). The PDF check is
the page count only; the look is for a person to judge in `side_by_side.html`.

`verify_colours.csv` lists every colour whose usage count differs between the two exports, plus text and
prompt-answer differences. `verify_summary.csv` has one verdict per pair, with both names and both copy IDs: `Match`, `Review`, `Different`,
`NotCompared` (a refresh needed an answer with no previous value) or `Error`.

A refresh runs the document's real queries on Oracle and on Snowflake. The saved HTML, CSV, PNG and PDF files
contain report data; handle `verify_html/` like the reports themselves. Charts in the saved HTML are links back
to the server and stop loading once the session ends; the saved PNG files do not.

The comparison assumes both databases hold the same data when the two refreshes run.

## How the stages link

```
compare only:  pair  ->  document_pairs.csv  ->  stage 4 (inspect)
                                            \->  stage 5 (verify)  ->  baseline_map.csv, verify_html/index.html

migration:     stage 0  ->  documents.csv  ->  stage 1  ->  clone_map.csv  ->  stage 2  ->  remap_results.csv  ->  stages 4 and 5
```

`documents.csv` is the only place readiness is recorded. You can edit or filter it by hand before stage 1.

## Safety properties

- Both documents of a pair receive only GET requests, the close request that follows them, and the copy request.
  Refreshes happen on copies in the folder given to `verify`.
- Stage 2 modifies only document IDs listed as clones in `clone_map.csv`.
- Every document the tool opens is closed again in a `finally` block.
- CSV output guards against spreadsheet formula injection: values starting with `=`, `+`, `-` or `@` get a
  leading apostrophe, which is stripped again when the tool reads its own files.

## Unverified

These came from the guide or from assumptions, and need checking on the first real run:

- The logon response format on your server.
- Whether `GET /documents` returns every document with its name and `folderId` for your user. `pair` relies on
  it; a document it does not list shows up in neither file.
- Whether each `_SF` document was made from a copy of its Oracle document. Then element and block IDs match
  and stage 4's layout comparison lines up; if the `_SF` documents were rebuilt by hand, expect every layout
  line to differ (see the two ID items below).
- Whether a `.unx` provider's dictionary `dataSourceObjectId` equals the mapping's source ID. If not, the
  name columns in `mappings.csv` are blank and colour risks are not tied to mapping status.
- What a copy carries (security, schedules, instances). The guide does not say.
- Whether element IDs are the same in a copy. If not, stage 4 reports every element as missing.
- How the HTML export encodes colours. Stage 5 counts inline styles and CSS classes; if neither side yields
  any colours, the row says colours were not actually compared.
- Whether a copy keeps the block IDs (`bId`) of the report structure. If not, stage 4 reports every line of
  every layout as different, as with element IDs above.
- What the report structure (8.2.13) contains beyond blocks, cells and formulas. Sorts, breaks and colours
  are compared only if the server puts them there. The guide shows a minimal example.
- Whether the query plan (8.6.11) can be read for a query with prompts without answering them. If not, the
  SQL of that provider is reported as `NotCompared`.
- Whether a report tab exports as CSV (8.2.9.1) on your server, and with which quoting. The fallback is plain
  text, split on tabs. Open one saved pair to confirm rows and columns line up before trusting `verify_cells.csv`.
- Whether the same chart with the same data always renders to the same PNG bytes. If two charts that look
  the same are reported as `Differs`, treat the chart check as a prompt to look, nothing more.
- A chart inside a section is exported without a data path, so at most one instance of it is compared.
- Whether closing a modified document discards the change (8.1.10). If a retried `Failed` clone behaves
  oddly, clone that document again.

## Known gaps

- Charts are compared as whole images. A difference is reported, not explained.
- PDFs are not compared visually. Only the page count is.
- Free-hand SQL and custom SQL are not rewritten. The Oracle syntax scan matches patterns; it does not parse SQL.
- Displayed values are compared as formatted text. A number that differs beyond its displayed decimals is
  caught by the provider row comparison, not here.
- The prompt answers used are each document's previous ones. A prompt with no previous answer ends as `NotCompared`.
- Empty string and NULL are indistinguishable in the row download, so that difference is not detected.
- Formulas are tokenized (`WebiFormulaTokenizer.cs`) but not parsed. The only use of the tokens is to find
  compared literals with trailing spaces (`FormulaScanner.cs`, the rule a literal trimmer would use).
  The objects a formula uses are not resolved, and nothing is rewritten.
- The target folder ID is not validated before copying.
- The HTTP client and the five commands have no automated tests; they were only exercised against a stub server.

## Tests

`tests/WebiSourceInventory.Tests` (xUnit) covers the parts that need no server: the XML parsers, the CSV reader
and writer, the readiness and clone rules, the colour-risk rules, the stage 4 snapshot comparer, and the
stage 5 row and colour comparers. `StructureAndOutputTests.cs` covers the additions: the Oracle syntax scan,
the XML flattener and line comparison, the structural comparer, the displayed-value comparer, the PDF page
count and the side-by-side page.

From the repository root, where `WebiSourceInventory.sln` is:

```bash
dotnet test
```

## Suggested first run

Compare only (the `_SF` documents already exist):

1. `pair` with `--folder-ids` of one small folder. Read `unpaired.csv`, then cut `document_pairs.csv` down to
   two or three pairs.
2. Stage 4 with `--deep`. Open one pair from `inspect_layout/` in a diff tool. If an untouched report shows
   every line as different, IDs are not stable across documents; say so before using the Layout findings.
3. Stage 5 dry run, then `--apply --pdf` with an empty scratch folder. Open `verify_html/index.html` and one
   `side_by_side.html`, and check that the colour counts, cell differences, chart results and suggestions
   reflect what you see.

Migration workflow:

1. Stage 0 with a short `ids.txt`. Check that names appear in `mappings.csv` and `AlertersInspected` is `Y`.
2. Stage 1 dry run, then `--apply`. Open one copy by hand and check what it carried.
3. Stage 2 dry run, then `--apply` on those clones.
4. Stage 4 with `--deep`. Open one pair from `inspect_layout/` in a diff tool. If an untouched report shows
   every line as different, IDs are not stable across copies; say so before using the Layout findings.
5. Stage 5 dry run, then `--apply --pdf`. Open one `side_by_side.html` to confirm the colour counts, the
   cell differences and the chart results reflect what you see.
