"""Exercise the release workflow, PR CI gate, and core regression suite without publishing."""

import json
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
import sync_open_source_licenses as license_sync  # noqa: E402
import verify_elf_page_size as elf_verifier  # noqa: E402


ROOT = Path(__file__).resolve().parents[1]
WORKFLOW = ROOT / ".github/workflows/release.yml"
CI_WORKFLOW = ROOT / ".github/workflows/ci.yml"
GITIGNORE = ROOT / ".gitignore"

KEY_LINE = re.compile(r"^([A-Za-z0-9_.-]+):(?:\s+(.*))?$")


def _strip_inline_comment(raw: str) -> str:
    """Strip an unquoted YAML inline comment (` #...`) while keeping quoted strings intact."""
    in_single = False
    in_double = False
    i = 0
    while i < len(raw):
        ch = raw[i]
        if ch == "\\" and in_double:
            i += 2
            continue
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single:
            in_double = not in_double
        elif ch == "#" and not in_single and not in_double and (i == 0 or raw[i - 1].isspace()):
            return raw[:i].rstrip()
        i += 1
    return raw.rstrip()


def _parse_scalar(raw: str):
    value = _strip_inline_comment(raw).strip()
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

    def parse_block_scalar(start_index: int, parent_indent: int, style: str) -> tuple[str, int]:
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
        chomp = style[1:] if len(style) > 1 else ""
        if chomp != "+":
            while collected and collected[-1] == "":
                collected.pop()
        if style.startswith(">"):
            body = " ".join(part.strip() for part in collected if part != "")
        else:
            body = "\n".join(collected)
        if not body and not collected:
            return "", index
        if chomp == "-":
            return body, index
        return body + "\n", index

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
                elif rest in ("|", "|-", "|+", ">", ">-", ">+"):
                    value, index = parse_block_scalar(index, item_indent, rest)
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
            elif rest in ("|", "|-", "|+", ">", ">-", ">+"):
                value, index = parse_block_scalar(index, map_indent, rest)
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
            r"      - name: Prepare release artifact\n        run: \|\n(.*?)(?=\n      - name:|\Z)",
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

    def test_configure_release_signing_escapes_java_properties_without_echoing_secrets(self):
        workflow_doc = parse_workflow_yaml(self.workflow)
        steps = {step["name"]: step for step in workflow_doc["jobs"]["build-and-release"]["steps"]}
        signing_script = steps["Configure release signing"]["run"]
        # Provide a working python3 shim when missing or shadowed by the Windows Store alias.
        signing_env = dict(
            self.environment,
            KEYSTORE_BASE64="YWJj",
            STORE_PASSWORD="  a\\b=c:d#e!f\tg\nh\r\u4e2d\U0001f511  ",
            KEY_ALIAS=" #!:=\\alias\t\u00e9",
            KEY_PASSWORD="line1\n  line2\\end=!: #",
        )
        python3_works = False
        if shutil.which("python3") is not None:
            probe = subprocess.run(["python3", "-c", ""], capture_output=True, timeout=5)
            python3_works = probe.returncode == 0
        if not python3_works:
            shim_dir = self.root / "bin"
            shim_dir.mkdir()
            shim = shim_dir / "python3"
            shim.write_text(f'#!/usr/bin/env bash\nexec "{Path(sys.executable).as_posix()}" "$@"\n', encoding="utf-8")
            shim.chmod(0o755)
            signing_env["PATH"] = shim_dir.as_posix() + os.pathsep + signing_env.get("PATH", "")
        script_file = self.root / "configure_release_signing.sh"
        script_file.write_text(signing_script, encoding="utf-8", newline="\n")
        result = subprocess.run(
            [self.bash, "--noprofile", "--norc", "-e", "-o", "pipefail", str(script_file)],
            cwd=self.root,
            env=signing_env,
            capture_output=True,
            text=True,
            timeout=15,
        )
        self.assertEqual(0, result.returncode, result.stderr)
        # Never echo plaintext secrets.
        for key in ("STORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD"):
            self.assertNotIn(signing_env[key], result.stdout + result.stderr)
        self.assertEqual(b"abc", (self.root / "release.jks").read_bytes())

        parsed = _parse_java_properties((self.root / "keystore.properties").read_text(encoding="utf-8"))
        self.assertEqual("release.jks", parsed["storeFile"])
        self.assertEqual(signing_env["STORE_PASSWORD"], parsed["storePassword"])
        self.assertEqual(signing_env["KEY_ALIAS"], parsed["keyAlias"])
        self.assertEqual(signing_env["KEY_PASSWORD"], parsed["keyPassword"])


def _parse_java_properties(text: str) -> dict[str, str]:
    """Decode Java .properties key=value lines including backslash and UTF-16 \\uXXXX escapes."""
    result: dict[str, str] = {}
    for line in text.splitlines():
        if not line.strip() or line.lstrip().startswith(("#", "!")):
            continue
        key, raw_val = line.split("=", 1)
        out: list[str] = []
        i = 0
        # Skip unescaped leading whitespace per java.util.Properties.load().
        while i < len(raw_val) and raw_val[i] in (" ", "\t", "\f"):
            i += 1
        while i < len(raw_val):
            ch = raw_val[i]
            if ch == "\\" and i + 1 < len(raw_val):
                nxt = raw_val[i + 1]
                if nxt == "t":
                    out.append("\t")
                    i += 2
                elif nxt == "n":
                    out.append("\n")
                    i += 2
                elif nxt == "r":
                    out.append("\r")
                    i += 2
                elif nxt == "f":
                    out.append("\f")
                    i += 2
                elif nxt == "u" and i + 5 < len(raw_val):
                    code = int(raw_val[i + 2:i + 6], 16)
                    if 0xD800 <= code <= 0xDBFF and raw_val[i + 6:i + 8] == "\\u":
                        low = int(raw_val[i + 8:i + 12], 16)
                        out.append(chr(0x10000 + ((code - 0xD800) << 10) + (low - 0xDC00)))
                        i += 12
                    else:
                        out.append(chr(code))
                        i += 6
                else:
                    out.append(nxt)
                    i += 2
            else:
                out.append(ch)
                i += 1
        result[key.strip()] = "".join(out)
    return result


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

    def test_yaml_parser_supports_inline_comments_and_folded_or_chomped_scalars(self):
        doc = parse_workflow_yaml(
            "name: Test # workflow name\n"
            "flag: true # enabled\n"
            "folded: >-\n"
            "  first line\n"
            "  second line\n"
            "literal: |-\n"
            "  echo \"#not a comment\"\n"
        )
        self.assertEqual("Test", doc["name"])
        self.assertTrue(doc["flag"])
        self.assertEqual("first line second line", doc["folded"])
        self.assertEqual('echo "#not a comment"', doc["literal"])

    def test_ci_workflow_uses_read_only_permissions_and_shared_selector_without_secrets_or_roborazzi(self):
        expected_ignored_paths = [
            "docs/**",
            "AGENTS.md",
            "DESIGN.md",
            "README.md",
            "README.en.md",
            "RELEASE_NOTES.md",
        ]
        self.assertNotIn("push", self.ci["on"])
        self.assertEqual(expected_ignored_paths, self.ci["on"]["pull_request"]["paths-ignore"])
        self.assertIn("workflow_dispatch", self.ci["on"])
        self.assertIn("workflow_call", self.ci["on"])
        for trigger in ("workflow_dispatch", "workflow_call"):
            build_input = self.ci["on"][trigger]["inputs"]["build_unsigned_release"]
            self.assertEqual("boolean", build_input["type"])
            self.assertFalse(build_input["required"])
            self.assertTrue(build_input["default"])
        self.assertEqual({"contents": "read"}, self.ci["permissions"])
        self.assertEqual(
            "${{ !startsWith(github.ref, 'refs/tags/') }}",
            self.ci["concurrency"]["cancel-in-progress"],
        )

        jobs = self.ci["jobs"]
        self.assertEqual(
            ["static-checks", "unit-tests", "release-lint", "unsigned-release-build"],
            list(jobs.keys()),
        )
        for job_name, job in jobs.items():
            with self.subTest(job=job_name):
                self.assertEqual("ubuntu-latest", job["runs-on"])
                self.assertEqual({"contents": "read"}, job["permissions"])

        static_steps = {step["name"]: step for step in jobs["static-checks"]["steps"]}
        self.assertEqual("actions/checkout@v4", static_steps["Checkout repository"]["uses"])
        self.assertTrue(static_steps["Checkout repository"]["with"]["lfs"])
        self.assertEqual(
            "python3 -B tools/core_regression_suite.py --static-only",
            static_steps["Run static audits"]["run"],
        )

        unit_job = jobs["unit-tests"]
        self.assertEqual(["static-checks"], unit_job["needs"])
        self.assertFalse(unit_job["strategy"]["fail-fast"])
        self.assertEqual(["core", "features", "app"], unit_job["strategy"]["matrix"]["group"])
        unit_steps = {step["name"]: step for step in unit_job["steps"]}
        self.assertEqual("actions/setup-java@v4", unit_steps["Set up JDK 21"]["uses"])
        self.assertEqual("temurin", unit_steps["Set up JDK 21"]["with"]["distribution"])
        self.assertEqual("21", unit_steps["Set up JDK 21"]["with"]["java-version"])
        self.assertIn("sdkmanager", unit_steps["Accept Android SDK licenses"]["run"])
        self.assertEqual("gradle/actions/setup-gradle@v4", unit_steps["Set up Gradle"]["uses"])
        self.assertEqual(
            "python3 -B tools/core_regression_suite.py --skip-static --group ${{ matrix.group }}",
            unit_steps["Run core regression suite"]["run"],
        )

        lint_job = jobs["release-lint"]
        self.assertEqual(["static-checks"], lint_job["needs"])
        lint_steps = {step["name"]: step for step in lint_job["steps"]}
        self.assertEqual("gradle/actions/setup-gradle@v4", lint_steps["Set up Gradle"]["uses"])
        self.assertEqual(
            "./gradlew :app:lintRelease --console=plain -q",
            lint_steps["Run release lint"]["run"],
        )

        unsigned_job = jobs["unsigned-release-build"]
        self.assertEqual(["static-checks"], unsigned_job["needs"])
        self.assertEqual(
            "${{ (github.event_name != 'workflow_call' && github.event_name != 'workflow_dispatch') || inputs.build_unsigned_release }}",
            unsigned_job["if"],
        )
        unsigned_steps = {step["name"]: step for step in unsigned_job["steps"]}
        self.assertEqual("gradle/actions/setup-gradle@v4", unsigned_steps["Set up Gradle"]["uses"])
        self.assertEqual(
            "./gradlew :app:assembleRelease --console=plain -q",
            unsigned_steps["Build unsigned release APK"]["run"],
        )
        elf_step = unsigned_steps["Verify 16KB ELF page alignment"]["run"]
        self.assertIn("tools/verify_elf_page_size.py", elf_step)
        self.assertIn("app/build/outputs/apk/release/app-release-unsigned.apk", elf_step)
        self.assertIn("--forbid-lib librimoat_encoder.so", elf_step)
        self.assertIn("--forbid-lib liblocalirdb.so", elf_step)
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
        self.assertEqual({"build_unsigned_release": False}, regression_job["with"])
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
        self.assertIn("--forbid-lib librimoat_encoder.so", release_elf_step)
        self.assertIn("--forbid-lib liblocalirdb.so", release_elf_step)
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

    def test_suite_groups_partition_module_suites_completely(self):
        grouped_modules = [module for modules in suite.SUITE_GROUPS.values() for module in modules]
        self.assertEqual(len(grouped_modules), len(set(grouped_modules)))
        self.assertEqual(
            {mod_suite.module for mod_suite in suite.MODULE_SUITES},
            set(grouped_modules),
        )
        for group_name, modules in suite.SUITE_GROUPS.items():
            selected = suite.select_module_suites(group_name)
            self.assertEqual(set(modules), {mod_suite.module for mod_suite in selected})
        with self.assertRaises(ValueError):
            suite.select_module_suites("unknown-group")

    def test_batched_gradle_command_builder_batches_tasks_and_filters(self):
        core_suites = suite.select_module_suites("core")
        posix_cmd = suite.build_batched_gradle_command(core_suites, ROOT, is_windows=False)
        self.assertEqual("./gradlew", posix_cmd[0])
        self.assertEqual(["--continue", "--console=plain", "-q"], posix_cmd[-3:])
        for mod_suite in core_suites:
            task_idx = posix_cmd.index(mod_suite.task)
            for selector in mod_suite.tests:
                self.assertGreater(posix_cmd.index(selector.class_name), task_idx)

        win_cmd = suite.build_batched_gradle_command(core_suites, ROOT, is_windows=True)
        self.assertTrue(win_cmd[0].endswith("gradlew.bat"))
        self.assertEqual(posix_cmd[1:], win_cmd[1:])

    def test_verify_junit_reports_supports_group_subset(self):
        core_suites = suite.select_module_suites("core")
        expected_classes = sum(len(mod_suite.tests) for mod_suite in core_suites)
        with tempfile.TemporaryDirectory(prefix="junit-group-") as tmp:
            tmp_root = Path(tmp)
            self._write_passing_reports(tmp_root)
            for app_suite in suite.select_module_suites("app"):
                shutil.rmtree(tmp_root / app_suite.report_dir)
            result = suite.verify_junit_reports(tmp_root, suites=core_suites)
            self.assertEqual("PASS", result["status"])
            self.assertEqual(expected_classes, result["total_classes"])
            proc = subprocess.run(
                [sys.executable, "-B", str(TOOLS_DIR / "core_regression_suite.py"),
                 "--verify-reports-only", "--group", "core", "--repo-root", str(tmp_root)],
                capture_output=True,
                text=True,
                timeout=15,
            )
            self.assertEqual(0, proc.returncode, proc.stderr)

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


def _write_aligned_zip_entry(zf: zipfile.ZipFile, name: str, data: bytes, align: int = 0x4000) -> None:
    """Write a ZIP_STORED entry whose payload starts at a byte offset divisible by `align`."""
    info = zipfile.ZipInfo(name)
    info.compress_type = zipfile.ZIP_STORED
    current_offset = zf.fp.tell()
    data_start_without_extra = current_offset + 30 + len(name.encode("utf-8"))
    pad = (-data_start_without_extra) % align
    if pad:
        if pad < 4:
            pad += align
        info.extra = struct.pack("<HH", 0xD935, pad - 4) + (b"\x00" * (pad - 4))
    zf.writestr(info, data)


class ElfPageAlignmentVerifierTest(unittest.TestCase):
    def test_repository_removes_native_ac_binaries_cmake_bridge_and_ac_states_db(self):
        self.assertFalse((ROOT / "app/src/main/cpp").exists())
        self.assertFalse((ROOT / "app/src/main/jniLibs").exists())
        self.assertFalse((ROOT / "app/src/main/assets/ac_states.db").exists())
        self.assertFalse((ROOT / "core-data/src/main/java/org/qinyan/rimoat/data/NativeAcEncoder.kt").exists())

    def test_verify_apk_rejects_forbidden_native_ac_libraries(self):
        good_64 = _synthetic_elf(True, [(0x0, 0x0, 0x4000)])
        with tempfile.TemporaryDirectory(prefix="elf-forbid-") as tmp:
            clean_apk = Path(tmp) / "clean.apk"
            with zipfile.ZipFile(clean_apk, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                zf.writestr("lib/arm64-v8a/libandroidx.graphics.path.so", good_64)
            clean_report = elf_verifier.verify_apk(
                clean_apk,
                forbid_libs=("librimoat_encoder.so", "liblocalirdb.so"),
            )
            self.assertEqual("PASS", clean_report["status"], clean_report)

            forbidden_apk = Path(tmp) / "forbidden.apk"
            with zipfile.ZipFile(forbidden_apk, "w", compression=zipfile.ZIP_DEFLATED) as zf:
                zf.writestr("lib/arm64-v8a/libandroidx.graphics.path.so", good_64)
                zf.writestr("lib/arm64-v8a/liblocalirdb.so", good_64)
            forbidden_report = elf_verifier.verify_apk(
                forbidden_apk,
                forbid_libs=("librimoat_encoder.so", "liblocalirdb.so"),
            )
            self.assertEqual("FAIL", forbidden_report["status"])
            self.assertIn("forbidden_library_present", {e["kind"] for e in forbidden_report["errors"]})

    def test_elf64_and_elf32_alignment_pass_and_fail_cases(self):
        for is_64 in (True, False):
            good = _synthetic_elf(is_64, [(0x0, 0x0, 0x4000), (0x4120, 0x8120, 0x4000)])
            res_good = elf_verifier.inspect_elf_bytes(good, "librimoat_encoder.so", require_exact_16k=True)
            self.assertEqual([], res_good["errors"])

            bad_4k = _synthetic_elf(is_64, [(0x0, 0x0, 0x1000)])
            res_4k = elf_verifier.inspect_elf_bytes(bad_4k, "librimoat_encoder.so", require_exact_16k=True)
            self.assertEqual(["invalid_pt_load_alignment"], [e["kind"] for e in res_4k["errors"]])

            bad_non_pow2 = _synthetic_elf(is_64, [(0x0, 0x0, 0xC000)])
            res_non_pow2 = elf_verifier.inspect_elf_bytes(bad_non_pow2, "libother.so", require_exact_16k=False)
            self.assertEqual(["invalid_pt_load_alignment"], [e["kind"] for e in res_non_pow2["errors"]])

            bad_mod = _synthetic_elf(is_64, [(0x1000, 0x2000, 0x4000)])
            res_mod = elf_verifier.inspect_elf_bytes(bad_mod, "librimoat_encoder.so", require_exact_16k=True)
            self.assertEqual(["misaligned_vaddr_offset"], [e["kind"] for e in res_mod["errors"]])

        elf_64k = _synthetic_elf(True, [(0x0, 0x0, 0x10000)])
        self.assertEqual([], elf_verifier.inspect_elf_bytes(elf_64k, "libother.so", require_exact_16k=False)["errors"])
        self.assertEqual(
            ["invalid_pt_load_alignment"],
            [e["kind"] for e in elf_verifier.inspect_elf_bytes(elf_64k, "librimoat_encoder.so", require_exact_16k=True)["errors"]],
        )

    def test_verify_apk_checks_zip_stored_16k_data_offset(self):
        good_64 = _synthetic_elf(True, [(0x0, 0x0, 0x4000)])
        with tempfile.TemporaryDirectory(prefix="elf-zip-align-") as tmp:
            aligned_apk = Path(tmp) / "aligned.apk"
            with zipfile.ZipFile(aligned_apk, "w") as zf:
                _write_aligned_zip_entry(zf, "lib/arm64-v8a/libaligned.so", good_64)
            self.assertEqual("PASS", elf_verifier.verify_apk(aligned_apk)["status"])

            misaligned_apk = Path(tmp) / "misaligned.apk"
            with zipfile.ZipFile(misaligned_apk, "w") as zf:
                zf.writestr("lib/arm64-v8a/libmisaligned.so", good_64)
            report = elf_verifier.verify_apk(misaligned_apk)
            self.assertEqual("FAIL", report["status"])
            self.assertIn("misaligned_zip_entry", {e["kind"] for e in report["errors"]})

    def test_verify_apk_enforces_required_abis_and_libraries(self):
        good_64 = _synthetic_elf(True, [(0x0, 0x0, 0x4000)])
        good_32 = _synthetic_elf(False, [(0x0, 0x0, 0x4000)])
        bad_64 = _synthetic_elf(True, [(0x0, 0x0, 0x1000)])
        with tempfile.TemporaryDirectory(prefix="elf-apk-") as tmp:
            apk = Path(tmp) / "test.apk"
            with zipfile.ZipFile(apk, "w") as zf:
                _write_aligned_zip_entry(zf, "lib/arm64-v8a/librimoat_encoder.so", good_64)
                _write_aligned_zip_entry(zf, "lib/armeabi-v7a/librimoat_encoder.so", good_32)
                _write_aligned_zip_entry(zf, "lib/x86_64/librimoat_encoder.so", good_64)
                _write_aligned_zip_entry(zf, "lib/x86/librimoat_encoder.so", good_32)
            passed = elf_verifier.verify_apk(
                apk,
                require_libs=("librimoat_encoder.so",),
                require_abis=("arm64-v8a", "armeabi-v7a", "x86_64", "x86"),
            )
            self.assertEqual("PASS", passed["status"], passed)

            bad_apk = Path(tmp) / "bad.apk"
            with zipfile.ZipFile(bad_apk, "w") as zf:
                _write_aligned_zip_entry(zf, "lib/arm64-v8a/librimoat_encoder.so", bad_64)
            failed = elf_verifier.verify_apk(
                bad_apk,
                require_libs=("librimoat_encoder.so",),
                require_abis=("arm64-v8a", "armeabi-v7a"),
            )
            self.assertEqual("FAIL", failed["status"])
            kinds = {e["kind"] for e in failed["errors"]}
            self.assertIn("invalid_pt_load_alignment", kinds)
            self.assertIn("missing_required_abi", kinds)


class OpenSourceLicenseSyncAndWhitelistTest(unittest.TestCase):
    def test_repository_license_catalog_and_root_gpl3_pass_integrity_check(self):
        declared = license_sync._extract_declared_runtime_dependencies(ROOT)
        self.assertGreater(len(declared), 0)
        report = license_sync.check_catalog(ROOT)
        self.assertEqual("PASS", report["status"], report)
        self.assertEqual("GPL-3.0-or-later", report["project_license"])
        self.assertEqual([], report["errors"])

        with tempfile.TemporaryDirectory(prefix="empty-deps-") as tmp:
            empty_root = Path(tmp)
            catalog_copy = empty_root / "open_source_licenses.json"
            catalog_copy.write_text(
                (ROOT / "app/src/main/assets/open_source_licenses.json").read_text(encoding="utf-8"),
                encoding="utf-8",
            )
            empty_report = license_sync.check_catalog(empty_root, catalog_copy)
            self.assertEqual("FAIL", empty_report["status"])
            self.assertIn("no_declared_dependencies_extracted", {e["kind"] for e in empty_report["errors"]})

        root_license = (ROOT / "LICENSE").read_text(encoding="utf-8").replace("\r\n", "\n")
        self.assertEqual(674, len(root_license.splitlines()))
        self.assertEqual(
            license_sync.ROOT_GPL_3_0_FILE_SHA256,
            license_sync.sha256_text(root_license),
        )
        for readme_name in ("README.md", "README.en.md"):
            readme = (ROOT / readme_name).read_text(encoding="utf-8")
            self.assertIn("License-GPL--3.0", readme)
            self.assertIn("License: GPL-3.0", readme)
            self.assertIn("GPL-3.0-or-later", readme)
            self.assertNotIn("License-Apache--2.0", readme)

    def test_builtin_standard_licenses_have_complete_texts_canonical_urls_and_sha256(self):
        self.assertEqual([], license_sync.verify_builtin_license_registry())
        required_ids = (
            "GPL-3.0",
            "GPL-3.0-or-later",
            "GPL-3.0-only",
            "LGPL-2.1-only",
            "LGPL-2.1-or-later",
            "LGPL-3.0",
            "LGPL-3.0-only",
            "LGPL-3.0-or-later",
            "GPL-2.0-or-later",
            "CC0-1.0",
            "Apache-2.0",
            "CC-BY-SA-3.0",
        )
        for lic_id in required_ids:
            with self.subTest(license=lic_id):
                resolved = license_sync.resolve_standard_license(lic_id)
                self.assertTrue(resolved["url"].startswith("https://"))
                self.assertTrue(resolved["documents"])
                for doc in resolved["documents"]:
                    self.assertGreater(len(doc["text"]), 500)
                    self.assertEqual(doc["sha256"], license_sync.sha256_text(doc["text"]))

    def test_whitelist_accepts_all_bidirectional_gpl3_apache2_compatible_licenses(self):
        generic_doc = "Permissive license notice.\n" + ("Terms and conditions line.\n" * 30)
        generic_hash = license_sync.sha256_text(generic_doc)
        docs = {generic_hash: generic_doc}
        for key, text in license_sync.DOCUMENT_TEXTS.items():
            docs[license_sync.EXPECTED_DOCUMENT_SHA256[key]] = text

        expected_code = {
            "CC0-1.0",
            "Public Domain",
            "Unlicense",
            "0BSD",
            "MIT",
            "BSD-2-Clause",
            "BSD-3-Clause",
            "ISC",
            "Apache-2.0",
            "EPL-2.0",
            "LGPL-2.1-or-later",
            "LGPL-3.0-only",
            "LGPL-3.0-or-later",
            "GPL-2.0-or-later",
            "GPL-3.0-only",
            "GPL-3.0-or-later",
        }
        self.assertTrue(expected_code.issubset(license_sync.COMPATIBLE_CODE_LICENSES))

        for lic in sorted(expected_code):
            with self.subTest(code_license=lic):
                spec = license_sync.STANDARD_LICENSE_SPECS.get(lic)
                doc_refs = (
                    [license_sync.EXPECTED_DOCUMENT_SHA256[k] for k in spec["document_keys"]]
                    if spec
                    else [generic_hash]
                )
                entry = {
                    "id": "org.example:decoder:1.0.0",
                    "name": "Example Decoder",
                    "version": "1.0.0",
                    "license": lic,
                    "licenseUrl": spec["url"] if spec else "https://opensource.org/licenses",
                    "documents": doc_refs,
                }
                self.assertEqual([], license_sync.validate_license_entry(entry, docs))

        for cc_lic in ("CC-BY-3.0", "CC-BY-4.0", "CC-BY-SA-3.0", "CC-BY-SA-4.0"):
            with self.subTest(reference_license=cc_lic):
                spec = license_sync.STANDARD_LICENSE_SPECS.get(cc_lic)
                doc_refs = (
                    [license_sync.EXPECTED_DOCUMENT_SHA256[k] for k in spec["document_keys"]]
                    if spec
                    else [generic_hash]
                )
                ref_entry = {
                    "id": "reference:example/protocol-doc",
                    "name": "Protocol Doc",
                    "version": "1.0",
                    "license": cc_lic,
                    "licenseUrl": "https://creativecommons.org/licenses/",
                    "documents": doc_refs,
                }
                self.assertEqual([], license_sync.validate_license_entry(ref_entry, docs))

                maven_cc_entry = dict(ref_entry, id="org.example:linked-code:1.0.0")
                maven_errors = license_sync.validate_license_entry(maven_cc_entry, docs)
                self.assertIn(
                    "doc_reference_license_on_code_dependency",
                    {e.get("reason") for e in maven_errors},
                )

    def test_validator_and_pom_normalizer_reject_gpl2_only_custom_irdb_and_unknown_licenses(self):
        generic_doc = "Custom terms.\n" + ("Redistribution clause line.\n" * 30)
        generic_hash = license_sync.sha256_text(generic_doc)
        sample_obligation_doc = (
            "Database License\n"
            + ("Redistribution of signal tables is permitted under the following terms.\n" * 12)
            + "Commercial hardware manufacturers must send a free sample of the device and notify the author.\n"
        )
        sample_hash = license_sync.sha256_text(sample_obligation_doc)
        truncated_gpl3 = "GNU GENERAL PUBLIC LICENSE Version 3 summary only.\n" * 15
        truncated_hash = license_sync.sha256_text(truncated_gpl3)
        docs = {
            generic_hash: generic_doc,
            sample_hash: sample_obligation_doc,
            truncated_hash: truncated_gpl3,
        }

        rejected_cases = (
            ("GPL-2.0-only", "org.example:legacy:1.0", generic_hash, "incompatible_license"),
            ("GPL-2.0", "org.example:ambiguous-gpl2:1.0", generic_hash, "incompatible_license"),
            ("GPLv2", "org.example:gplv2:1.0", generic_hash, "incompatible_license"),
            ("LGPL-2.1-only", "org.example:lgpl21-only:1.0", generic_hash, "incompatible_license"),
            ("LGPL-2.1-only", "org.example:lgpl21-only:1.0", generic_hash, "incomplete_standard_license_text"),
            ("AGPL-3.0-only", "org.example:agpl:1.0", generic_hash, "incompatible_license"),
            ("", "org.example:blank:1.0", generic_hash, "incompatible_license"),
            ("   ", "org.example:spaces:1.0", generic_hash, "incompatible_license"),
            ("Unknown", "org.example:unknown:1.0", generic_hash, "incompatible_license"),
            ("irdb", "reference:custom/irdb", generic_hash, "forbidden_custom_license"),
            ("MIT", "reference:probonopd/irdb", generic_hash, "forbidden_custom_license"),
            ("MIT", "reference:vendor/signals", sample_hash, "forbidden_license_obligation"),
            ("GPL-3.0-or-later", "reference:vendor/abridged", truncated_hash, "incomplete_standard_license_text"),
        )
        for lic, entry_id, doc_id, expected_kind in rejected_cases:
            with self.subTest(license=lic, id=entry_id, expected=expected_kind):
                entry = {
                    "id": entry_id,
                    "name": "Test Entry",
                    "version": "1.0",
                    "license": lic,
                    "licenseUrl": "https://example.org/LICENSE",
                    "documents": [doc_id],
                }
                errs = license_sync.validate_license_entry(entry, docs)
                self.assertIn(expected_kind, {e["kind"] for e in errs}, errs)

        for bad_pom in (
            [("GPL-2.0-only", "https://www.gnu.org/licenses/old-licenses/gpl-2.0.txt")],
            [("GNU General Public License, Version 2", "http://www.gnu.org/licenses/gpl-2.0.txt")],
            [("LGPL-2.1-only", "https://www.gnu.org/licenses/old-licenses/lgpl-2.1.txt")],
            [("probonopd/irdb custom license", "https://github.com/probonopd/irdb")],
        ):
            with self.assertRaises(ValueError):
                license_sync.normalize_license("org.example", "bad", bad_pom)

        self.assertEqual(
            ("LGPL-2.1-or-later", license_sync.LGPL_2_1_URL, ("lgpl_2_1",)),
            license_sync.normalize_license("org.example", "ir", [("LGPL-2.1-or-later", "")]),
        )
        self.assertEqual(
            ("GPL-2.0-or-later", license_sync.GPL_2_0_URL, ("gpl_2_0",)),
            license_sync.normalize_license("org.example", "ir", [("GPL-2.0-or-later", "")]),
        )
        self.assertEqual(
            ("CC0-1.0", license_sync.CC0_1_0_URL, ("cc0_1_0",)),
            license_sync.normalize_license("org.example", "ir-db", [("CC0-1.0", "")]),
        )

        with tempfile.TemporaryDirectory(prefix="root-license-check-") as tmp:
            bad_root = Path(tmp)
            (bad_root / "LICENSE").write_text("Apache License Version 2.0 summary\n", encoding="utf-8")
            root_errs = license_sync.check_root_license_file(bad_root)
            self.assertIn("invalid_root_license_sha256", {e["kind"] for e in root_errs})

    def test_lgpl_2_1_only_requires_full_text_and_section3_gpl3_election(self):
        bare_lgpl21 = license_sync.LGPL_2_1_TEXT
        bare_hash = license_sync.sha256_text(bare_lgpl21)
        truncated_with_sec3 = (
            "Relicensed for compatibility with GPL-3.0-or-later under LGPL-2.1 Section 3.\n"
            + ("Summary only.\n" * 45)
        )
        truncated_hash = license_sync.sha256_text(truncated_with_sec3)
        valid_with_sec3 = (
            "Example library (v2.9.0)\n"
            "Licensed under LGPL-2.1-only; relicensed for compatibility with GPL-3.0-or-later under Section 3.\n\n"
            + license_sync.LGPL_2_1_TEXT
        )
        valid_hash = license_sync.sha256_text(valid_with_sec3)
        docs = {
            bare_hash: bare_lgpl21,
            truncated_hash: truncated_with_sec3,
            valid_hash: valid_with_sec3,
        }
        base_entry = {
            "id": "reference:example/lgpl21-lib",
            "name": "Example LGPL-2.1-only",
            "version": "2.9.0",
            "license": "LGPL-2.1-only",
            "licenseUrl": license_sync.LGPL_2_1_URL,
        }

        bare_errs = license_sync.validate_license_entry(dict(base_entry, documents=[bare_hash]), docs)
        self.assertIn("incompatible_license", {e["kind"] for e in bare_errs})
        self.assertIn("lgpl_2_1_only_missing_section3_gpl3_election", {e.get("reason") for e in bare_errs})

        trunc_errs = license_sync.validate_license_entry(dict(base_entry, documents=[truncated_hash]), docs)
        self.assertIn("incomplete_standard_license_text", {e["kind"] for e in trunc_errs})

        self.assertEqual([], license_sync.validate_license_entry(dict(base_entry, documents=[valid_hash]), docs))

        catalog = json.loads((ROOT / "app/src/main/assets/open_source_licenses.json").read_text(encoding="utf-8"))
        ir_entry = next(e for e in catalog["libraries"] if e["id"] == "reference:crankyoldgit/IRremoteESP8266")
        self.assertEqual("2.9.0", ir_entry["version"])
        self.assertEqual("LGPL-2.1-only", ir_entry["license"])
        self.assertEqual([], license_sync.validate_license_entry(ir_entry, catalog["documents"]))


if __name__ == "__main__":
    unittest.main()
