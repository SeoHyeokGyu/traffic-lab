"""JaCoCo XML 을 모아 실행 요약, PR 댓글용 수치, 배지 JSON 을 만든다. ci.yml 의 backend job 이 부른다.

사용: coverage_report.py <출력 폴더>
"""

import glob
import json
import os
import sys
import xml.etree.ElementTree as ET

REPORT_PATH = "/build/reports/jacoco/test/jacocoTestReport.xml"
COUNTER_TYPES = ("LINE", "BRANCH", "INSTRUCTION")
GREEN_PERCENT = 80.0
YELLOW_PERCENT = 60.0


def read_modules(root="."):
    """모듈마다 {"module": 경로, "LINE": [covered, missed], ...} 를 만든다."""
    modules = []
    for path in sorted(glob.glob("**" + REPORT_PATH, root_dir=root, recursive=True)):
        counts = {counter_type: [0, 0] for counter_type in COUNTER_TYPES}
        for counter in ET.parse(os.path.join(root, path)).getroot().findall("./counter"):
            if counter.get("type") in counts:
                counts[counter.get("type")] = [int(counter.get("covered", 0)), int(counter.get("missed", 0))]
        modules.append({"module": path.removesuffix(REPORT_PATH), **counts})
    return modules


def total(modules):
    return {t: [sum(m[t][i] for m in modules) for i in (0, 1)] for t in COUNTER_TYPES}


def cell(pair):
    covered, missed = pair
    lines = covered + missed
    return "-" if lines == 0 else f"{covered * 100.0 / lines:.1f}% ({covered}/{lines})"


def summary(modules):
    lines = [
        "### Backend Test Coverage (JaCoCo)",
        "",
        "| Module | Line | Branch | Instruction |",
        "| --- | ---: | ---: | ---: |",
    ]
    lines += [f"| `{m['module']}` | " + " | ".join(cell(m[t]) for t in COUNTER_TYPES) + " |" for m in modules]
    totals = total(modules)
    lines.append("| **Total** | " + " | ".join(f"**{cell(totals[t])}**" for t in COUNTER_TYPES) + " |")
    return "\n".join(lines) + "\n"


def badge(label, pair):
    covered, missed = pair
    if covered + missed == 0:
        message, color = "N/A", "lightgrey"
    else:
        percent = covered * 100.0 / (covered + missed)
        message = f"{percent:.1f}%"
        color = "brightgreen" if percent >= GREEN_PERCENT else ("yellow" if percent >= YELLOW_PERCENT else "red")
    return {"schemaVersion": 1, "label": label, "message": message, "color": color}


def write_json(path, value):
    with open(path, "w", encoding="utf-8") as f:
        json.dump(value, f)


def main():
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    modules = read_modules()
    totals = total(modules)
    write_json(os.path.join(out, "modules.json"), modules)
    write_json(os.path.join(out, "coverage-line.json"), badge("Line Coverage", totals["LINE"]))
    write_json(os.path.join(out, "coverage-branch.json"), badge("Branch Coverage", totals["BRANCH"]))
    with open(os.environ.get("GITHUB_STEP_SUMMARY") or "/dev/stdout", "a", encoding="utf-8") as f:
        f.write(summary(modules))


if __name__ == "__main__":
    main()
