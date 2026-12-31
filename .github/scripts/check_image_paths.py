"""infra/deploy/service-image-tags.sh 의 경로 목록이 이미지에 들어가는 것을 모두 덮는지 본다. ci.yml 의 changes job 이 부른다.

목록에서 빠진 경로가 바뀌면 태그가 그대로라 옛 이미지가 조용히 배포된다. 그래서 다음이 어긋나면 실패한다.
- Compose 에 build 가 있는 서비스가 모두 목록에 있고, 목록에만 있는 서비스가 없다. image 는 그 서비스의 태그 변수를 쓴다.
- 목록의 경로가 모두 저장소에 있다.
- 서비스의 목록이 .dockerignore, Dockerfile, Dockerfile 이 복사하는 것을 덮는다. platform/ 처럼 모듈 여럿을 담은 폴더를 복사하면
  MODULE 과 그 모듈이 (다른 모듈을 거쳐서라도) 의존하는 모듈, 그 빌드 파일이 읽는 파일만 본다. 의존은 select_tests.py 가 빌드 파일에서 읽는다.
읽을 수 없는 형태의 의존이나 COPY 가 있으면 덮는지 알 수 없으므로 실패한다.

실행(저장소 루트): docker compose -f infra/compose.yaml --profile '*' config --no-interpolate --format json | python3 .github/scripts/check_image_paths.py
"""

import json
import re
import subprocess
import sys
from pathlib import Path

from select_tests import Repo, directory_of

SCRIPT = "infra/deploy/service-image-tags.sh"
BUILD_KEYS = {"context", "dockerfile", "args", "labels"}  # ci.yml 의 images job 이 다루는 것(라벨은 이미지 내용과 무관하다)


class Unreadable(Exception):
    pass


def tracked(root, *pathspecs):
    """pathspec 에 맞는 저장소의 파일. 목록과 같은 뜻으로 맞추려고 git 에 묻는다."""
    if not pathspecs:
        return set()
    out = subprocess.run(["git", "ls-files", "-z", "--", *pathspecs], cwd=root, check=True, text=True, capture_output=True).stdout
    return {path for path in out.split("\0") if path}


def listed_paths(root):
    out = subprocess.run([f"./{SCRIPT}", "--paths"], cwd=root, check=True, text=True, capture_output=True).stdout
    paths = {}
    for line in out.splitlines():
        service, path = line.split("\t")
        paths.setdefault(service, []).append(path)
    return paths


def copied_sources(dockerfile_text):
    """빌드 컨텍스트에서 복사하는 경로를 적힌 대로 돌려준다."""
    text = re.sub(r"(?m)^\s*#.*\n?", "", dockerfile_text)
    sources = []
    for line in re.sub(r"\\\s*\n", " ", text).splitlines():
        instruction, _, rest = line.strip().partition(" ")
        if re.search(r"--mount=(?=\S*type=bind)(?!\S*from=)", rest):
            raise Unreadable(line.strip())
        if instruction.upper() not in ("COPY", "ADD"):
            continue
        words = rest.split()
        flags = [word for word in words if word.startswith("--")]
        if any(flag.startswith("--from=") for flag in flags):
            continue
        names = [word for word in words if word not in flags][:-1]
        if not names or re.search(r"[\[\]$<\"'\\]", rest):
            raise Unreadable(line.strip())
        for name in names:
            if "://" in name:
                continue
            sources.append(re.sub(r"^(\./|/)+", "", name).rstrip("/") or ".")
    return sources


def pathspecs(root, source):
    """COPY 의 * 는 맞는 폴더의 안까지 복사하지만 git 의 :(glob) 은 그 이름의 파일만 맞춘다. 둘 다 적는다."""
    if not re.search(r"[*?]", source):
        return [source]
    both = [f":(glob){source}", f":(glob){source}/**"]
    return [spec for spec in both if tracked(root, spec)] or both[:1]


def dependencies(repo, module):
    """그 모듈과, 그 모듈이 직접 또는 거쳐서 의존하는 모듈."""
    return {other for other in repo.modules if module in repo.with_dependents(other)}


def required_paths(root, repo, dockerfile, module_directory):
    """(이미지에 영향을 주는 경로, 이유) 목록."""
    required = [(".dockerignore", "빌드 컨텍스트를 정한다"), (dockerfile, "이미지를 만드는 Dockerfile")]
    required += [(path, "이 Dockerfile 의 빌드 컨텍스트를 정한다") for path in tracked(root, f"{dockerfile}.dockerignore")]
    module = ":" + module_directory.replace("/", ":")
    directories = {directory_of(name) for name in repo.modules}
    in_modules = tracked(root, *directories)
    for source in copied_sources((root / dockerfile).read_text(encoding="utf-8")):
        holds_modules = any(directory.startswith(source + "/") for directory in directories)
        if not holds_modules or not module_directory:
            required += [(spec, f"{dockerfile} 이 복사한다") for spec in pathspecs(root, source)]
            continue
        copied = tracked(root, source)
        # 모듈 밖의 빌드 파일(platform/build.gradle.kts 등)은 아래의 모듈에 적용된다.
        required += [(path, "여러 모듈에 적용되는 빌드 파일") for path in sorted(copied - in_modules)
                     if path.endswith((".kts", "/gradle.properties"))]
        closure = dependencies(repo, module)
        needed = [(directory_of(name), "이미지의 모듈" if name == module else f"{module} 이 의존하는 모듈") for name in sorted(closure)]
        needed += [(target, f"{reader} 의 빌드 파일이 읽는다") for target, reader, origin in repo.reads
                   if reader in closure and origin.suffix == ".kts"]
        required += [(path, reason) for path, reason in needed if tracked(root, path) & copied]
    return list(dict.fromkeys(required))


def check(compose, root, listed, repo):
    built = {name: service for name, service in compose["services"].items() if service.get("build")}
    problems = []
    for what in repo.unknown:
        if what.split(": ")[0].endswith((".kts", ".kt")):
            problems.append(f"읽을 수 없는 형태의 의존이라 이미지 목록을 확인할 수 없다: {what}. 의존은 project(\":모듈\"), 모듈 밖의 파일은 "
                            "rootProject.file(\"경로\")로 적고, 모듈은 platform/<이름>, scenarios/<이름>/load, scenarios/<이름>/services/<서비스>에 둔다")
    for name in sorted(listed.keys() - built.keys()):
        problems.append(f"{name}: Compose 에 build 가 있는 서비스가 아니다. {SCRIPT} 의 SERVICES 와 service_paths 에서 뺀다")
    for name, service in sorted(built.items()):
        variable = re.sub(r"[^A-Z0-9]", "_", name.upper()) + "_IMAGE_TAG"
        if f"/{name}:${{{variable}:-" not in service.get("image", ""):
            problems.append(f"{name}: Compose 의 image 태그를 ${{{variable}:-${{IMAGE_TAG:-dev}}}} 로 적는다. 다르면 서버가 CI 가 올린 이미지를 찾지 못한다")
        build = service["build"]
        arguments = build.get("args") or {}
        ignored = sorted((build.keys() - BUILD_KEYS) | {f"args.{key}" for key in arguments.keys() - {"MODULE"}})
        if ignored:
            problems.append(f"{name}: CI 는 build 의 {', '.join(ignored)} 를 쓰지 않아 다른 이미지가 나온다. Dockerfile 로 옮기거나 ci.yml 의 images job 에 더한다")
        dockerfile, module_directory = build["dockerfile"], arguments.get("MODULE") or ""
        if Path(build["context"]).resolve() != Path(root).resolve() or not tracked(root, dockerfile):
            problems.append(f"{name}: build 의 context 는 저장소 루트(..), dockerfile 은 루트에서 본 경로여야 한다. CI 가 그렇게 빌드한다"
                            f" (지금 context {build['context']}, dockerfile {dockerfile})")
            continue
        if module_directory and ":" + module_directory.replace("/", ":") not in repo.modules:
            problems.append(f"{name}: MODULE {module_directory} 이 settings.gradle.kts 의 모듈이 아니다")
            continue
        try:
            required = required_paths(root, repo, dockerfile, module_directory)
        except Unreadable as error:
            problems.append(f"{name}: {dockerfile} 의 `{error}` 가 무엇을 복사하는지 읽을 수 없다. 경로를 그대로 적은 COPY 로 바꾼다")
            continue
        if name not in listed:
            paths = " ".join(path for path, _ in required)
            problems.append(f"{name}: {SCRIPT} 의 SERVICES 에 {name} 을, service_paths 에 다음 경로를 더한다: {paths}")
            continue
        for path in listed[name]:
            if not tracked(root, path):
                problems.append(f"{name}: 목록의 {path} 가 저장소에 없다. {SCRIPT} 의 service_paths 에서 고친다")
        covered = tracked(root, *listed[name])
        for path, reason in required:
            files = tracked(root, path)
            if not files:
                problems.append(f"{name}: {path} ({reason}) 에 맞는 파일이 저장소에 없다")
            elif files - covered:
                problems.append(f"{name}: {SCRIPT} 의 service_paths 에 {path} 를 더한다 ({reason})")
    return problems


def main():
    repo = Repo(".")
    try:
        listed = listed_paths(".")
    except subprocess.CalledProcessError as error:
        print(f"::error file={SCRIPT}::{SCRIPT} --paths failed: {error.stderr.strip()}")
        return 1
    problems = check(json.load(sys.stdin), repo.root, listed, repo)
    for problem in problems:
        print(f"::error file={SCRIPT}::{problem.replace('%', '%25')}")
    if not problems:
        print(f"{SCRIPT}: the path lists cover every image")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
