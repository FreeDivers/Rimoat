"""Exercise the release workflow, PR CI gate, and core regression suite without publishing."""

import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import textwrap
import unittest
import zipfile

TOOLS_DIR = Path(__file__).resolve().parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import core_regression_suite as suite  # noqa: E402
import verify_elf_page_size as elf_verifier  # noqa: E402


ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/release.yml"
CI_WORKFLOW = ROOT / ".github/workflows/ci.yml"
GITIGNORE = ROOT / ".gitignore"

KEY_LINE = re.compile(r"^([A-Za-z0-9_.-]+):(?:\s+(.*))?$")


def _parse_scalar(raw: str):
    value = raw.strip()
    if not value:
        return None
    if value.startswith("[") and value.endswith("]"):
        inner = value[1:-1].strip()
        if not inner:
            return []
        return [_parse_scalar(part) for part in inner.split(",")]
    if (value.startswith('"') and value.endswith('"')) or (value.startswith("'") and value.endswith("'")):
        if len(value) < 2:
            raise ValueError(f"Unclosed quoted scalar: {raw!r}")
        return value[1:-1]
    if value == "true":
        return True
    if value == "false":
        return False
    return value


def parse_workflow_yaml(text: str) -> dict:
    """Parse GitHub Actions workflow YAML strictly using the Python standard library."""
    raw_lines = text.splitlines()
    for line_no, raw_line in enumerate(raw_lines, 1):
        leading = raw_line[: len(raw_line) - len(raw_line.lstrip(" \t"))]
        if "\t" in leading:
            raise ValueError(f"Tab indentation is not allowed in YAML (line {line_no})")

    total = len(raw_lines)

    def next_significant(index: int) -> int:
        while index < total:
            stripped = raw_lines[index].strip()
            if stripped and not stripped.startswith("#"):
                return index
            index += 1
        return total

    def parse_block_scalar(start_index: int, parent_indent: int) -> tuple[str, int]:
        collected: list[str] = []
        index = start_index
        block_indent: int | None = None
        while index < total:
            line = raw_lines[index]
            if not line.strip():
                collected.append("")
                index += 1
                continue
            indent = len(line) - len(line.lstrip(" "))
            if indent <= parent_indent:
                break
            if block_indent is None:
                block_indent = indent
            collected.append(line[block_indent:] if indent >= block_indent else line.lstrip(" "))
            index += 1
        while collected and collected[-1] == "":
            collected.pop()
        return "\n".join(collected) + ("\n" if collected else ""), index

    def parse_block(index: int, min_indent: int):
        index = next_significant(index)
        if index >= total:
            return None, index
        line = raw_lines[index]
        indent = len(line) - len(line.lstrip(" "))
        if indent < min_indent:
            return None, index
        content = line[indent:]
        if content.startswith("- ") or content == "-":
            return parse_sequence(index, indent)
        return parse_mapping(index, indent)

    def parse_sequence(index: int, seq_indent: int) -> tuple[list, int]:
        items: list = []
        while True:
            index = next_significant(index)
            if index >= total:
                break
            line = raw_lines[index]
            indent = len(line) - len(line.lstrip(" "))
            if indent < seq_indent:
                break
            if indent != seq_indent:
                raise ValueError(f"Unexpected sequence indentation at line {index + 1}")
            content = line[indent:]
            if not (content.startswith("- ") or content == "-"):
                break
            remainder = content[2:] if content.startswith("- ") else ""
            item_indent = seq_indent + 2
            key_match = KEY_LINE.match(remainder)
            if key_match:
                item: dict = {}
                key, rest = key_match.group(1), key_match.group(2)
                index += 1
                if rest is None or rest == "":
                    value, index = parse_block(index, item_indent + 1)
                elif rest == "|":
                    value, index = parse_block_scalar(index, item_indent)
                else:
                    value = _parse_scalar(rest)
                item[key] = value
                more, index = parse_mapping(index, item_indent, existing=item)
                items.append(more)
            elif remainder:
                items.append(_parse_scalar(remainder))
                index += 1
            else:
                value, index = parse_block(index + 1, item_indent)
                items.append(value)
        return items, index

    def parse_mapping(index: int, map_indent: int, existing: dict | None = None) -> tuple[dict, int]:
        mapping: dict = existing if existing is not None else {}
        while True:
            index = next_significant(index)
            if index >= total:
                break
            line = raw_lines[index]
            indent = len(line) - len(line.lstrip(" "))
            if indent < map_indent:
                break
            if indent != map_indent:
                raise ValueError(f"Unexpected mapping indentation at line {index + 1}")
            content = line[indent:]
            if content.startswith("- ") or content == "-":
                break
            match = KEY_LINE.match(content)
            if not match:
                raise ValueError(f"Invalid mapping line {index + 1}: {content!r}")
            key, rest = match.group(1), match.group(2)
            if key in mapping:
                raise ValueError(f"Duplicate YAML key {key!r} at line {index + 1}")
            index += 1
            if rest is None or rest == "":
                value, index = parse_block(index, map_indent + 1)
            elif rest == "|":
                value, index = parse_block_scalar(index, map_indent)
            else:
                value = _parse_scalar(rest)
            mapping[key] = value
        return mapping, index

    parsed, next_index = parse_block(0, 0)
    if next_significant(next_index) != total or not isinstance(parsed, dict):
        raise ValueError("Workflow YAML must parse cleanly into a top-level mapping")
    return parsed


def evaluate_release_job_gate(
    workflow_doc: dict,
    *,
    dependency_results: dict[str, str],
    github_ref: str,
) -> bool:
    """Evaluate locally whether build-and-release is allowed to run under GitHub Actions semantics."""
    job = workflow_doc["jobs"]["build-and-release"]
    needs = job.get("needs", [])
    if isinstance(needs, str):
        needs = [needs]
    deps_succeeded = all(dependency_results.get(dep) == "success" for dep in needs)
    condition = str(job.get("if", "success()")).strip()
    if condition == "success() && startsWith(github.ref, 'refs/tags/v')":
        return deps_succeeded and github_ref.startswith("refs/tags/v")
    raise AssertionError(f"Unexpected release job condition: {condition!r}")


class ReleaseWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.workflow = WORKFLOW.read_text(encoding="utf-8")
        match = re.search(
            r"      - name: Prepare release artifact\n        run: \|\n(.*?)(?=\n      - name:)",
            self.workflow,
            re.DOTALL,
        )
        self.assertIsNotNone(match)
        self.script = textwrap.dedent(match.group(1))
        self.temporary = tempfile.TemporaryDirectory(prefix="release-workflow-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.output = self.root / "app/build/outputs/apk/release"
        self.output.mkdir(parents=True)
        self.apk = self.output / "app-release.apk"
        self.apk.write_bytes(b"apk fixture")
        sdk = self.root / "android sdk"
        analyzer = sdk / "cmdline-tools/latest/bin/apkanalyzer"
        analyzer.parent.mkdir(parents=True)
        analyzer.write_text(
            '#!/usr/bin/env bash\n'
            '[[ "$#" == 3 && "$1" == manifest && "$2" == version-name && -f "$3" ]] || exit 2\n'
            'printf "%s\\n" "$TEST_APK_VERSION"\n'
            'exit "${TEST_ANALYZER_EXIT:-0}"\n',
            encoding="utf-8",
        )
        analyzer.chmod(0o755)
        self.environment = dict(os.environ, ANDROID_HOME=sdk.as_posix())
        self.bash = shutil.which("bash")
        if self.bash is None and os.name == "nt":
            candidate = Path(os.environ.get("ProgramFiles", "")) / "Git/bin/bash.exe"
            if candidate.is_file():
                self.bash = str(candidate)
        self.assertIsNotNone(self.bash, "Bash is required to test the Ubuntu release workflow")

    def prepare(self, tag, version, analyzer_exit=0):
        result = subprocess.run(
            [self.bash, "--noprofile", "--norc", "-e", "-o", "pipefail", "-c", self.script],
            cwd=self.root,
            env=dict(self.environment, GITHUB_REF_NAME=tag, TEST_APK_VERSION=version,
                     TEST_ANALYZER_EXIT=str(analyzer_exit)),
            capture_output=True,
            text=True,
            timeout=15,
        )
        return result, self.output / f"Rimoat-{tag}.apk"

    def test_matching_stable_and_prerelease_apks_are_prepared(self):
        for version in ("1.2.0", "1.2.0-rc1"):
            with self.subTest(version=version):
                result, artifact = self.prepare(f"v{version}", version)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual(self.apk.read_bytes(), artifact.read_bytes())

    def test_mismatched_versions_fail_before_preparing_artifact(self):
        for version in ("1.1.0", "1.2", "1.2.0-rc1", ""):
            with self.subTest(version=version):
                result, artifact = self.prepare("v1.2.0", version)
                self.assertNotEqual(0, result.returncode)
                self.assertFalse(artifact.exists())

    def test_prerelease_tag_requires_matching_apk_suffix(self):
        result, artifact = self.prepare("v1.2.0-rc1", "1.2.0")
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(artifact.exists())

    def test_analyzer_failure_stops_release_even_with_matching_output(self):
        result, artifact = self.prepare("v1.2.0", "1.2.0", analyzer_exit=1)
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(artifact.exists())

    def test_missing_apk_stops_release(self):
        self.apk.unlink()
        result, artifact = self.prepare("v1.2.0", "1.2.0")
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(artifact.exists())

    def test_release_action_marks_tags_containing_hyphen_as_prereleases(self):
        release_step = self.workflow.split("      - name: Create GitHub Release\n", 1)[1]
        self.assertRegex(release_step, r"(?m)^          prerelease: \$\{\{ contains\(github\.ref_name, '-'\) \}\}$")

    def test_artifact_validation_runs_after_build_and_before_publication(self):
        self.assertLess(self.workflow.index("- name: Build release APK"),
                        self.workflow.index("- name: Prepare release artifact"))
        self.assertLess(self.workflow.index("- name: Prepare release artifact"),
                        self.workflow.index("- name: Create GitHub Release"))


class WorkflowSecurityAndGatingTest(unittest.TestCase):
    def setUp(self):
        self.ci_text = CI_WORKFLOW.read_text(encoding="utf-8")
        self.release_text = WORKFLOW.read_text(encoding="utf-8")
        self.ci = parse_workflow_yaml(self.ci_text)
        self.release = parse_workflow_yaml(self.release_text)

    def test_yaml_parser_rejects_tabs_and_duplicate_keys(self):
        with self.assertRaises(ValueError):
            parse_workflow_yaml("name: bad\n\tpermissions:\n  contents: read\n")
        with self.assertRaises(ValueError):
            parse_workflow_yaml("name: dup\nname: dup2\n")

    def test_ci_workflow_uses_read_only_permissions_and_shared_selector_without_secrets_or_roborazzi(self):
        self.assertEqual({"branches": ["main"]}, self.ci["on"]["push"])
        self.assertIn("pull_request", self.ci["on"])
        self.assertIn("workflow_call", self.ci["on"])
        self.assertEqual({"contents": "read"}, self.ci["permissions"])
        self.assertEqual(
            "${{ github.event_name == 'pull_request' }}",
            self.ci["concurrency"]["cancel-in-progress"],
        )

        jobs = self.ci["jobs"]
        self.assertEqual(["core-regression"], list(jobs.keys()))
        job = jobs["core-regression"]
        self.assertEqual("ubuntu-latest", job["runs-on"])
        self.assertEqual({"contents": "read"}, job["permissions"])

        steps = {step["name"]: step for step in job["steps"]}
        self.assertEqual("actions/checkout@v4", steps["Checkout repository"]["uses"])
        self.assertTrue(steps["Checkout repository"]["with"]["lfs"])
        self.assertEqual("actions/setup-java@v4", steps["Set up JDK 21"]["uses"])
        self.assertEqual("temurin", steps["Set up JDK 21"]["with"]["distribution"])
        self.assertEqual("21", steps["Set up JDK 21"]["with"]["java-version"])
        self.assertIn("sdkmanager", steps["Accept Android SDK licenses"]["run"])
        self.assertEqual("gradle/actions/setup-gradle@v4", steps["Set up Gradle"]["uses"])
        self.assertEqual(
            "python3 -B tools/core_regression_suite.py",
            steps["Run core regression suite"]["run"],
        )
        self.assertEqual(
            "./gradlew :app:assembleRelease --console=plain -q",
            steps["Build unsigned release APK"]["run"],
        )
        elf_step = steps["Verify 16KB ELF page alignment"]["run"]
        self.assertIn("tools/verify_elf_page_size.py", elf_step)
        self.assertIn("app/build/outputs/apk/release/app-release-unsigned.apk", elf_step)
        self.assertIn("app/build/intermediates/cxx/RelWithDebInfo", elf_step)
        self.assertIn("--require-lib librimoat_encoder.so", elf_step)
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            self.assertIn(f"--require-abi {abi}", elf_step)

        self.assertNotIn("secrets.", self.ci_text)
        self.assertNotIn("keystore.properties", self.ci_text)
        for forbidden in ("recordRoborazzi", "verifyRoborazzi", "compareRoborazzi", "gh-release"):
            self.assertNotIn(forbidden, self.ci_text)

    def test_release_workflow_gates_publishing_on_shared_core_regression_and_isolates_secrets(self):
        self.assertEqual({"push": {"tags": ["v*"]}}, self.release["on"])
        self.assertEqual({"contents": "read"}, self.release["permissions"])

        jobs = self.release["jobs"]
        self.assertEqual(["core-regression", "build-and-release"], list(jobs.keys()))

        regression_job = jobs["core-regression"]
        self.assertEqual("./.github/workflows/ci.yml", regression_job["uses"])
        self.assertEqual({"contents": "read"}, regression_job["permissions"])
        self.assertNotIn("secrets", regression_job)
        referenced_path = ROOT / regression_job["uses"].removeprefix("./")
        self.assertEqual(CI_WORKFLOW, referenced_path)
        self.assertTrue(referenced_path.is_file())

        release_job = jobs["build-and-release"]
        self.assertEqual(["core-regression"], release_job["needs"])
        self.assertEqual(
            "success() && startsWith(github.ref, 'refs/tags/v')",
            release_job["if"],
        )
        self.assertEqual("ubuntu-latest", release_job["runs-on"])
        self.assertEqual({"contents": "write"}, release_job["permissions"])

        steps = {step["name"]: step for step in release_job["steps"]}
        self.assertEqual(
            "./gradlew :app:assembleRelease --console=plain -q",
            steps["Build release APK"]["run"],
        )
        release_elf_step = steps["Verify 16KB ELF page alignment"]["run"]
        self.assertIn("tools/verify_elf_page_size.py", release_elf_step)
        self.assertIn("app/build/outputs/apk/release/app-release.apk", release_elf_step)
        self.assertEqual("always()", steps["Clean up signing files"]["if"])
        self.assertEqual("softprops/action-gh-release@v2", steps["Create GitHub Release"]["uses"])
        self.assertEqual(
            "${{ hashFiles('RELEASE_NOTES.md') != '' && 'RELEASE_NOTES.md' || '' }}",
            steps["Create GitHub Release"]["with"]["body_path"],
        )
        self.assertEqual(
            "${{ hashFiles('RELEASE_NOTES.md') == '' }}",
            steps["Create GitHub Release"]["with"]["generate_release_notes"],
        )

        # Verify signing secrets appear exclusively in the original signing step.
        signing_step = steps["Configure release signing"]
        expected_secrets = {
            "KEYSTORE_BASE64": "${{ secrets.RELEASE_KEYSTORE_BASE64 }}",
            "STORE_PASSWORD": "${{ secrets.RELEASE_STORE_PASSWORD }}",
            "KEY_ALIAS": "${{ secrets.RELEASE_KEY_ALIAS }}",
            "KEY_PASSWORD": "${{ secrets.RELEASE_KEY_PASSWORD }}",
        }
        self.assertEqual(expected_secrets, signing_step["env"])

        all_secret_refs = re.findall(r"secrets\.[A-Za-z0-9_]+", self.release_text)
        self.assertEqual(
            [
                "secrets.RELEASE_KEYSTORE_BASE64",
                "secrets.RELEASE_STORE_PASSWORD",
                "secrets.RELEASE_KEY_ALIAS",
                "secrets.RELEASE_KEY_PASSWORD",
            ],
            all_secret_refs,
        )
        for name, step in steps.items():
            if name != "Configure release signing":
                self.assertNotIn("secrets.", str(step))

    def test_release_gate_blocks_publication_on_regression_failure_or_non_tag_ref(self):
        self.assertFalse(
            evaluate_release_job_gate(
                self.release,
                dependency_results={"core-regression": "failure"},
                github_ref="refs/tags/v2.2.0",
            )
        )
        self.assertFalse(
            evaluate_release_job_gate(
                self.release,
                dependency_results={"core-regression": "cancelled"},
                github_ref="refs/tags/v2.2.0",
            )
        )
        self.assertFalse(
            evaluate_release_job_gate(
                self.release,
                dependency_results={"core-regression": "success"},
                github_ref="refs/heads/main",
            )
        )
        for tag_ref in ("refs/tags/v2.2.0", "refs/tags/v2.2.0-rc1"):
            with self.subTest(tag_ref=tag_ref):
                self.assertTrue(
                    evaluate_release_job_gate(
                        self.release,
                        dependency_results={"core-regression": "success"},
                        github_ref=tag_ref,
                    )
                )


class CoreRegressionSuiteTest(unittest.TestCase):
    def _write_passing_reports(self, root: Path, overrides: dict[str, tuple[int, int, int, int]] | None = None,
                               omit: set[str] | None = None):
        overrides = overrides or {}
        omit = omit or set()
        for mod_suite in suite.MODULE_SUITES:
            report_dir = root / mod_suite.report_dir
            report_dir.mkdir(parents=True, exist_ok=True)
            for selector in mod_suite.tests:
                fqcn = selector.class_name
                if fqcn in omit:
                    continue
                tests, failures, errors, skipped = overrides.get(fqcn, (2, 0, 0, 0))
                cases = "".join(
                    f'<testcase name="case_{i}" classname="{fqcn}" time="0.01"/>'
                    for i in range(tests)
                )
                xml_body = (
                    '<?xml version="1.0" encoding="UTF-8"?>\n'
                    f'<testsuite name="{fqcn}" tests="{tests}" skipped="{skipped}" '
                    f'failures="{failures}" errors="{errors}" time="0.02">\n'
                    f"{cases}\n"
                    "</testsuite>\n"
                )
                (report_dir / f"TEST-{fqcn}.xml").write_text(xml_body, encoding="utf-8")

    def test_suite_definition_and_lfs_assets_are_valid_in_repository(self):
        self.assertEqual([], suite.validate_suite_definition(ROOT))
        self.assertEqual([], suite.verify_lfs_assets(ROOT))

    def test_screenshots_are_gitignored_and_ci_suite_contains_only_standalone_functional_tests(self):
        gitignore = GITIGNORE.read_text(encoding="utf-8")
        self.assertIn("/app/src/test/screenshots/*", gitignore)
        for mod_suite in suite.MODULE_SUITES:
            self.assertNotIn("roborazzi", mod_suite.task.lower())
            for selector in mod_suite.tests:
                self.assertNotIn("roborazzi", selector.class_name.lower())

    def test_gradle_command_builder_uses_plain_quiet_flags_and_exact_class_filters(self):
        for mod_suite in suite.MODULE_SUITES:
            posix_cmd = suite.build_gradle_command(mod_suite, ROOT, is_windows=False)
            self.assertEqual("./gradlew", posix_cmd[0])
            self.assertEqual(mod_suite.task, posix_cmd[1])
            self.assertEqual(["--console=plain", "-q"], posix_cmd[-2:])
            for selector in mod_suite.tests:
                self.assertIn(selector.class_name, posix_cmd)

            win_cmd = suite.build_gradle_command(mod_suite, ROOT, is_windows=True)
            self.assertTrue(win_cmd[0].endswith("gradlew.bat"))
            self.assertEqual(posix_cmd[1:], win_cmd[1:])

    def test_clear_stale_junit_reports_removes_only_previous_test_xmls(self):
        with tempfile.TemporaryDirectory(prefix="stale-xml-") as tmp:
            report_dir = Path(tmp)
            stale = report_dir / "TEST-org.qinyan.rimoat.StaleTest.xml"
            keep = report_dir / "notes.txt"
            stale.write_text("<testsuite/>", encoding="utf-8")
            keep.write_text("keep", encoding="utf-8")
            removed = suite.clear_stale_junit_reports(report_dir)
            self.assertEqual(1, removed)
            self.assertFalse(stale.exists())
            self.assertTrue(keep.exists())

    def test_verify_junit_reports_passes_when_every_filter_matches_and_passes(self):
        expected_classes = sum(len(mod_suite.tests) for mod_suite in suite.MODULE_SUITES)
        app_classes = {
            selector.class_name
            for mod_suite in suite.MODULE_SUITES
            if mod_suite.module == "app"
            for selector in mod_suite.tests
        }
        for required in (
            "org.qinyan.rimoat.ui.motion.MotionConventionGuardTest",
            "org.qinyan.rimoat.data.update.AppUpdateRepositoryTest",
            "org.qinyan.rimoat.ui.viewmodel.AppUpdateViewModelTest",
            "org.qinyan.rimoat.OpenSourceLicensesTest",
        ):
            self.assertIn(required, app_classes)
        with tempfile.TemporaryDirectory(prefix="junit-pass-") as tmp:
            tmp_root = Path(tmp)
            self._write_passing_reports(tmp_root)
            result = suite.verify_junit_reports(tmp_root)
            self.assertEqual("PASS", result["status"])
            self.assertEqual(expected_classes, result["total_classes"])
            self.assertEqual(expected_classes * 2, result["total_tests"])
            self.assertEqual([], result["errors"])

            proc = subprocess.run(
                [sys.executable, "-B", str(TOOLS_DIR / "core_regression_suite.py"),
                 "--verify-reports-only", "--repo-root", str(tmp_root)],
                capture_output=True,
                text=True,
                timeout=15,
            )
            self.assertEqual(0, proc.returncode, proc.stderr)

    def test_verify_junit_reports_fails_on_missing_class_zero_tests_failure_error_or_skip(self):
        target = "org.qinyan.rimoat.AcTimerStateTest"
        scenarios = [
            ("missing_report", {}, {target}, "missing_report"),
            ("zero_matched_tests", {target: (0, 0, 0, 0)}, set(), "zero_matched_tests"),
            ("failure", {target: (2, 1, 0, 0)}, set(), "test_failures"),
            ("error", {target: (2, 0, 1, 0)}, set(), "test_failures"),
            ("skipped", {target: (2, 0, 0, 1)}, set(), "skipped_tests"),
        ]
        for label, overrides, omit, expected_kind in scenarios:
            with self.subTest(scenario=label):
                with tempfile.TemporaryDirectory(prefix=f"junit-{label}-") as tmp:
                    tmp_root = Path(tmp)
                    self._write_passing_reports(tmp_root, overrides=overrides, omit=omit)
                    result = suite.verify_junit_reports(tmp_root)
                    self.assertEqual("FAIL", result["status"])
                    kinds = [err["kind"] for err in result["errors"]]
                    self.assertIn(expected_kind, kinds)

                    proc = subprocess.run(
                        [sys.executable, "-B", str(TOOLS_DIR / "core_regression_suite.py"),
                         "--verify-reports-only", "--repo-root", str(tmp_root)],
                        capture_output=True,
                        text=True,
                        timeout=15,
                    )
                    self.assertNotEqual(0, proc.returncode)

    def test_verify_lfs_assets_rejects_unmaterialized_lfs_pointer(self):
        with tempfile.TemporaryDirectory(prefix="lfs-pointer-") as tmp:
            tmp_root = Path(tmp)
            for rel_path, magic in suite.LFS_ASSETS:
                target = tmp_root / rel_path
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(magic + b"payload")
            pointer_target = tmp_root / suite.LFS_ASSETS[0][0]
            pointer_target.write_bytes(
                b"version https://git-lfs.github.com/spec/v1\noid sha256:0000\nsize 123\n"
            )
            errors = suite.verify_lfs_assets(tmp_root)
            self.assertEqual(
                [{"kind": "lfs_pointer_not_checked_out", "path": suite.LFS_ASSETS[0][0]}],
                errors,
            )


def _synthetic_elf(is_64bit: bool, segments: list[tuple[int, int, int]]) -> bytes:
    """Build a minimal valid little-endian ELF32/ELF64 binary with given (p_offset, p_vaddr, p_align) PT_LOAD segments."""
    if is_64bit:
        e_phoff = 64
        e_phentsize = 56
        header = bytearray(64)
        header[0:4] = b"\x7fELF"
        header[4] = 2  # ELFCLASS64
        header[5] = 1  # ELFDATA2LSB
        header[6] = 1  # EV_CURRENT
        struct.pack_into("<HHIQQQIHHHHHH", header, 16, 3, 183, 1, 0, e_phoff, 0, 0, 64, e_phentsize, len(segments), 0, 0, 0)
        ph_table = b"".join(
            struct.pack("<IIQQQQQQ", 1, 5, p_offset, p_vaddr, p_vaddr, 0x100, 0x100, p_align)
            for p_offset, p_vaddr, p_align in segments
        )
        return bytes(header) + ph_table

    e_phoff = 52
    e_phentsize = 32
    header = bytearray(52)
    header[0:4] = b"\x7fELF"
    header[4] = 1  # ELFCLASS32
    header[5] = 1  # ELFDATA2LSB
    header[6] = 1  # EV_CURRENT
    struct.pack_into("<HHIIIIIHHHHHH", header, 16, 3, 40, 1, 0, e_phoff, 0, 0, 52, e_phentsize, len(segments), 0, 0, 0)
    ph_table = b"".join(
        struct.pack("<IIIIIIII", 1, p_offset, p_vaddr, p_vaddr, 0x100, 0x100, 5, p_align)
        for p_offset, p_vaddr, p_align in segments
    )
    return bytes(header) + ph_table


class ElfPageAlignmentVerifierTest(unittest.TestCase):
    def test_cmake_configures_16kb_page_size_and_hidden_visibility(self):
        cmake = (ROOT / "app/src/main/cpp/CMakeLists.txt").read_text(encoding="utf-8")
        self.assertIn("-Wl,-z,max-page-size=16384", cmake)
        self.assertIn("-fvisibility=hidden", cmake)

    def test_bundled_jnilibs_satisfy_16kb_alignment(self):
        report = elf_verifier.verify_paths(dir_paths=[ROOT / "app/src/main/jniLibs"])
        self.assertEqual("PASS", report["status"], report)
        self.assertGreaterEqual(report["checked_libraries"], 2)

    def test_elf64_and_elf32_alignment_pass_and_fail_cases(self):
        for is_64 in (True, False):
            good = _synthetic_elf(is_64, [(0x0, 0x0, 0x4000), (0x4120, 0x8120, 0x4000)])
            res_good = elf_verifier.inspect_elf_bytes(good, "librimoat_encoder.so", require_exact_16k=True)
            self.assertEqual([], res_good["errors"])

            bad_4k = _synthetic_elf(is_64, [(0x0, 0x0, 0x1000)])
            res_4k = elf_verifier.inspect_elf_bytes(bad_4k, "librimoat_encoder.so", require_exact_16k=True)
            self.assertEqual(["invalid_pt_load_alignment"], [e["kind"] for e in res_4k["errors"]])

            bad_mod = _synthetic_elf(is_64, [(0x1000, 0x2000, 0x4000)])
            res_mod = elf_verifier.inspect_elf_bytes(bad_mod, "librimoat_encoder.so", require_exact_16k=True)
            self.assertEqual(["misaligned_vaddr_offset"], [e["kind"] for e in res_mod["errors"]])

        elf_64k = _synthetic_elf(True, [(0x0, 0x0, 0x10000)])
        self.assertEqual([], elf_verifier.inspect_elf_bytes(elf_64k, "libother.so", require_exact_16k=False)["errors"])
        self.assertEqual(
            ["invalid_pt_load_alignment"],
            [e["kind"] for e in elf_verifier.inspect_elf_bytes(elf_64k, "librimoat_encoder.so", require_exact_16k=True)["errors"]],
        )

    def test_verify_apk_enforces_required_abis_and_libraries(self):
        good_64 = _synthetic_elf(True, [(0x0, 0x0, 0x4000)])
        good_32 = _synthetic_elf(False, [(0x0, 0x0, 0x4000)])
        bad_64 = _synthetic_elf(True, [(0x0, 0x0, 0x1000)])
        with tempfile.TemporaryDirectory(prefix="elf-apk-") as tmp:
            apk = Path(tmp) / "test.apk"
            with zipfile.ZipFile(apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/librimoat_encoder.so", good_64)
                zf.writestr("lib/armeabi-v7a/librimoat_encoder.so", good_32)
                zf.writestr("lib/x86_64/librimoat_encoder.so", good_64)
                zf.writestr("lib/x86/librimoat_encoder.so", good_32)
            passed = elf_verifier.verify_apk(
                apk,
                require_libs=("librimoat_encoder.so",),
                require_abis=("arm64-v8a", "armeabi-v7a", "x86_64", "x86"),
            )
            self.assertEqual("PASS", passed["status"], passed)

            bad_apk = Path(tmp) / "bad.apk"
            with zipfile.ZipFile(bad_apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/librimoat_encoder.so", bad_64)
            failed = elf_verifier.verify_apk(
                bad_apk,
                require_libs=("librimoat_encoder.so",),
                require_abis=("arm64-v8a", "armeabi-v7a"),
            )
            self.assertEqual("FAIL", failed["status"])
            kinds = {e["kind"] for e in failed["errors"]}
            self.assertIn("invalid_pt_load_alignment", kinds)
            self.assertIn("missing_required_abi", kinds)


if __name__ == "__main__":
    unittest.main()
