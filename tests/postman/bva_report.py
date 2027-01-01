"""Sanitized, append-only Core BVA run exports. Keep raw Newman data in memory."""

from collections import Counter, defaultdict
import csv
from datetime import datetime, timezone
from hashlib import sha256
import json
import math
from pathlib import Path
import re
from uuid import uuid4
from xml.sax.saxutils import escape
from zipfile import ZIP_DEFLATED, ZipFile

STATES = ("PASS", "FAIL", "BLOCKED", "SKIPPED", "NOT RUN")
DESIGN = Path(__file__).resolve().parents[1] / "design"


def validate_previous(report, rows):
    known = {r["Case ID"] for r in rows}
    ids = [r["case"] for r in report["cases"]]
    if (report.get("format") != "livingdocs-bva-1" or not ids or len(set(ids)) != len(ids)
            or not set(ids) <= known or any(r["status"] not in STATES for r in report["cases"])
            or not re.fullmatch("[a-f0-9]{32}", report["run"])):
        raise ValueError("Invalid prior run")


def build(rows, outcomes, values, source, previous, matrix):
    def safe(key, rule):
        v = values.get(key, "")
        return v if re.fullmatch(rule, v) else ""

    run = uuid4().hex
    mode = safe("bvaMode", "READ|REGRESSION") or ("DESIGN" if source == "DESIGN" else "SINGLE")
    history = []
    if previous:
        selected = {r["Case ID"] for r in rows}
        for event in previous["history"]:
            if (event["case"] in selected and event["status"] in STATES
                    and re.fullmatch("[a-f0-9]{32}", event["run"])
                    and re.fullmatch("[a-f0-9]{40}|", event["sha"])):
                history.append({k: event[k] for k in ("case", "status", "run", "sha")})
    sha = safe("bvaSha", "[a-f0-9]{40}")
    cases = []
    first = set()
    for row in rows:
        tc = row["Case ID"]
        result = outcomes.get(tc, {})
        status = result.get("status", "NOT RUN" if source == "DESIGN" else "BLOCKED")
        tags = row["All target tags"].split()
        passed = tags if status == "PASS" else []
        actual = result.get("http")
        assertions = result.get("assertions", {})
        record = dict(case=tc, operation=row["Operation"], method=row["Method"], actor=row["Actor"],
                      control="TC-" + row["Nominal ID"], field=row["Changed field"], position=row["Position"],
                      measurements=json.loads(row["Value vector"]), targets=tags, status=status,
                      expected=int(row["Expected HTTP"]), expectedCode=row["Expected code"], http=actual,
                      assertions={row[k]: assertions.get(row[k], "NOT RUN")
                                  for k in ("Before send", "After response")},
                      reason=result.get("reason", ""), requirements=row["Inherited requirement candidates"],
                      passedTags=passed, newPassed=[tag for tag in passed if tag not in first],
                      evidence="BATCH WRITE" if mode == "REGRESSION" and row["Method"] == "POST" else "STATIC")
        first.update(passed)
        cases.append(record)
        history.append(dict(run=run, sha=sha, case=tc, status=status))
    counts = Counter(c["status"] for c in cases)
    return dict(format="livingdocs-bva-1", run=run, utc=datetime.now(timezone.utc).isoformat(timespec="seconds"),
                source=source, mode=mode, sha=sha, fixture=safe("bvaFixture", "[a-f0-9]{32}"),
                writeKey=safe("bvaRunKey", "[a-f0-9]{8}") if mode == "REGRESSION" else "",
                profile=safe("bvaProfile", "core-default-100"), matrix=sha256(matrix.read_bytes()).hexdigest(),
                previous=previous["run"] if previous else "", totals={s: counts[s] for s in STATES},
                cases=cases, history=history)


def coverage(report, filename):
    mapped = defaultdict(list)
    for c in report["cases"]:
        for tag in c["targets"]:
            mapped[tag].append(c["status"])
    rows = [["Tag", "Operation", "Input", "Condition", "HTTP design", "Selected",
             "Evaluated", "Passed", "Failed", "Coverage"]]
    with (DESIGN / filename).open(encoding="utf-8", newline="") as f:
        for row in csv.DictReader(f):
            tag = row["Tag"]
            total = int(row["Unique cases"])
            status = mapped[tag]
            passed, failed = status.count("PASS"), status.count("FAIL")
            label = ("OUTSIDE HTTP" if not total else "UNSELECTED" if not status else
                     "FULL" if passed == total else "PARTIAL" if passed else
                     "FAIL" if failed else "GAP")
            condition = row["Condition"] if "Condition" in row else row["Position"] + " / " + row["Value"]
            rows.append([tag, row["Operation"], row["Field"], condition, total, len(status),
                         passed + failed, passed, failed, label])
    return rows


def sheets(report):
    totals = report["totals"]
    cases = report["cases"]
    evaluated = totals["PASS"] + totals["FAIL"]
    summary = [["LivingDocs Core", "Run summary"], ["Source", report["source"]], ["Mode", report["mode"]],
               ["Run ID", report["run"]], ["Generated UTC", report["utc"]], ["Candidate SHA", report["sha"]],
               ["Profile", report["profile"]], ["Fixture", report["fixture"]], ["Retest of", report["previous"]],
               ["Design SHA-256", report["matrix"]], ["Selected", len(cases)], *map(list, totals.items()),
               ["Evaluated / selected", f"{evaluated / len(cases):.2%}"],
               ["Pass / evaluated", f"{totals['PASS'] / evaluated:.2%}" if evaluated else "N/A"],
               ["Scope", "HTTP assertions only. Check persistence and audit separately."],
               ["Write evidence", "Batch writes are regression only. They do not certify strict OVAT."]]
    for prefix in "VXB":
        selected = {t for c in cases for t in c["targets"] if t.startswith(prefix)}
        passed = {t for c in cases for t in c["passedTags"] if t.startswith(prefix)}
        summary.append([prefix + " tags with a pass / selected", f"{len(passed)} / {len(selected)}"])
    detail = [["Case ID", "Status", "Expected", "Actual", "Expected code", "Operation", "Field", "Position",
               "Input check", "Result check", "Reason", "Control", "Evidence", "Targets", "New passed tags",
               "Measurements", "Role or scope"]]
    defects = [["Local reference", "Case ID", "Status", "Observed HTTP", "Expected HTTP", "Reason",
                "Issue", "Fix SHA", "Owner decision"]]
    trace = [["Requirement candidate", "Operation", "Case ID", "Input assertion", "Response assertion",
              "Targets", "Passed tags", "Status"]]
    for c in cases:
        detail.append([c["case"], c["status"], c["expected"], c["http"], c["expectedCode"], c["operation"],
                       c["field"], c["position"], *c["assertions"].values(), c["reason"], c["control"],
                       c["evidence"], " ".join(c["targets"]), " ".join(c["newPassed"]),
                       json.dumps(c["measurements"]), c["actor"]])
        if c["status"] in ("FAIL", "BLOCKED"):
            defects.append([report["run"][:8] + "/" + c["case"], c["case"], c["status"], c["http"],
                            c["expected"], c["reason"], "", "", "Triage required"])
        for requirement in c["requirements"].split() or ["UNLINKED"]:
            trace.append([requirement, c["operation"], c["case"], *c["assertions"],
                          " ".join(c["targets"]), " ".join(c["passedTags"]), c["status"]])
    history = [["Case ID", "Run ID", "Candidate SHA", "Prior result", "Result"]]
    last = {}
    for event in report["history"]:
        tc = event["case"]
        history.append([tc, event["run"], event["sha"], last.get(tc, ""), event["status"]])
        last[tc] = event["status"]
    return {"Summary": summary, "Execution": detail,
            "Partitions": coverage(report, "equivalence-partitions.csv"),
            "Boundaries": coverage(report, "core-boundaries.csv"), "Defects": defects,
            "Retests": history, "Traceability": trace}


def workbook(path, tables):
    """Small static OOXML export using inline strings. No external links or executable formulas."""
    main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    package = "http://schemas.openxmlformats.org/package/2006/relationships"
    mime = "application/vnd.openxmlformats-officedocument.spreadsheetml."
    files = {"workbook": "sheet.main", "styles": "styles"}
    links, names = [], []
    with ZipFile(path, "x", ZIP_DEFLATED) as z:
        for index, (name, rows) in enumerate(tables.items(), 1):
            target = f"worksheets/sheet{index}"
            files[target] = "worksheet"
            names.append(f'<sheet name="{name}" sheetId="{index}" r:id="rId{index}"/>')
            links.append(f'<Relationship Id="rId{index}" Type="{rel}/worksheet" Target="{target}.xml"/>')
            widths = [min(76, max(14, max(len(str(x or "")) for x in column) + 4)) for column in zip(*rows)]
            cols = "".join(f'<col min="{i}" max="{i}" width="{w}" customWidth="1"/>'
                           for i, w in enumerate(widths, 1))
            lines = []
            for n, row in enumerate(rows, 1):
                cells, height = [], 1
                for col, v in enumerate(row):
                    addr = chr(65 + col) + str(n)
                    style = 1 if n == 1 else 2 if v in ("PASS", "FULL") else 3 if v in ("FAIL", "BLOCKED") else 0
                    if isinstance(v, int):
                        cells.append(f'<c r="{addr}"><v>{v}</v></c>')
                    else:
                        s = str(v or "")
                        height = max(height, math.ceil(len(s) / (widths[col] - 5)))
                        cells.append(f'<c r="{addr}" s="{style}" t="inlineStr"><is><t>{escape(s)}</t></is></c>')
                lines.append(f'<row r="{n}" ht="{min(400, 17 * height + 8)}" customHeight="1">{"".join(cells)}</row>')
            end = chr(64 + len(widths)) + str(len(rows))
            filters = "" if name == "Summary" else f'<autoFilter ref="A1:{end}"/>'
            z.writestr(f"xl/{target}.xml", f'<worksheet xmlns="{main}"><sheetViews><sheetView workbookViewId="0" '
                       'showGridLines="0"><pane ySplit="1" topLeftCell="A2" state="frozen"/></sheetView></sheetViews>'
                       f'<cols>{cols}</cols><sheetData>{"".join(lines)}</sheetData>{filters}</worksheet>')
        links.append(f'<Relationship Id="styles" Type="{rel}/styles" Target="styles.xml"/>')
        z.writestr("xl/_rels/workbook.xml.rels", f'<Relationships xmlns="{package}">{"".join(links)}</Relationships>')
        z.writestr("_rels/.rels", f'<Relationships xmlns="{package}"><Relationship Id="doc" '
                   f'Type="{rel}/officeDocument" Target="xl/workbook.xml"/></Relationships>')
        z.writestr("xl/workbook.xml", f'<workbook xmlns="{main}" xmlns:r="{rel}"><sheets>{"".join(names)}</sheets></workbook>')
        overrides = "".join(f'<Override PartName="/xl/{k}.xml" ContentType="{mime}{v}+xml"/>' for k, v in files.items())
        z.writestr("[Content_Types].xml", '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                   f'<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>{overrides}</Types>')
        fills = "".join(f'<fill><patternFill patternType="solid"><fgColor rgb="FF{c}"/></patternFill></fill>'
                        for c in ("173554", "D6F5E8", "FFE2DC"))
        styles = "".join(f'<xf fontId="{int(i == 2)}" fillId="{i}" borderId="0" xfId="0" applyAlignment="1">'
                         '<alignment vertical="center" wrapText="1"/></xf>' for i in (0, 2, 3, 4))
        z.writestr("xl/styles.xml", f'<styleSheet xmlns="{main}"><fonts count="2">'
                   '<font><sz val="10"/><name val="Calibri"/></font><font><b/><sz val="11"/><color rgb="FFFFFFFF"/>'
                   '<name val="Calibri"/></font></fonts><fills count="5"><fill><patternFill patternType="none"/></fill>'
                   f'<fill><patternFill patternType="gray125"/></fill>{fills}</fills><borders count="1"><border/></borders>'
                   f'<cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="4">{styles}</cellXfs>'
                   '<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>')


def save(report, parent):
    directory = parent / report["run"]
    directory.mkdir(mode=0o700, parents=True, exist_ok=False)
    with (directory / "report.json").open("x", encoding="utf-8") as f:
        json.dump(report, f, indent=2)
    tables = sheets(report)
    for name, rows in tables.items():
        with (directory / (name + ".csv")).open("x", encoding="utf-8-sig", newline="") as f:
            writer = csv.writer(f)
            for row in rows:
                writer.writerow(["'" + v if isinstance(v, str) and v.startswith(("=", "+", "-", "@"))
                                 else v for v in row])
    workbook(directory / "Core-BVA.xlsx", tables)
    return directory
