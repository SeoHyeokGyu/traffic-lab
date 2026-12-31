"""check_image_paths.py, image_exists.sh, infra/deploy/service-image-tags.sh 의 자체 테스트. 실행: python3 -m unittest discover -s .github/scripts"""

import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from check_image_paths import Unreadable, check, copied_sources
from select_tests import Repo

HERE = Path(__file__).parent
TAG_SCRIPT = Path("infra/deploy/service-image-tags.sh")
SPRING, EDGE = "infra/docker/spring.Dockerfile", "infra/docker/edge.Dockerfile"
COMMON = [".dockerignore", SPRING, "gradlew", "buildSrc"]
SHOP_FILE = "platform/contract/examples/shop.json"
FILES = {
    ".dockerignore": "", "gradlew": "", "buildSrc/a.gradle.kts": "", "frontend/a.ts": "", SHOP_FILE: "",
    "settings.gradle.kts": 'include("platform:contract", "platform:runner", "platform:runner-api", "scenarios:shop:load")',
    "platform/contract/build.gradle.kts": "",
    "platform/runner-api/build.gradle.kts": "",
    "platform/runner/build.gradle.kts": 'runtimeOnly(project(":scenarios:shop:load"))',
    "scenarios/shop/load/build.gradle.kts": 'implementation(project(":platform:runner-api"))',
    SPRING: "FROM a AS build\nARG MODULE\n# COPY docs docs\nCOPY gradlew ./\nCOPY buildSrc \\\n  buildSrc\n"
            "COPY platform platform\nCOPY scenarios scenarios\nFROM b\nCOPY --from=build /app.jar app.jar\n",
    EDGE: "COPY frontend ./\n",
}


def service(name, dockerfile=SPRING, module=None, context="."):
    variable = name.upper().replace("-", "_") + "_IMAGE_TAG"
    return {"image": f"${{IMAGE_REGISTRY:-r}}/{name}:${{{variable}:-${{IMAGE_TAG:-dev}}}}",
            "build": {"context": context, "dockerfile": dockerfile, "args": {"MODULE": module} if module else None}}


class GitCase(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.git("init", "-q")

    def git(self, *args):
        identity = ("-c", "user.name=t", "-c", "user.email=t@t", "-c", "core.hooksPath=/dev/null")
        return subprocess.run(["git", *identity, *args], cwd=self.root, check=True, text=True, capture_output=True).stdout.strip()

    def write(self, path, text):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")

    def commit(self, path=None, text="x"):
        if path:
            self.write(path, text)
        self.git("add", "-A")
        self.git("commit", "-qm", "c")
        return self.git("rev-parse", "HEAD")[:12]


class CheckTest(GitCase):
    def setUp(self):
        super().setUp()
        for path, text in FILES.items():
            self.write(path, text)
        self.compose = {"services": {"edge": self.service("edge", EDGE), "db": {"image": "postgres"},
                                     "runner": self.service("runner", module="platform/runner")}}
        self.listed = {"edge": [".dockerignore", EDGE, "frontend"],
                       "runner": [*COMMON, "platform/runner", "platform/runner-api", ":(glob)scenarios/*/load/**"]}

    def service(self, *args, **kwargs):
        return service(*args, **kwargs, context=str(self.root))

    def assert_problem(self, *expected):
        self.git("add", "-A")
        problems = check(self.compose, self.root, self.listed, Repo(self.root))
        self.assertEqual(1 if expected else 0, len(problems), problems)
        for text in expected:
            self.assertIn(text, problems[0])

    def test_complete_list_passes(self):
        self.assert_problem()

    def test_missing_path_is_reported(self):
        for path in (*COMMON, "platform/runner", "platform/runner-api", ":(glob)scenarios/*/load/**"):
            with self.subTest(path=path):
                index = self.listed["runner"].index(path)
                self.listed["runner"].remove(path)
                self.assert_problem("runner", path.replace(":(glob)", "").split("*")[0], "service_paths")
                self.listed["runner"].insert(index, path)

    def test_new_load_module_is_covered_without_changing_the_list(self):
        self.write("settings.gradle.kts", FILES["settings.gradle.kts"] + '\ninclude("scenarios:food:load")')
        self.write("scenarios/food/load/build.gradle.kts", "")
        self.write("platform/runner/build.gradle.kts", FILES["platform/runner/build.gradle.kts"] + '\nruntimeOnly(project(":scenarios:food:load"))')
        self.assert_problem()

    def test_new_dependency_is_reported_even_through_another_module(self):
        for path in ("platform/runner/build.gradle.kts", "scenarios/shop/load/build.gradle.kts"):
            with self.subTest(path=path):
                self.write(path, FILES[path] + '\nimplementation(project(":platform:contract"))')
                self.assert_problem("runner", "platform/contract", "service_paths")
                self.write(path, FILES[path])

    def test_file_read_by_a_build_file_is_reported_but_not_one_read_by_a_test(self):
        path = "platform/runner/build.gradle.kts"
        self.write("platform/runner/src/test/java/A.java", 'Path.of("../contract/examples/shop.json"); System.getProperty("user.dir")')
        self.assert_problem()
        self.write(path, FILES[path] + f'\nfrom(rootProject.file("{SHOP_FILE}"))')
        self.assert_problem("runner", "platform/contract/examples")

    def test_new_copy_in_a_dockerfile_is_reported(self):
        self.write("infra/edge/nginx.conf", "")
        self.write(EDGE, FILES[EDGE] + "COPY --chown=a infra/edge/nginx.conf /etc/\n")
        self.assert_problem("edge", "infra/edge/nginx.conf", "service_paths")

    def test_copy_with_a_wildcard_covers_files_inside_matched_folders(self):
        self.write("infra/mock/src/a.js", "")
        self.write(EDGE, FILES[EDGE] + "COPY infra/mock/* ./\n")
        self.assert_problem("edge", ":(glob)infra/mock/*/**")
        self.write("infra/mock/b.js", "")
        self.listed["edge"].append(":(glob)infra/mock/*")
        self.assert_problem("edge", ":(glob)infra/mock/*/**")
        self.listed["edge"].append(":(glob)infra/mock/*/**")
        self.assert_problem()

    def test_shared_build_files_and_dockerfile_ignore_files_are_reported(self):
        for path, name in [("platform/build.gradle.kts", "runner"), ("platform/gradle.properties", "runner"), (f"{EDGE}.dockerignore", "edge")]:
            with self.subTest(path=path):
                self.write(path, "")
                self.assert_problem(name, path)
                (self.root / path).unlink()

    def test_build_settings_ci_does_not_use_are_reported(self):
        build = self.compose["services"]["edge"]["build"]
        build["context"] = str(self.root / "frontend")
        self.assert_problem("edge", "context")
        build.update(context=str(self.root), dockerfile="Dockerfile")
        self.assert_problem("edge", "dockerfile Dockerfile")
        build.update(dockerfile=EDGE, target="dev", args={"MODE": "x"})
        self.assert_problem("edge", "args.MODE, target")

    def test_service_missing_from_the_list_is_reported_with_its_paths(self):
        self.compose["services"]["contract"] = self.service("contract", module="platform/contract")
        self.assert_problem("contract", "SERVICES", " ".join([".dockerignore", SPRING, "gradlew", "buildSrc", "platform/contract"]))

    def test_other_mismatches_are_reported(self):
        self.listed["gone"] = ["frontend"]
        self.assert_problem("gone", "SERVICES")
        del self.listed["gone"]
        self.listed["edge"].append("frontend/moved")
        self.assert_problem("edge", "frontend/moved", "저장소에 없다")
        self.listed["edge"].pop()
        self.compose["services"]["edge"]["image"] = "r/edge:${IMAGE_TAG:-dev}"
        self.assert_problem("edge", "EDGE_IMAGE_TAG")
        self.compose["services"]["edge"] = self.service("edge", EDGE)
        self.compose["services"]["runner"]["build"]["args"]["MODULE"] = "platform/moved"
        self.assert_problem("runner", "platform/moved")

    def test_dependency_or_copy_it_cannot_read_is_reported(self):
        path = "platform/runner/build.gradle.kts"
        self.write(path, FILES[path] + "\nimplementation(projects.platform.contract)")
        self.assert_problem("projects.platform.contract")
        self.write(path, FILES[path])
        self.write(EDGE, FILES[EDGE] + "COPY ${DIR} ./\n")
        self.assert_problem("edge", "COPY ${DIR} ./")

    def test_copied_sources(self):
        for text, expected in [
            ("COPY a b/ ./", ["a", "b"]),
            ("copy ./a /b/c x", ["a", "b/c"]),
            ("COPY *.kts x/", ["*.kts"]),
            ("ADD --chmod=1 https://example.com/a a /x", ["a"]),
            ("COPY . .", ["."]),
            ("COPY --from=build /a /b\nRUN --mount=type=cache,target=/a b\nRUN --mount=type=bind,from=x,target=/a b", []),
        ]:
            with self.subTest(text=text):
                self.assertEqual(expected, copied_sources(text))
        for text in ('COPY ["a", "b"]', "COPY $A b", "COPY <<EOF /a", "RUN --mount=type=bind,source=a,target=/a b", "COPY a"):
            with self.subTest(text=text), self.assertRaises(Unreadable):
                copied_sources(text)


class TagScriptTest(GitCase):
    """이 저장소의 스크립트를 그 목록에 맞는 파일만 있는 임시 저장소에서 돌린다."""

    def setUp(self):
        super().setUp()
        (self.root / TAG_SCRIPT).parent.mkdir(parents=True)
        shutil.copy(HERE.parents[1] / TAG_SCRIPT, self.root / TAG_SCRIPT)
        self.paths = [line.split("\t") for line in self.run_script("--paths").stdout.splitlines()]
        for _, path in self.paths:
            self.write(path.removeprefix(":(glob)").replace("**", "src/a").replace("*", "shop") if "*" in path else f"{path}/a", "1")
        self.first = self.commit()

    def run_script(self, *args):
        return subprocess.run([str(self.root / TAG_SCRIPT), *args], cwd="/", text=True, capture_output=True)

    def tags(self, *args):
        result = self.run_script("--json", *args)
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)

    def assert_fails(self, *args):
        for mode in ([], ["--json"]):
            result = self.run_script(*mode, *args)
            self.assertNotEqual(0, result.returncode)
            self.assertEqual("", result.stdout)
        return result.stderr

    def test_only_affected_services_get_the_new_commit(self):
        for path, expected in [
            ("docs/a.md", set()),
            ("platform/gateway/b", {"gateway"}),
            ("scenarios/shop/load/src/b", {"load-runner"}),
            ("scenarios/brand-new/load/src/a", {"load-runner"}),
            ("frontend/b", {"edge"}),
            (".dockerignore/b", {service for service, _ in self.paths}),
        ]:
            with self.subTest(path=path):
                commit = self.commit(path)
                self.assertEqual(expected, {service for service, tag in self.tags().items() if tag == commit})

    def test_export_output_matches_json(self):
        exported = self.run_script().stdout.splitlines()
        self.assertEqual([f"export {service.upper().replace('-', '_')}_IMAGE_TAG={tag}" for service, tag in self.tags().items()], exported)

    def test_path_missing_from_the_commit_fails(self):
        (self.root / "platform").joinpath("gateway").rename(self.root / "platform/gateway-moved")
        self.commit()
        self.assertIn("platform/gateway", self.assert_fails())
        self.assertEqual(self.first, self.tags("HEAD~1")["gateway"])

    def test_unknown_commit_fails(self):
        self.assert_fails("nope")

    def test_older_commit_without_a_service_can_still_be_computed(self):
        self.git("rm", "-rq", "platform/gateway")
        self.write(TAG_SCRIPT, "older list")
        old = self.commit()
        shutil.copy(HERE.parents[1] / TAG_SCRIPT, self.root / TAG_SCRIPT)
        self.commit("platform/gateway/a")
        # gateway 의 폴더는 없지만 나머지 서비스의 태그는 그대로 나와야 되돌릴 수 있다.
        self.assertEqual({self.first}, set(self.tags(old).values()))


class ImageExistsTest(unittest.TestCase):
    def exit_code(self, docker):
        with tempfile.TemporaryDirectory() as folder:
            # 가짜 docker 로 답을 정하고, 다시 시도할 때 기다리지 않는다. macOS 에는 timeout 이 없다.
            for name, text in {"docker": docker, "sleep": "exit 0", "timeout": 'shift; exec "$@"'}.items():
                Path(folder, name).write_text(f"#!/bin/sh\n{text}\n")
                Path(folder, name).chmod(0o755)
            env = {**os.environ, "PATH": f"{folder}:{os.environ['PATH']}", "COUNT": f"{folder}/count"}
            return subprocess.run([HERE / "image_exists.sh", "r/a:1"], env=env, capture_output=True).returncode

    def test_answers(self):
        for docker, expected in [
            ("exit 0", 0),
            ("echo 'manifest unknown' >&2; exit 1", 1),
            ("echo 'denied' >&2; exit 1", 2),
            ("echo 'toomanyrequests' >&2; exit 1", 2),
            ("exit 1", 2),
            ('[ -e "$COUNT" ] && exit 0; touch "$COUNT"; echo "i/o timeout" >&2; exit 1', 0),
        ]:
            with self.subTest(docker=docker):
                self.assertEqual(expected, self.exit_code(docker))


if __name__ == "__main__":
    unittest.main()
