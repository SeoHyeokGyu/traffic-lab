"""커버리지 배지 JSON 을 배지 브랜치에 올린다. ci.yml 의 badges job 이 main 에서만 부른다.

사용: update_badges.py <배지 JSON 폴더>   (환경변수 GITHUB_SHA, GITHUB_REF, BADGES_BRANCH)

- 어느 커밋의 수치인지 배지 브랜치의 coverage-commit.txt 에 적는다. 이미 더 새 커밋의 수치가 있으면 올리지 않는다.
- 다른 실행이 먼저 올려 push 가 거절되면 새로 받아 순서부터 다시 확인한다.
- JSON 은 테스트 코드를 실행한 job 이 만든 것이라 그대로 복사하지 않고, 형식을 확인한 값만 다시 적는다.
"""

import json
import os
import re
import subprocess
import sys
import time

LABELS = {"coverage-line.json": "Line Coverage", "coverage-branch.json": "Branch Coverage"}
COLORS = {"brightgreen", "yellow", "red", "lightgrey"}
MESSAGE = re.compile(r"(100|[0-9]{1,2})\.[0-9]%|N/A")
COMMIT_FILE = "coverage-commit.txt"
COMMIT = re.compile(r"[0-9a-f]{40}")
MAX_BADGE_BYTES = 1000
ATTEMPTS = 6
RETRY_SECONDS = 3
BOT = "github-actions[bot]"


class GitError(Exception):
    def __init__(self, message, code):
        super().__init__(message)
        self.code = code


def git(*args, stdin=None):
    result = subprocess.run(["git", *args], input=stdin, text=True, capture_output=True)
    if result.returncode != 0:
        raise GitError(f"git {' '.join(args[:2])}: {result.stderr.strip()}", result.returncode)
    return result.stdout.strip()


def read_badge(folder, name):
    with open(os.path.join(folder, name), encoding="utf-8") as f:
        raw = f.read(MAX_BADGE_BYTES + 1)
    value = json.loads(raw) if len(raw) <= MAX_BADGE_BYTES else None
    if (
        not isinstance(value, dict)
        or value.get("label") != LABELS[name]
        or value.get("color") not in COLORS
        or not isinstance(value.get("message"), str)
        or not MESSAGE.fullmatch(value["message"])
    ):
        raise ValueError(f"{name}: unexpected badge content")
    return {"schemaVersion": 1, "label": LABELS[name], "message": value["message"], "color": value["color"]}


def recorded_commit(base):
    # 파일 내용은 지금 네트워크로 받는다. 받지 못한 것을 "기록 없음"으로 보면 새 수치를 덮으므로 예외로 끝내 다시 시도한다.
    if not git("ls-tree", base, "--", COMMIT_FILE):
        return None
    commit = git("show", f"{base}:{COMMIT_FILE}")
    return commit if COMMIT.fullmatch(commit) else None


def is_newer(recorded, sha):
    """기록된 커밋이 sha 의 뒤에 있으면 참. 기록이 없으면 거짓이라 덮어쓴다."""
    if recorded in (None, sha):
        return False
    try:
        git("merge-base", "--is-ancestor", sha, recorded)
        return True
    except GitError as error:
        if error.code == 1:  # 조상이 아니다. 다른 값은 비교하지 못한 것이다.
            return False
        raise


def publish(badges, sha, branch, base):
    """작업 폴더를 건드리지 않고 커밋을 만들어 올린다. push 가 거절되면 예외로 끝난다."""
    files = {name: json.dumps(badge) for name, badge in badges.items()} | {COMMIT_FILE: sha + "\n"}
    blobs = {name: git("hash-object", "-w", "--stdin", stdin=content) for name, content in files.items()}
    tree = git("mktree", stdin="".join(f"100644 blob {blob}\t{name}\n" for name, blob in blobs.items()))
    if base and git("rev-parse", f"{base}^{{tree}}") == tree:
        print(f"badges: already up to date for {sha[:12]}")
        return
    identity = ("-c", f"user.name={BOT}", "-c", f"user.email={BOT}@users.noreply.github.com")
    parent = ("-p", base) if base else ()
    commit = git(*identity, "commit-tree", tree, *parent, "-m", f"chore: update coverage badges for {sha[:12]}")
    git("push", "--quiet", "origin", f"{commit}:refs/heads/{branch}")
    print(f"badges: published {sha[:12]}")


def try_update(badges, sha, branch):
    # 이 실행이 시작된 뒤 올라온 main 커밋도 알아야 순서를 비교할 수 있다.
    git("fetch", "--quiet", "--no-tags", "origin", os.environ["GITHUB_REF"])
    base = None
    if git("ls-remote", "--heads", "origin", f"refs/heads/{branch}"):
        git("fetch", "--quiet", "--no-tags", "origin", f"refs/heads/{branch}")
        base = git("rev-parse", "FETCH_HEAD")
        recorded = recorded_commit(base)
        if is_newer(recorded, sha):
            print(f"badges: skipped {sha[:12]}, newer commit {recorded[:12]} is already published")
            return
    publish(badges, sha, branch, base)


def main():
    sha, branch = os.environ["GITHUB_SHA"], os.environ["BADGES_BRANCH"]
    badges = {name: read_badge(sys.argv[1], name) for name in LABELS}
    for attempt in range(1, ATTEMPTS + 1):
        try:
            return try_update(badges, sha, branch)
        except GitError as error:
            print(f"badges: {error}")
        if attempt < ATTEMPTS:
            time.sleep(RETRY_SECONDS * attempt)
    sys.exit(f"badges: gave up after {ATTEMPTS} attempts")


if __name__ == "__main__":
    main()
