"""select_tests.py 의 자체 테스트. 실행: python3 -m unittest discover -s .github/scripts"""

import contextlib
import io
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import select_tests
from select_tests import Repo, changed_files, find_baseline, select

ALL = "전부"
CONTRACT = "platform/scenario-contract/src/main/openapi/examples/shop.json"
SETTINGS = [
    "platform:gateway", "platform:load-runner", "platform:load-runner-api", "platform:scenario-contract",
    "scenarios:shop:load", "scenarios:shop:services:shop-service", "scenarios:delivery:services:delivery-service",
]
BUILD_FILES = {
    "platform/load-runner": 'implementation(project(":platform:load-runner-api"))\nruntimeOnly(project(":scenarios:shop:load"))',
    "scenarios/shop/load": 'implementation(project(":platform:load-runner-api"))',
    "scenarios/shop/services/shop-service": f'implementation(project(":platform:scenario-contract"))\nfrom(rootProject.file("{CONTRACT}"))',
}
SHOP, DELIVERY = ":scenarios:shop:services:shop-service", ":scenarios:delivery:services:delivery-service"
SHOP_LOAD, LOAD_RUNNER, GATEWAY = ":scenarios:shop:load", ":platform:load-runner", ":platform:gateway"

# 바뀐 파일 → 테스트할 모듈
TABLE = [
    (["scenarios/shop/services/shop-service/src/main/java/A.java"], {SHOP}),
    (["scenarios/shop/services/shop-service/build.gradle.kts"], {SHOP}),
    (["scenarios/delivery/services/delivery-service/README.md"], {DELIVERY}),
    (["scenarios/shop/load/src/main/java/A.java"], {SHOP_LOAD, LOAD_RUNNER}),
    (["platform/gateway/src/main/resources/application.yml"], {GATEWAY}),
    (["platform/load-runner/src/main/java/A.java"], {LOAD_RUNNER}),
    (["infra/compose.yaml", "docs/가이드.md", "README.md", "frontend/src/main.tsx"], set()),
    (["docs/a.md", "platform/gateway/a", "scenarios/shop/services/shop-service/a"], {GATEWAY, SHOP}),
    ([], set()),
    (["platform/scenario-contract/src/main/openapi/contract.yaml"], ALL),
    ([CONTRACT], ALL),
    (["platform/load-runner-api/src/main/java/A.java"], ALL),
    (["buildSrc/src/main/kotlin/a.gradle.kts"], ALL),
    (["gradle/libs.versions.toml"], ALL),
    (["build.gradle.kts"], ALL),
    (["settings.gradle.kts"], ALL),
    (["gradle.properties"], ALL),
    (["gradlew"], ALL),
    ([".github/workflows/ci.yml"], ALL),
    ([".github/scripts/select_tests.py"], ALL),
    ([".dockerignore"], ALL),
    (["LICENSE"], ALL),
    (["infra"], ALL),
    (["platform/new-service/src/main/java/A.java"], ALL),
    (["platform/README.md"], ALL),
    (["scenarios/food/services/food-service/src/main/java/A.java"], ALL),
    (["scenarios/shop/common/src/main/java/A.java"], ALL),
    (["scenarios/shop/services/shop-service/a", "LICENSE"], ALL),
]


class RepoCase(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.write("settings.gradle.kts", "include(\n" + "".join(f'    "{m}",\n' for m in SETTINGS) + ")\n")
        self.write("build.gradle.kts", 'if (path == ":platform:scenario-contract") return\n')
        for module in SETTINGS:
            directory = module.replace(":", "/")
            self.write(f"{directory}/build.gradle.kts", BUILD_FILES.get(directory, ""))
        self.write(CONTRACT, "{}")

    def write(self, path, text):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")

    def selected(self, *paths):
        selection = select(list(paths), Repo(self.root))
        return ALL if selection.full else selection.modules


class SelectTest(RepoCase):
    def test_table(self):
        for paths, expected in TABLE:
            with self.subTest(paths=paths):
                self.assertEqual(expected, self.selected(*paths))

    def test_tasks(self):
        repo = Repo(self.root)
        self.assertEqual(
            f":build {GATEWAY}:build {GATEWAY}:jacocoTestReport", select(["platform/gateway/a"], repo).tasks)
        self.assertEqual("build jacocoTestReport", select(["gradlew"], repo).tasks)
        self.assertFalse(select(["docs/a.md"], repo).backend)

    def test_new_dependency_between_scenarios_is_followed(self):
        self.write("scenarios/delivery/services/delivery-service/build.gradle.kts", f'testImplementation(project("{SHOP}"))')
        self.assertEqual({SHOP, DELIVERY}, self.selected("scenarios/shop/services/shop-service/a"))

    def test_platform_module_with_a_new_dependent_selects_everything(self):
        self.write("scenarios/shop/load/build.gradle.kts", f'dependsOn("{GATEWAY}:jar")')
        self.assertEqual(ALL, self.selected("platform/gateway/a"))

    def test_module_reading_a_file_outside_is_selected(self):
        module = "scenarios/shop/services/shop-service"
        self.write("infra/config/app.yml", "")
        self.write("infra/config/other.yml", "")
        for path, text in [
            ("src/test/java/A.java", 'Path.of("../../../../infra/config/other.yml")'),
            ("src/test/java/A.java", 'Path.of("../../../../infra/config/app.yml")'),
            ("src/test/java/A.java", 'Path.of("../../../../infra/config")'),
            ("src/test/java/A.java", """if (c == '"') read("../../../../infra/config");"""),
            ("src/test/java/A.java", 'Path.of("src/../../../../../infra")'),
            ("src/test/java/A.java", '@SpringBootTest(properties = "CONFIG=file:../../../../infra/config")'),
            ("src/test/java/A.java", '"spring.config.import=optional:file:../../../../infra/config/"'),
            ("src/main/resources/application.properties", "a=file:../../../../infra/config"),
            ("src/main/resources/application.yml", "import: optional:file:../../../../infra/config/app.yml"),
            ("build.gradle.kts", 'from(file("../../../../infra/config"))'),
            ("build.gradle.kts", 'from(rootProject.file("infra/config"))'),
        ]:
            with self.subTest(text=text):
                self.write(f"{module}/{path}", text)
                self.assertEqual({SHOP}, self.selected("infra/config/app.yml"))
                self.assertEqual(set(), self.selected("docs/a.md"))
                self.write(f"{module}/{path}", "")

    def test_text_that_only_looks_like_a_path_is_ignored(self):
        self.write("scenarios/shop/services/shop-service/src/test/java/A.java",
                   'get("/shop/x/../internal"); void a(String... b) {} // 1..5, 1 .. 5, 끝..')
        (self.root / "scenarios/shop/services/shop-service/src/a.png").write_bytes(b"\0 ../../../../infra ../x")
        self.assertEqual(set(), self.selected("infra/a", "docs/a.md"))

    def test_dependency_it_cannot_follow_selects_everything(self):
        build, java = "scenarios/shop/services/shop-service/build.gradle.kts", "scenarios/shop/services/shop-service/src/A.java"
        plugin = "buildSrc/src/main/kotlin/a.gradle.kts"
        self.write("infra/config/app.yml", "")
        settings = (self.root / "settings.gradle.kts").read_text(encoding="utf-8")
        for path, text in [
            (build, "implementation(projects.platform.gateway)"),
            (build, 'implementation(project(":platform:" + name))'),
            (build, "implementation(project(name))"),
            (build, 'from(rootProject.file("infra/$name"))'),
            (build, 'from(rootDir.resolve("infra"))'),
            (build, 'from(layout.settingsDirectory.dir("infra"))'),
            (build, 'from(projectDir.parentFile.resolve("load"))'),
            (build, 'apply(from = "../../../common.gradle.kts")'),
            (build, 'apply { from("c.gradle.kts") }'),
            (build, 'from("${projectDir}/../../../../infra")'),
            (build, 'from(projectDir.path + "/../../../../infra")'),
            (build, 'from(projectDir.toPath().parent.resolve("load"))'),
            (java, 'new File(new File("").getAbsolutePath() + "/../../../../infra")'),
            (java, 'Path.of("").toAbsolutePath().resolveSibling("other")'),
            (java, 'Path.of(System.getProperty("user.dir"))'),
            (java, 'Path.of("..", "..", "infra")'),
            (java, 'Path.of("../../../..").resolve("infra")'),
            (java, 'Path.of("").toAbsolutePath().getParent()'),
            (java, 'Path.of("../../../../infra/config/ap" + x)'),
            (java, 'Path.of("../../../../../outside")'),
            (plugin, 'implementation(project(":platform:gateway"))'),
            (plugin, 'systemProperty("x", "${projectDir}/../../infra")'),
            ("scenarios/shop/services/build.gradle.kts", 'subprojects { add("api", project(":platform:gateway")) }'),
            (plugin, 'systemProperty("x", rootProject.file("infra/config").path)'),
            ("buildSrc/src/main/kotlin/A.kt", 'target.dependencies.project(":platform:gateway")'),
            ("scenarios/shop/build.gradle.kts", 'dependencies { api(project(":platform:gateway")) }'),
            ("settings.gradle.kts", settings + 'include("tools:e2e")'),
            ("settings.gradle.kts", settings + 'include("scenarios:shop:services:shop-service:core")'),
            ("settings.gradle.kts", settings + 'include("platform:no-build-file")'),
            ("settings.gradle.kts", settings + 'names.forEach { include(it) }'),
            ("settings.gradle.kts", settings + 'include("platform:$name")'),
            ("settings.gradle.kts", settings + 'includeBuild("tools")'),
        ]:
            with self.subTest(path=path, text=text[-60:]):
                file = self.root / path
                original = file.read_text(encoding="utf-8") if file.exists() else ""
                self.write(path, text)
                self.assertEqual(ALL, self.selected("docs/a.md"))
                self.write(path, original)
        self.assertEqual(set(), self.selected("docs/a.md"))


class RealRepoTest(unittest.TestCase):
    def test_every_module_selects_itself(self):
        repo = Repo(Path(__file__).parents[2])
        self.assertTrue(repo.modules)
        for module in repo.modules:
            with self.subTest(module=module):
                selection = select([module[1:].replace(":", "/") + "/build.gradle.kts"], repo)
                self.assertTrue(selection.full or module in selection.modules)


class BaselineTest(unittest.TestCase):
    """실행은 최신부터 (커밋, 그 job 의 결과)로 적는다. 커밋 이름은 a < b < c 순서이고 x 는 조상이 아니다."""

    def baseline(self, runs, event="push", job="backend"):
        other = "frontend" if job == "backend" else "backend"

        def api(path):
            if "/jobs" not in path:
                self.assertIn("branch=main", path)
                return {"workflow_runs": [
                    {"id": i, "event": event, "head_sha": sha} for i, (sha, _) in enumerate(runs)]}
            result = runs[int(path.split("/runs/")[1].split("/")[0])][1]
            # 다른 job 의 결과는 판단에 쓰지 않는다.
            return {"jobs": [{"name": "badges", "conclusion": "failure"}, {"name": "build", "conclusion": "success"},
                             {"name": other, "conclusion": "success"}, {"name": job, "conclusion": result}]}

        found = find_baseline(job, "o/r", "main", "head", "99", api, lambda commit, _: commit != "x")
        return found and found["head_sha"]

    def test_table(self):
        for name, runs, expected in [
            ("앞 실행이 통과", [("b", "success"), ("a", "success")], "b"),
            ("앞 실행이 실패", [("b", "failure"), ("a", "success")], "a"),
            ("실패 뒤에 문서 커밋", [("c", "skipped"), ("b", "failure"), ("a", "success")], "a"),
            ("앞 실행이 진행 중", [("b", None), ("a", "success")], "a"),
            ("앞 실행이 취소됨", [("b", "cancelled"), ("a", "success")], "a"),
            ("조상이 아닌 커밋", [("x", "success"), ("a", "success")], "a"),
            ("같은 커밋의 다른 실행", [("head", "success"), ("a", "success")], "a"),
            ("통과한 실행이 없음", [("b", "failure")], None),
            ("실행이 없음", [], None),
        ]:
            for job in ("backend", "frontend"):
                with self.subTest(name, job=job):
                    self.assertEqual(expected, self.baseline(runs, job=job))

    def test_pull_request_run_from_a_fork_named_main_is_ignored(self):
        self.assertIsNone(self.baseline([("a", "success")], event="pull_request"))


class FallbackTest(unittest.TestCase):
    def outputs(self, **env):
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder, "output")
            env = {"GITHUB_OUTPUT": str(output), "GITHUB_SHA": "HEAD", "PATH": os.environ["PATH"], **env}
            with mock.patch.dict(os.environ, env, clear=True), contextlib.redirect_stdout(io.StringIO()):
                select_tests.main()
            return output.read_text(encoding="utf-8")

    EVERYTHING = "backend=true\nfull=true\ntasks=build jacocoTestReport\nfrontend=true\n"

    def test_manual_run_selects_everything(self):
        self.assertEqual(self.EVERYTHING, self.outputs(GITHUB_EVENT_NAME="workflow_dispatch"))

    def test_error_selects_everything(self):
        with mock.patch.object(select_tests, "github_api", side_effect=OSError("no network")):
            self.assertEqual(self.EVERYTHING, self.outputs(GITHUB_EVENT_NAME="push"))

    def test_missing_baseline_selects_everything(self):
        env = {"GITHUB_EVENT_NAME": "push", "GITHUB_REPOSITORY": "o/r", "GITHUB_REF_NAME": "main", "GITHUB_RUN_ID": "1"}
        with mock.patch.object(select_tests, "find_baseline", return_value=None):
            self.assertEqual(self.EVERYTHING, self.outputs(**env))


class FrontendTest(unittest.TestCase):
    ENV = {"GITHUB_EVENT_NAME": "push", "GITHUB_SHA": "head", "GITHUB_REPOSITORY": "o/r",
           "GITHUB_REF_NAME": "main", "GITHUB_RUN_ID": "1"}

    def test_changes_since_the_last_run_that_passed_the_frontend_decide(self):
        run = {"id": 7, "html_url": "u", "head_sha": "base"}
        for paths, expected in [
            (["frontend/src/main.tsx"], True),
            (["docs/a.md", "platform/scenario-contract/src/main/openapi/contract.yaml"], True),
            (["platform/scenario-contract/src/main/openapi/examples/ticketing-manifest.json"], True),
            ([".github/workflows/ci.yml"], True),
            ([".github/scripts/select_tests.py"], True),
            (["platform/gateway/a", "infra/compose.yaml", "docs/frontend/a.md", CONTRACT], False),
            ([], False),
        ]:
            with self.subTest(paths=paths), \
                    mock.patch.object(select_tests, "find_baseline", return_value=run) as baseline, \
                    mock.patch.object(select_tests, "changed_files", return_value=paths) as changed:
                self.assertEqual(expected, select_tests.decide_frontend(self.ENV)[0])
                self.assertEqual("frontend", baseline.call_args.args[0])
                changed.assert_called_once_with("base", "head")


class ChangedFilesTest(unittest.TestCase):
    def test_lists_both_sides_of_a_rename_and_non_ascii_names(self):
        with tempfile.TemporaryDirectory() as folder:
            def git(*args):
                identity = ("-c", "user.name=t", "-c", "user.email=t@t", "-c", "core.hooksPath=/dev/null")
                subprocess.run(["git", *identity, *args], cwd=folder, check=True, capture_output=True)

            git("init", "-q")
            Path(folder, "old.txt").write_text("same content\n" * 20)
            git("add", "-A")
            git("commit", "-qm", "1")
            Path(folder, "old.txt").rename(Path(folder, "새 이름.txt"))
            git("add", "-A")
            git("commit", "-qm", "2")
            self.assertEqual({"old.txt", "새 이름.txt"}, set(changed_files("HEAD~1", "HEAD", cwd=folder)))


if __name__ == "__main__":
    unittest.main()
