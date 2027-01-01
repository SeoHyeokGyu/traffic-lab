"""바뀐 파일을 보고 테스트할 Gradle 모듈과 프런트엔드 테스트 여부를 정한다. ci.yml 의 changes job 이 부른다.

| 바뀐 경로 | 테스트할 것 |
| --- | --- |
| scenarios/<이름>/services/<서비스>/, scenarios/<이름>/load/ | 그 모듈과 그 모듈에 의존하는 모듈(load 는 load-runner) |
| platform/<서비스>/ 중 다른 모듈이 의존하지 않는 것 | 그 모듈 |
| docs/, infra/, frontend/, README.md | 없음(이 파일을 읽는 모듈이 있으면 그 모듈) |
| 그 밖의 모든 경로, 알 수 없는 모듈, 판정 중 오류, 비교 기준 없음 | 전부 |

의존 관계는 따로 적지 않고 빌드 파일과 소스에서 읽는다. 따라갈 수 없는 형태의 의존이 생기면 경고를 남기고 전부 테스트한다.
프런트엔드는 frontend/, 계약 원본, .github/ 중 하나가 바뀌었으면 테스트한다. 비교 기준이 없거나 판정 중 오류가 나도 테스트한다.

비교 기준은 PR 이면 base, main 이면 그 테스트 job(backend, frontend 를 따로 본다)이 성공한 마지막 main 실행의 커밋이다.
바로 앞 커밋과 비교하면 테스트가 실패했거나 아직 끝나지 않은 커밋 뒤에 다른 것만 바뀌었을 때 그 코드가 테스트 없이 배포된다.
job 이 건너뛰어진 실행은 앞선 실패를 가릴 수 있어 기준으로 쓰지 않는다.
"""

import functools
import json
import os
import posixpath
import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import quote

FULL_TASKS = "build jacocoTestReport"
UNTESTED_PATHS = ("docs/", "infra/", "frontend/", "README.md")
OPENAPI_DIR = "platform/scenario-contract/src/main/openapi/"
# 화면의 5.1 시작 값 테스트가 예시 manifest 를 읽는다.
FRONTEND_PATHS = ("frontend/", OPENAPI_DIR + "contract.yaml", OPENAPI_DIR + "examples/ticketing-manifest.json", ".github/")
MODULE_PATH = re.compile(r"(platform/[^/]+|scenarios/[^/]+/(?:load|services/[^/]+))/.")
MODULE_NAME = re.compile(r"(?::[A-Za-z0-9_-]+)+")
MODULE_CALL = re.compile(r"\bproject\(\s*(?:path\s*=\s*)?(?:\"(?P<name>[^\"]*)\")?|\bprojects\.[\w.]*")
ROOT_FILE = re.compile(r"\brootProject\.file\(\s*\"([^\"$]+)\"\s*\)")
# 모듈 밖을 가리킬 수 있지만 어디인지 글자로는 알 수 없는 것
UNREADABLE = re.compile(
    r"\buser\.dir\b|\bget(?:Parent|Root)(?:File|Project|Dir)?\(|\bresolveSibling\b|\bparentFile\b|\bsettingsDir\w*"
    r"|\broot(?:Project|Dir\w*)\b|\bapply\s*(?:\{|\(\s*from\b)|[}\"']/\.\.(?=[/\"'])")
KOTLIN_PARENT = re.compile(r"\.parent\b")
# ".." 이 한 마디인 경로. "/" 로 시작하는 것(URL)과 경로가 아닌 점 두 개는 뺀다.
PARENT_PATH = re.compile(r"(?<![\w./-])(?:(?:[\w.-]+/)+\.\.(?![\w.])|\.\.(?=[/\"']))(?:/[\w.-]*)*")
RUNS_TO_SEARCH = 50
BASELINE_EVENTS = ("push", "workflow_dispatch")
EXAMPLES_PER_REASON = 3


def run(*command, cwd="."):
    return subprocess.run(command, cwd=cwd, check=True, text=True, capture_output=True).stdout


@functools.cache  # backend 와 frontend 의 기준을 찾을 때 같은 실행을 두 번 묻지 않는다.
def github_api(path):
    return json.loads(run("gh", "api", path))


def read_text(path):
    """바이너리 파일은 우연히 경로처럼 보일 수 있어 빈 글로 본다."""
    data = path.read_bytes()
    return "" if b"\0" in data else data.decode("utf-8", errors="replace")


def directory_of(module):
    return module[1:].replace(":", "/")


class Repo:
    """settings.gradle.kts 의 모듈, 모듈 사이 의존, 모듈 밖의 파일을 읽는 곳을 모은다.

    코드를 실행하지 않고 글자로 찾으므로, 뜻을 확실히 알 수 없는 것은 모두 unknown 에 넣어 전부 테스트하게 한다.
    """

    def __init__(self, root):
        self.root = Path(root)
        self.reads = []  # (모듈 밖의 경로, 읽는 모듈, 그렇게 적힌 파일)
        self.unknown = []  # 따라갈 수 없는 의존
        self.modules = self._read_settings()
        self.dependents = {module: set() for module in self.modules}
        shared = [self.root / "build.gradle.kts", *self.root.glob("buildSrc/src/**/*")]
        for pattern in ("platform/*.kts", "scenarios/*.kts", "scenarios/*/*.kts", "scenarios/*/services/*.kts"):
            shared += self.root.glob(pattern)
        for path in shared:
            if path.is_file():
                # 여러 모듈에 적용되는 파일이라 모듈 의존이나 바깥 경로가 있으면 누구의 것인지 알 수 없다.
                text = read_text(path)
                for pattern in (MODULE_CALL, UNREADABLE, KOTLIN_PARENT, PARENT_PATH):
                    for found in pattern.finditer(text):
                        self._cannot_follow(path, found.group(0))
        for module in sorted(self.modules):
            directory = self.root / directory_of(module)
            for path in [*directory.glob("*.kts"), *directory.glob("src/**/*")]:
                if path.is_file():
                    self._scan(module, path)

    def _cannot_follow(self, path, what):
        self.unknown.append(f"{path.relative_to(self.root).as_posix()}: {what.strip()}")

    def _read_settings(self):
        path = self.root / "settings.gradle.kts"
        text = re.sub(r"//.*", "", read_text(path))
        modules = set()
        for arguments in re.findall(r"\binclude\(([^)]*)\)", text):
            modules |= {":" + name.removeprefix(":") for name in re.findall(r'"([^"]*)"', arguments)}
            if re.sub(r'"[^"$]*"|[\s,]', "", arguments):
                self._cannot_follow(path, f"include({arguments.strip()})")
        for other in re.findall(r"\binclude\b(?!\()|\binclude(?:Build|Flat)\b|\bprojectDir\b|\bapply\s*[({]", text):
            self._cannot_follow(path, other)
        for module in sorted(modules):
            directory = directory_of(module)
            if not MODULE_PATH.fullmatch(directory + "/x") or not (self.root / directory / "build.gradle.kts").is_file():
                self._cannot_follow(path, f"{module} (폴더 규칙과 다르거나 build.gradle.kts 가 없음)")
        return modules

    def _scan(self, module, path):
        text = read_text(path)
        if path.suffix == ".kts":
            for name in re.findall(r'"(:[^"]*)"', text):
                target = self._module_of(name)
                if target and target != module:
                    self.dependents[target].add(module)
            for call in MODULE_CALL.finditer(text):
                if call.group("name") not in self.modules:
                    self._cannot_follow(path, call.group(0))
            for target in ROOT_FILE.findall(text):
                self._add_read(module, path, target)
            text = ROOT_FILE.sub("", text)
        if path.suffix in (".kts", ".kt"):
            for found in KOTLIN_PARENT.finditer(text):
                self._cannot_follow(path, found.group(0))
        for found in UNREADABLE.finditer(text):
            self._cannot_follow(path, found.group(0))
        for found in PARENT_PATH.finditer(text):
            self._add_read(module, path, f"{directory_of(module)}/{found.group(0)}")

    def _add_read(self, module, path, target):
        target = posixpath.normpath(target)
        directory = directory_of(module)
        if target == directory or target.startswith(directory + "/"):
            return
        # platform/ 처럼 모듈 여럿을 담은 폴더까지만 적혀 있거나 없는 경로면 나머지를 코드가 만드는 것이다.
        if target.startswith("..") or directory.startswith(target + "/") or target == "." or not (self.root / target).exists():
            self._cannot_follow(path, target)
        else:
            # 읽는 파일이 옆의 파일을 다시 읽을 수 있어(Compose 의 include 등) 폴더째로 본다.
            is_file = (self.root / target).is_file()
            self.reads.append(((posixpath.dirname(target) if is_file else "") or target, module, path))

    def _module_of(self, name):
        """태스크 경로(:a:b:jar)일 수도 있어 가장 긴 모듈 이름을 찾는다."""
        while name and name not in self.modules:
            name = name.rpartition(":")[0]
        return name

    def with_dependents(self, module):
        found, queue = set(), [module]
        while queue:
            current = queue.pop()
            if current not in found:
                found.add(current)
                queue += self.dependents[current]
        return found


class Selection:
    def __init__(self):
        self.full = False
        self.modules = set()
        self.reasons = {}  # 이유 → 바뀐 파일
        self.warnings = []

    def add(self, reason, path=None, modules=(), full=False):
        self.full = self.full or full
        self.modules |= set(modules)
        self.reasons.setdefault(reason, []).extend([path] if path else [])

    @property
    def backend(self):
        return self.full or bool(self.modules)

    @property
    def tasks(self):
        if self.full:
            return FULL_TASKS
        # :build 는 루트의 검사(spotless)다.
        return " ".join([":build", *(f"{m}:{task}" for m in sorted(self.modules) for task in ("build", "jacocoTestReport"))])


def select(changed, repo):
    selection = Selection()
    selection.warnings = repo.unknown
    if repo.unknown:
        selection.add("따라갈 수 없는 의존이 있어 전부", full=True)
    for path in changed:
        select_path(path, repo, selection)
    if not all(MODULE_NAME.fullmatch(module) for module in selection.modules):
        raise ValueError("unexpected module name")
    return selection


def select_path(path, repo, selection):
    read = False
    for target, reader, _ in repo.reads:
        if path == target or path.startswith(target + "/"):
            read = True
            selection.add(f"`{reader}`가 읽는 파일", path, repo.with_dependents(reader))
    match = MODULE_PATH.match(path)
    if match:
        module = ":" + match.group(1).replace("/", ":")
        if module not in repo.modules:
            selection.add("맞는 Gradle 모듈이 없어 전부", path, full=True)
        elif module.startswith(":platform:") and repo.dependents[module]:
            selection.add(f"다른 모듈이 의존하는 `{module}`이라 전부", path, full=True)
        else:
            modules = repo.with_dependents(module)
            extra = ", ".join(f"`{m}`" for m in sorted(modules - {module}))
            selection.add(f"`{module}`" + (f"과 여기에 의존하는 {extra}" if extra else ""), path, modules)
    elif path.startswith(UNTESTED_PATHS[:-1]) or path == UNTESTED_PATHS[-1]:
        if not read:
            selection.add("백엔드 테스트 없음", path)
    else:
        selection.add("공통 파일이거나 규칙에 없는 경로라 전부", path, full=True)


def changed_files(base, head, cwd="."):
    # 이름을 바꾼 파일은 옮기기 전 모듈도 테스트해야 하므로 삭제와 추가로 나눠 본다.
    return [p for p in run("git", "diff", "--name-only", "--no-renames", "-z", base, head, cwd=cwd).split("\0") if p]


def is_ancestor(commit, head):
    return subprocess.run(["git", "merge-base", "--is-ancestor", commit, head], capture_output=True).returncode == 0


def find_baseline(job_name, repository, branch, head, run_id, api=github_api, ancestor=is_ancestor):
    """그 job 이 성공한 가장 최근 실행을 찾는다. 성공은 그 커밋까지의 변경이 모두 테스트를 통과했다는 뜻이다."""
    prefix = f"repos/{repository}/actions"
    runs = api(f"{prefix}/workflows/ci.yml/runs?branch={quote(branch, safe='')}&per_page={RUNS_TO_SEARCH}")
    for candidate in runs["workflow_runs"]:
        # fork 의 main 에서 온 PR 실행도 branch=main 으로 나오므로 이벤트로 거른다.
        if candidate["event"] not in BASELINE_EVENTS or str(candidate["id"]) == run_id:
            continue
        if candidate["head_sha"] == head or not ancestor(candidate["head_sha"], head):
            continue
        jobs = api(f"{prefix}/runs/{candidate['id']}/jobs?per_page=100")["jobs"]
        if any(job["name"] == job_name and job["conclusion"] == "success" for job in jobs):
            return candidate
    return None


def find_base(job_name, env):
    """(비교할 커밋, 비교 기준 설명)을 돌려준다. 기준이 없으면 커밋이 None 이고, 그때는 전부 테스트한다."""
    event, head = env["GITHUB_EVENT_NAME"], env["GITHUB_SHA"]
    if event == "workflow_dispatch":
        return None, "수동 실행이라 전부"
    if event == "pull_request":
        # PR 의 checkout 은 base 와 합친 커밋이고, 첫 부모가 base 다. 부모가 둘이 아니면 오류로 끝나 전부 테스트한다.
        base = run("git", "rev-parse", "--verify", f"{head}^1").strip()
        run("git", "rev-parse", "--verify", f"{head}^2")
        return base, f"PR 의 base `{base[:12]}`"
    found = find_baseline(job_name, env["GITHUB_REPOSITORY"], env["GITHUB_REF_NAME"], head, env["GITHUB_RUN_ID"])
    if found is None:
        return None, f"{job_name} 테스트를 통과한 앞선 실행을 찾지 못해 전부"
    base = found["head_sha"]
    return base, f"{job_name} 테스트를 통과한 마지막 실행 [{found['id']}]({found['html_url']})의 `{base[:12]}`"


def decide_backend(env):
    """(선택, 비교 기준 설명)을 돌려준다."""
    base, description = find_base("backend", env)
    if base is None:
        everything = Selection()
        everything.add(description, full=True)
        return everything, "없음"
    return select(changed_files(base, env["GITHUB_SHA"]), Repo(".")), description


def decide_frontend(env):
    """(테스트 여부, 설명)을 돌려준다."""
    base, description = find_base("frontend", env)
    if base is None:
        return True, description
    changed = [path for path in changed_files(base, env["GITHUB_SHA"]) if path.startswith(FRONTEND_PATHS)]
    return bool(changed), f"{description}, 관련된 바뀐 파일 {len(changed)}개"


def summary(selection, base, frontend, frontend_reason):
    scope = "전부" if selection.full else ", ".join(f"`{m}`" for m in sorted(selection.modules)) or "없음"
    lines = ["### 테스트 범위", "", f"- 프런트엔드: {'테스트' if frontend else '없음'} ({frontend_reason})"]
    lines += [f"- 백엔드: {scope}", f"- 백엔드 비교 기준: {base}"]
    lines += [f"- 따라갈 수 없는 의존: {clean(warning)}" for warning in selection.warnings]
    lines += ["", "| 이유 | 바뀐 파일 |", "| --- | --- |"]
    for reason, paths in selection.reasons.items():
        shown = ", ".join(f"`{clean(p)}`" for p in paths[:EXAMPLES_PER_REASON])
        more = len(paths) - EXAMPLES_PER_REASON
        lines.append(f"| {reason} | {shown}{f' 외 {more}개' if more > 0 else ''} |")
    return "\n".join(lines) + "\n"


def clean(text):
    return re.sub(r"[`|\r\n<>]", "?", text)


def warn_failure(name, error):
    detail = getattr(error, "stderr", None) or error
    print(f"::warning::{name} test selection failed, testing everything: {clean(f'{type(error).__name__}: {detail}')}")


def main():
    # 판정이 실패하면 덜 테스트하지 않고 전부 테스트한다.
    try:
        selection, base = decide_backend(os.environ)
    except Exception as error:
        warn_failure("backend", error)
        selection, base = Selection(), "없음"
        selection.add("판정 중 오류가 나서 전부", full=True)
    try:
        frontend, frontend_reason = decide_frontend(os.environ)
    except Exception as error:
        warn_failure("frontend", error)
        frontend, frontend_reason = True, "판정 중 오류"
    for warning in selection.warnings:
        print(f"::warning::cannot follow a module dependency, testing everything: {clean(warning)}")
    text = summary(selection, base, frontend, frontend_reason)
    print(text)
    print(f"tasks: {selection.tasks if selection.backend else '(none)'}")
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
            f.write(text)
    if "GITHUB_OUTPUT" in os.environ:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
            f.write(f"backend={str(selection.backend).lower()}\nfull={str(selection.full).lower()}\ntasks={selection.tasks}\n")
            f.write(f"frontend={str(frontend).lower()}\n")


if __name__ == "__main__":
    sys.exit(main())
