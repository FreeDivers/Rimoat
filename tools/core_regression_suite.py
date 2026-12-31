"""Single source of truth for Rimoat's core regression check suite.

Runs static repository audits, executes the selected JVM/Robolectric regression
tests across Gradle modules, and verifies that every configured test filter
matched at least one executed test case with zero failures, errors, or skips.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from typing import Sequence
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]

STATIC_AUDITS: tuple[tuple[str, str], ...] = (
    ("i18n", "tools/audit_i18n.py"),
    ("public_files", "tools/audit_public_files.py"),
    ("brand_assets", "tools/verify_brand_assets.py"),
    ("open_source_licenses", "tools/sync_open_source_licenses.py"),
    ("open_irdb_catalog", "tools/merge_open_irdb.py"),
    ("release_workflow", "tools/test_release_workflow.py"),
)

REQUIRED_DOMAINS: tuple[str, ...] = (
    "demo_isolation",
    "hardware_protocols",
    "audio_routing",
    "backup",
    "pairing",
    "control_state",
    "timer",
    "quick_tile",
    "widget_concurrency",
    "module_boundary",
    "ui_conventions",
    "app_update",
    "licenses",
)

LFS_ASSETS: tuple[tuple[str, bytes], ...] = (
    ("app/src/main/assets/catalog_v1.db", b"SQLite format 3\x00"),
)

LFS_POINTER_PREFIX = b"version https://git-lfs.github.com/spec/v1"
FORBIDDEN_VISUAL_TOKENS = ("captureRoboImage", "roborazzi", "Roborazzi")


@dataclass(frozen=True)
class TestSelector:
    class_name: str
    domains: tuple[str, ...]


@dataclass(frozen=True)
class ModuleSuite:
    module: str
    task: str
    report_dir: str
    source_dir: str
    tests: tuple[TestSelector, ...]


MODULE_SUITES: tuple[ModuleSuite, ...] = (
    ModuleSuite(
        module="core-model",
        task=":core-model:testDebugUnitTest",
        report_dir="core-model/build/test-results/testDebugUnitTest",
        source_dir="core-model/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.AcTimerStateTest", ("timer",)),
            TestSelector("org.qinyan.rimoat.FavoriteChannelModelTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.CoreModelFoundationTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.IrPulseParsingTest", ("hardware_protocols",)),
        ),
    ),
    ModuleSuite(
        module="core-i18n",
        task=":core-i18n:testDebugUnitTest",
        report_dir="core-i18n/build/test-results/testDebugUnitTest",
        source_dir="core-i18n/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.AppLanguageTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.testing.AppStringsResourceRuleTest", ("ui_conventions",)),
        ),
    ),
    ModuleSuite(
        module="core-ir",
        task=":core-ir:testDebugUnitTest",
        report_dir="core-ir/build/test-results/testDebugUnitTest",
        source_dir="core-ir/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.BuiltInIrTransmitterTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.IrProtocolEncoderTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.MockIrTransmitterTest", ("demo_isolation",)),
            TestSelector("org.qinyan.rimoat.hardware.BuiltInIrCarrierRangeTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.HardwareStateRegressionTest", ("demo_isolation", "hardware_protocols")),
            TestSelector("org.qinyan.rimoat.hardware.IrRobustnessFixesTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.UsbPermissionControllerTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.audio.AudioPcmBuilderTest", ("audio_routing", "hardware_protocols")),
            TestSelector("org.qinyan.rimoat.hardware.learning.UsbLearnerLifecycleTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.serial.SerialConnectionsTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.serial.SerialIrSessionTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.serial.SerialIrSettingsTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.serial.UsbSerialKeepAliveAndLearnerTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.serial.UsbUartProtocolTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.usb.ElkSmartProtocolFormatterTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.usb.ElkSmartSessionTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.usb.ElkSmartUsbTransmitterTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.usb.TiqiaaProtocolFormatterTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.usb.TiqiaaSessionTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.usb.UsbKeepAliveSessionTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.hardware.usb.UsbLearningSessionRegressionTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.learning.AdversarialLearningProtocolStressTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.learning.ElkSmartProtocolTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.learning.HuaweiIrLearnerTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.learning.IrLearnerManagerTest", ("demo_isolation", "hardware_protocols")),
            TestSelector("org.qinyan.rimoat.learning.IrSignalSanitizerTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.learning.MockIrLearnerTest", ("demo_isolation",)),
            TestSelector("org.qinyan.rimoat.learning.TiqiaaProtocolTest", ("hardware_protocols",)),
        ),
    ),
    ModuleSuite(
        module="core-data",
        task=":core-data:testDebugUnitTest",
        report_dir="core-data/build/test-results/testDebugUnitTest",
        source_dir="core-data/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.AcTimerRecordAndPreviewTest", ("timer",)),
            TestSelector("org.qinyan.rimoat.CatalogKeyLabelsTest", ("pairing", "ui_conventions")),
            TestSelector("org.qinyan.rimoat.FlipperIrImporterTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.IrFormatMigrationTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.MigrationRegressionTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.ModelConsistencyTest", ("control_state", "backup")),
            TestSelector("org.qinyan.rimoat.RemoteBackupFavoriteChannelsTest", ("backup", "control_state")),
            TestSelector("org.qinyan.rimoat.RemoteButtonSizeLimitTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.RemoteProfileSerializationTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.RemoteStorageRegressionTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.RimoatRoomMigrationTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.data.AcProtocolEngineRegressionTest", ("pairing", "timer")),
            TestSelector("org.qinyan.rimoat.data.AppColorModeTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.data.OpenIrdbCatalogTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.data.PerfAndDeterminismTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.data.RemoteCommandJournalBenchmarkTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.data.RemoteCommandJournalDurabilityTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.data.SkyworthTimer670Test", ("timer",)),
            TestSelector("org.qinyan.rimoat.i18n.AppErrorMappingTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.learning.AdversarialIrLearnerTest", ("hardware_protocols",)),
        ),
    ),
    ModuleSuite(
        module="core-ui",
        task=":core-ui:testDebugUnitTest",
        report_dir="core-ui/build/test-results/testDebugUnitTest",
        source_dir="core-ui/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.AcPowerLearningSemanticsTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.AcTimerOptionsTest", ("timer",)),
            TestSelector("org.qinyan.rimoat.BrandIndexTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.BrandMonogramTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.ControlAvailabilityTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.DisplayRefreshRateTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.MaterialShapeTokensTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.SerialSettingsDraftTest", ("hardware_protocols",)),
            TestSelector("org.qinyan.rimoat.TimerInputTest", ("timer",)),
            TestSelector("org.qinyan.rimoat.learning.LearnedSignalPersistenceTest", ("demo_isolation",)),
            TestSelector("org.qinyan.rimoat.ui.components.HardwareVolumeKeyDispatcherTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.ui.components.TouchpadKeysTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.ui.components.TransmitterChannelStateTest", ("audio_routing",)),
            TestSelector("org.qinyan.rimoat.ui.components.VolumeKeyActionResolverTest", ("control_state",)),
        ),
    ),
    ModuleSuite(
        module="feature-home",
        task=":feature-home:testDebugUnitTest",
        report_dir="feature-home/build/test-results/testDebugUnitTest",
        source_dir="feature-home/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.ui.screens.HomeHardwareCapabilityTest", ("demo_isolation",)),
        ),
    ),
    ModuleSuite(
        module="feature-control",
        task=":feature-control:testDebugUnitTest",
        report_dir="feature-control/build/test-results/testDebugUnitTest",
        source_dir="feature-control/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.AcTimerDurationFormattingTest", ("timer",)),
            TestSelector("org.qinyan.rimoat.FavoriteChannelConcurrencyTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.FavoriteChannelControlTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.ControlLearningCapabilityAndRepeatTest", ("control_state", "demo_isolation")),
            TestSelector("org.qinyan.rimoat.ControlPanelsPolicyAndViewModelTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.PanelPolicyTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.SimulationIsolationTest", ("control_state", "demo_isolation")),
            TestSelector("org.qinyan.rimoat.TvLazySectionsTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.ui.learning.SingleButtonLearningFlowTest", ("demo_isolation",)),
        ),
    ),
    ModuleSuite(
        module="feature-pairing",
        task=":feature-pairing:testDebugUnitTest",
        report_dir="feature-pairing/build/test-results/testDebugUnitTest",
        source_dir="feature-pairing/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.PairingModelCacheTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.PairingProgressTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.PairingSelectionTest", ("pairing",)),
        ),
    ),
    ModuleSuite(
        module="feature-learning",
        task=":feature-learning:testDebugUnitTest",
        report_dir="feature-learning/build/test-results/testDebugUnitTest",
        source_dir="feature-learning/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModelTest", ("demo_isolation",)),
            TestSelector("org.qinyan.rimoat.ui.learning.LearningApplianceTypeTest", ("demo_isolation",)),
            TestSelector("org.qinyan.rimoat.ui.learning.LearningScenesAndWorkflowTest", ("demo_isolation",)),
            TestSelector("org.qinyan.rimoat.ui.learning.WizardRestorationTest", ("demo_isolation",)),
        ),
    ),
    ModuleSuite(
        module="feature-widget",
        task=":feature-widget:testDebugUnitTest",
        report_dir="feature-widget/build/test-results/testDebugUnitTest",
        source_dir="feature-widget/src/test/java",
        tests=(
            TestSelector("org.qinyan.rimoat.WidgetCommandsTest", ("widget_concurrency",)),
            TestSelector("org.qinyan.rimoat.widget.WidgetActionSchedulerTest", ("widget_concurrency",)),
            TestSelector("org.qinyan.rimoat.widget.WidgetPreviewSizingTest", ("widget_concurrency",)),
        ),
    ),
    ModuleSuite(
        module="app",
        task=":app:testDebugUnitTest",
        report_dir="app/build/test-results/testDebugUnitTest",
        source_dir="app/src/test/java",
        tests=(
            # Application DI graph, module boundaries, and motion conventions
            TestSelector("org.qinyan.rimoat.ApplicationGraphTest", ("module_boundary",)),
            TestSelector("org.qinyan.rimoat.ModuleBoundaryTest", ("module_boundary",)),
            TestSelector("org.qinyan.rimoat.MotionNavigationTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.ui.motion.MotionConventionGuardTest", ("ui_conventions",)),
            # Localization, shortcuts, and quick settings tile
            TestSelector("org.qinyan.rimoat.LocalizedButtonMetadataTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.i18n.AppLanguageResourcesTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.data.RemoteShortcutManagerSyncTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.data.RemoteShortcutManagerTest", ("ui_conventions",)),
            TestSelector("org.qinyan.rimoat.tile.RemoteQuickTileServiceTest", ("quick_tile",)),
            # Audio IR routing, channel selection, and external USB permission
            TestSelector("org.qinyan.rimoat.hardware.audio.AudioIrTransmitterTest", ("audio_routing",)),
            TestSelector("org.qinyan.rimoat.hardware.IrTransmitterManagerMultiSourceTest", ("audio_routing", "hardware_protocols")),
            TestSelector("org.qinyan.rimoat.ui.components.ExternalUsbPermissionTest", ("hardware_protocols",)),
            # Backup round-trip, migration, and rollback
            TestSelector("org.qinyan.rimoat.ButtonKeyMigrationTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.DirectionIdMigrationTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.PortableBackupRestoreLifecycleTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.RemoteBackupRegressionTest", ("backup",)),
            TestSelector("org.qinyan.rimoat.data.CoreDataFoundationTest", ("backup",)),
            # Pairing, search, AC protocols, and saved match conclusions
            TestSelector("org.qinyan.rimoat.AddRemoteLifecycleTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.HomeSearchTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.LegacyBrandSearchTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.PairingMatchQualityEvaluationTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.SavedMatchConclusionsTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.data.AcProtocolStandardSamplesTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.data.AcSignalStoreTest", ("pairing", "timer")),
            TestSelector("org.qinyan.rimoat.data.CapturedCatalogRecallTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.data.CatalogAutoSweepTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.data.CatalogMultiKeyCaptureTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.data.CatalogSignalIndexTest", ("pairing",)),
            TestSelector("org.qinyan.rimoat.data.Protocol670PilotEncoderTest", ("timer",)),
            # Remote control state, recovery, reliability, and learning workflows
            TestSelector("org.qinyan.rimoat.ButtonParityTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.PerfAndReliabilityRegressionTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.RemoteControlViewModelTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.StateRecoveryRegressionTest", ("control_state",)),
            TestSelector("org.qinyan.rimoat.ui.learning.AdversarialPersistenceAndHapticTest", ("demo_isolation",)),
            TestSelector("org.qinyan.rimoat.ui.learning.AdversarialUiWorkflowTest", ("demo_isolation",)),
            TestSelector("org.qinyan.rimoat.ui.viewmodel.TrashViewModelEmptyTrashTest", ("control_state", "backup")),
            # Widget runtime concurrency and convergence
            TestSelector("org.qinyan.rimoat.widget.WidgetAppWidgetManagerSafetyTest", ("widget_concurrency",)),
            TestSelector("org.qinyan.rimoat.widget.WidgetConvergenceTest", ("widget_concurrency",)),
            TestSelector("org.qinyan.rimoat.widget.WidgetPickerLanguageTest", ("widget_concurrency", "ui_conventions")),
            TestSelector("org.qinyan.rimoat.widget.WidgetRuntimeConcurrencyTest", ("widget_concurrency",)),
            # App update explicit proxy consent and state machine
            TestSelector("org.qinyan.rimoat.data.update.AppReleaseTest", ("app_update",)),
            TestSelector("org.qinyan.rimoat.data.update.AppUpdateRepositoryTest", ("app_update",)),
            TestSelector("org.qinyan.rimoat.ui.viewmodel.AppUpdateViewModelTest", ("app_update",)),
            # Open-source license catalog integrity
            TestSelector("org.qinyan.rimoat.OpenSourceLicensesTest", ("licenses",)),
        ),
    ),
)


SUITE_GROUPS: dict[str, tuple[str, ...]] = {
    "core": ("core-model", "core-i18n", "core-ir", "core-data", "core-ui"),
    "features": ("feature-home", "feature-control", "feature-pairing", "feature-learning", "feature-widget"),
    "app": ("app",),
}


def select_module_suites(
    group: str = "all",
    suites: Sequence[ModuleSuite] = MODULE_SUITES,
) -> tuple[ModuleSuite, ...]:
    """Return the subset of module suites belonging to the requested group."""
    if group == "all":
        return tuple(suites)
    if group not in SUITE_GROUPS:
        raise ValueError(f"Unknown test group {group!r}; expected 'all' or one of {sorted(SUITE_GROUPS)}.")
    allowed = set(SUITE_GROUPS[group])
    return tuple(suite for suite in suites if suite.module in allowed)


def build_gradle_command(
    suite: ModuleSuite,
    repo_root: Path = ROOT,
    *,
    is_windows: bool | None = None,
) -> list[str]:
    """Return the exact Gradle command for a single module regression suite."""
    windows = (os.name == "nt") if is_windows is None else is_windows
    wrapper = str(repo_root / "gradlew.bat") if windows else "./gradlew"
    command = [wrapper, suite.task]
    for selector in suite.tests:
        command.extend(["--tests", selector.class_name])
    command.extend(["--console=plain", "-q"])
    return command


def build_batched_gradle_command(
    suites: Sequence[ModuleSuite],
    repo_root: Path = ROOT,
    *,
    is_windows: bool | None = None,
) -> list[str]:
    """Batch multiple module regression suites into one Gradle invocation."""
    if not suites:
        raise ValueError("At least one module suite is required to build a batched Gradle command.")
    windows = (os.name == "nt") if is_windows is None else is_windows
    wrapper = str(repo_root / "gradlew.bat") if windows else "./gradlew"
    command = [wrapper]
    for suite in suites:
        command.append(suite.task)
        for selector in suite.tests:
            command.extend(["--tests", selector.class_name])
    command.extend(["--continue", "--console=plain", "-q"])
    return command


def verify_lfs_assets(repo_root: Path = ROOT) -> list[dict]:
    """Verify required Git LFS assets are present and materialized."""
    errors: list[dict] = []
    for relative_path, expected_magic in LFS_ASSETS:
        asset_path = repo_root / relative_path
        if not asset_path.is_file():
            errors.append({"kind": "missing_lfs_asset", "path": relative_path})
            continue
        header = asset_path.read_bytes()[:64]
        if not header:
            errors.append({"kind": "empty_lfs_asset", "path": relative_path})
        elif header.startswith(LFS_POINTER_PREFIX):
            errors.append({"kind": "lfs_pointer_not_checked_out", "path": relative_path})
        elif not header.startswith(expected_magic):
            errors.append({"kind": "invalid_lfs_asset_header", "path": relative_path})
    return errors


def validate_suite_definition(
    repo_root: Path = ROOT,
    suites: Sequence[ModuleSuite] = MODULE_SUITES,
) -> list[dict]:
    """Statically verify configured modules, exact class names, domains, and non-visual scope."""
    errors: list[dict] = []
    settings_path = repo_root / "settings.gradle.kts"
    included_modules: set[str] = set()
    if settings_path.is_file():
        settings_text = settings_path.read_text(encoding="utf-8")
        included_modules = set(re.findall(r'":([a-zA-Z0-9_-]+)"', settings_text))
    else:
        errors.append({"kind": "missing_settings_gradle", "path": "settings.gradle.kts"})

    seen_classes: set[str] = set()
    covered_domains: set[str] = set()

    for suite in suites:
        if included_modules and suite.module not in included_modules:
            errors.append({"kind": "unknown_gradle_module", "module": suite.module})
        if any(token.lower() in suite.task.lower() for token in ("roborazzi", "record", "verify")):
            errors.append({"kind": "forbidden_visual_task", "module": suite.module, "task": suite.task})
        if not suite.tests:
            errors.append({"kind": "empty_module_suite", "module": suite.module})

        for selector in suite.tests:
            fqcn = selector.class_name
            if fqcn in seen_classes:
                errors.append({"kind": "duplicate_test_selector", "class_name": fqcn})
            seen_classes.add(fqcn)
            covered_domains.update(selector.domains)

            if "roborazzi" in fqcn.lower():
                errors.append({"kind": "forbidden_visual_test_class", "class_name": fqcn})

            parts = fqcn.split(".")
            if len(parts) < 2:
                errors.append({"kind": "invalid_fqcn", "class_name": fqcn})
                continue
            expected_package = ".".join(parts[:-1])
            expected_simple_name = parts[-1]
            source_file = repo_root / suite.source_dir / Path(*parts[:-1]) / f"{expected_simple_name}.kt"
            if not source_file.is_file():
                errors.append({
                    "kind": "missing_test_source",
                    "module": suite.module,
                    "class_name": fqcn,
                    "expected_path": source_file.relative_to(repo_root).as_posix(),
                })
                continue

            source_text = source_file.read_text(encoding="utf-8-sig")
            package_match = re.search(r"^\s*package\s+([\w.]+)", source_text, re.MULTILINE)
            actual_package = package_match.group(1) if package_match else None
            if actual_package != expected_package:
                errors.append({
                    "kind": "package_mismatch",
                    "class_name": fqcn,
                    "expected_package": expected_package,
                    "actual_package": actual_package,
                })

            class_pattern = re.compile(
                rf"^\s*(?:(?:public|internal)\s+)?class\s+{re.escape(expected_simple_name)}\b",
                re.MULTILINE,
            )
            if not class_pattern.search(source_text):
                errors.append({
                    "kind": "class_declaration_mismatch",
                    "class_name": fqcn,
                    "expected_class": expected_simple_name,
                })

            if not re.search(r"@Test\b", source_text):
                errors.append({"kind": "no_test_annotations", "class_name": fqcn})

            for token in FORBIDDEN_VISUAL_TOKENS:
                if token in source_text:
                    errors.append({
                        "kind": "forbidden_visual_dependency",
                        "class_name": fqcn,
                        "token": token,
                    })

    missing_domains = [domain for domain in REQUIRED_DOMAINS if domain not in covered_domains]
    if missing_domains:
        errors.append({"kind": "missing_required_domains", "domains": missing_domains})

    for suite in suites:
        source_root = repo_root / suite.source_dir
        if not source_root.is_dir():
            continue
        for kt_file in sorted(source_root.rglob("*.kt")):
            source_text = kt_file.read_text(encoding="utf-8-sig")
            if any(token in source_text for token in FORBIDDEN_VISUAL_TOKENS):
                continue
            if not re.search(r"@Test\b", source_text):
                continue
            simple_name = kt_file.stem
            class_pattern = re.compile(
                rf"^\s*(?:(?:public|internal)\s+)?class\s+{re.escape(simple_name)}\b",
                re.MULTILINE,
            )
            if not class_pattern.search(source_text):
                continue
            package_match = re.search(r"^\s*package\s+([\w.]+)", source_text, re.MULTILINE)
            if not package_match:
                continue
            fqcn = f"{package_match.group(1)}.{simple_name}"
            if fqcn not in seen_classes:
                errors.append({
                    "kind": "unregistered_non_visual_test",
                    "module": suite.module,
                    "class_name": fqcn,
                    "path": kt_file.relative_to(repo_root).as_posix(),
                })

    return errors


def clear_stale_junit_reports(report_dir: Path) -> int:
    """Remove stale JUnit XML reports before executing tests so every hit is fresh."""
    if not report_dir.is_dir():
        return 0
    removed = 0
    for xml_path in report_dir.glob("TEST-*.xml"):
        if xml_path.is_file():
            xml_path.unlink()
            removed += 1
    return removed


def parse_junit_report_dir(report_dir: Path) -> tuple[dict[str, dict], list[dict]]:
    """Parse Gradle JUnit XML reports under report_dir keyed by testsuite name."""
    suites: dict[str, dict] = {}
    errors: list[dict] = []
    if not report_dir.is_dir():
        return suites, errors

    for xml_path in sorted(report_dir.glob("TEST-*.xml")):
        try:
            root = ET.parse(xml_path).getroot()
        except ET.ParseError as exc:
            errors.append({
                "kind": "xml_parse_error",
                "file": xml_path.name,
                "detail": str(exc),
            })
            continue

        if root.tag == "testsuite":
            suite_nodes = [root]
        elif root.tag == "testsuites":
            suite_nodes = list(root.findall("testsuite"))
        else:
            errors.append({
                "kind": "unexpected_xml_root",
                "file": xml_path.name,
                "tag": root.tag,
            })
            continue

        for node in suite_nodes:
            name = node.attrib.get("name", "").strip()
            if not name:
                errors.append({"kind": "missing_testsuite_name", "file": xml_path.name})
                continue
            try:
                tests = int(node.attrib["tests"])
                failures = int(node.attrib.get("failures", "0"))
                errors_count = int(node.attrib.get("errors", "0"))
                skipped = int(node.attrib.get("skipped", "0"))
                elapsed = float(node.attrib.get("time", "0"))
            except (KeyError, ValueError) as exc:
                errors.append({
                    "kind": "invalid_testsuite_metrics",
                    "file": xml_path.name,
                    "class_name": name,
                    "detail": str(exc),
                })
                continue

            testcases = len(node.findall("testcase"))
            existing = suites.get(name)
            if existing is None:
                suites[name] = {
                    "file": xml_path.name,
                    "tests": tests,
                    "failures": failures,
                    "errors": errors_count,
                    "skipped": skipped,
                    "testcases": testcases,
                    "time_sec": round(elapsed, 3),
                }
            else:
                existing["tests"] += tests
                existing["failures"] += failures
                existing["errors"] += errors_count
                existing["skipped"] += skipped
                existing["testcases"] += testcases
                existing["time_sec"] = round(existing["time_sec"] + elapsed, 3)

    return suites, errors


def verify_junit_reports(
    repo_root: Path = ROOT,
    suites: Sequence[ModuleSuite] = MODULE_SUITES,
) -> dict:
    """Assert every expected test class matched >0 cases with 0 failures, errors, and skips."""
    errors: list[dict] = []
    module_summaries: list[dict] = []
    total_classes = 0
    total_tests = 0
    total_failures = 0
    total_errors = 0
    total_skipped = 0

    for suite in suites:
        report_dir = repo_root / suite.report_dir
        parsed, parse_errors = parse_junit_report_dir(report_dir)
        for err in parse_errors:
            errors.append({"module": suite.module, **err})

        class_results: list[dict] = []
        for selector in suite.tests:
            total_classes += 1
            fqcn = selector.class_name
            metrics = parsed.get(fqcn)
            if metrics is None:
                errors.append({
                    "kind": "missing_report",
                    "module": suite.module,
                    "class_name": fqcn,
                    "detail": "Filter matched 0 executed test cases (no JUnit XML testsuite found).",
                })
                class_results.append({
                    "class_name": fqcn,
                    "domains": list(selector.domains),
                    "matched": False,
                    "tests": 0,
                    "failures": 0,
                    "errors": 0,
                    "skipped": 0,
                })
                continue

            tests = metrics["tests"]
            failures = metrics["failures"]
            errors_count = metrics["errors"]
            skipped = metrics["skipped"]
            testcases = metrics["testcases"]

            total_tests += tests
            total_failures += failures
            total_errors += errors_count
            total_skipped += skipped

            if tests <= 0 or (failures == 0 and errors_count == 0 and testcases <= 0):
                errors.append({
                    "kind": "zero_matched_tests",
                    "module": suite.module,
                    "class_name": fqcn,
                    "tests": tests,
                    "testcases": testcases,
                })
            if failures > 0 or errors_count > 0:
                errors.append({
                    "kind": "test_failures",
                    "module": suite.module,
                    "class_name": fqcn,
                    "failures": failures,
                    "errors": errors_count,
                })
            if skipped > 0:
                errors.append({
                    "kind": "skipped_tests",
                    "module": suite.module,
                    "class_name": fqcn,
                    "skipped": skipped,
                })

            class_results.append({
                "class_name": fqcn,
                "domains": list(selector.domains),
                "matched": tests > 0 and testcases > 0,
                "tests": tests,
                "failures": failures,
                "errors": errors_count,
                "skipped": skipped,
                "time_sec": metrics["time_sec"],
            })

        module_summaries.append({
            "module": suite.module,
            "task": suite.task,
            "report_dir": suite.report_dir,
            "classes": class_results,
        })

    return {
        "status": "PASS" if not errors else "FAIL",
        "total_classes": total_classes,
        "total_tests": total_tests,
        "total_failures": total_failures,
        "total_errors": total_errors,
        "total_skipped": total_skipped,
        "modules": module_summaries,
        "errors": errors,
    }


def plan_summary(
    repo_root: Path = ROOT,
    suites: Sequence[ModuleSuite] = MODULE_SUITES,
    *,
    group: str = "all",
) -> dict:
    """Build a JSON-serializable execution plan without running commands."""
    selected = select_module_suites(group, suites)
    return {
        "group": group,
        "static_audits": [
            {"name": name, "script": script}
            for name, script in STATIC_AUDITS
        ],
        "required_domains": list(REQUIRED_DOMAINS),
        "batched_command": build_batched_gradle_command(selected, repo_root) if selected else [],
        "modules": [
            {
                "module": suite.module,
                "task": suite.task,
                "report_dir": suite.report_dir,
                "command": build_gradle_command(suite, repo_root),
                "tests": [
                    {"class_name": item.class_name, "domains": list(item.domains)}
                    for item in suite.tests
                ],
            }
            for suite in selected
        ],
    }


def _tail_lines(text: str, limit: int = 25) -> str:
    lines = [line for line in text.splitlines() if line.strip()]
    return "\n".join(lines[-limit:])


def run_suite(
    repo_root: Path = ROOT,
    *,
    group: str = "all",
    run_static: bool = True,
    run_gradle: bool = True,
    verify_reports: bool = True,
) -> tuple[int, dict]:
    """Execute the configured checks and return (exit_code, structured_report)."""
    selected_suites = select_module_suites(group)
    report: dict = {
        "status": "PASS",
        "group": group,
        "definition_errors": [],
        "lfs_errors": [],
        "static_audits": [],
        "gradle_runs": [],
        "junit_verification": None,
    }
    failed = False

    if run_static or run_gradle:
        definition_errors = validate_suite_definition(repo_root)
        report["definition_errors"] = definition_errors
        if definition_errors:
            failed = True

        lfs_errors = verify_lfs_assets(repo_root)
        report["lfs_errors"] = lfs_errors
        if lfs_errors:
            failed = True

    if run_static and not failed:
        for name, script in STATIC_AUDITS:
            started = time.monotonic()
            proc = subprocess.run(
                [sys.executable, "-B", str(repo_root / script)],
                cwd=repo_root,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
            elapsed = round(time.monotonic() - started, 2)
            entry = {
                "name": name,
                "script": script,
                "exit_code": proc.returncode,
                "duration_sec": elapsed,
            }
            if proc.returncode != 0:
                entry["stderr_tail"] = _tail_lines(proc.stderr)
                entry["stdout_tail"] = _tail_lines(proc.stdout)
                failed = True
            report["static_audits"].append(entry)

    if run_gradle and not failed:
        cleared = sum(clear_stale_junit_reports(repo_root / suite.report_dir) for suite in selected_suites)
        command = build_batched_gradle_command(selected_suites, repo_root)
        started = time.monotonic()
        proc = subprocess.run(
            command,
            cwd=repo_root,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        elapsed = round(time.monotonic() - started, 2)
        entry = {
            "group": group,
            "modules": [suite.module for suite in selected_suites],
            "tasks": [suite.task for suite in selected_suites],
            "cleared_stale_reports": cleared,
            "exit_code": proc.returncode,
            "duration_sec": elapsed,
        }
        if proc.returncode != 0:
            entry["stderr_tail"] = _tail_lines(proc.stderr)
            entry["stdout_tail"] = _tail_lines(proc.stdout)
            failed = True
        report["gradle_runs"].append(entry)

    if verify_reports and (not run_gradle or report["gradle_runs"]):
        verification = verify_junit_reports(repo_root, suites=selected_suites)
        report["junit_verification"] = verification
        if verification["status"] != "PASS":
            failed = True

    report["status"] = "FAIL" if failed else "PASS"
    return (1 if failed else 0), report


def main(argv: Sequence[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="Run Rimoat's core regression check suite.")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--print-plan", action="store_true", help="Print the shared test plan without executing.")
    mode.add_argument("--static-only", action="store_true", help="Validate suite definition, LFS assets, and static audits only.")
    mode.add_argument("--skip-static", action="store_true", help="Run Gradle regression tests and JUnit XML verification only.")
    mode.add_argument("--verify-reports-only", action="store_true", help="Verify existing JUnit XML reports without running Gradle.")
    parser.add_argument(
        "--group",
        choices=("all", *SUITE_GROUPS.keys()),
        default="all",
        help="Run or verify only the specified module group.",
    )
    parser.add_argument("--repo-root", type=Path, default=ROOT, help="Repository root directory.")
    args = parser.parse_args(argv)

    repo_root = args.repo_root.resolve()
    selected_suites = select_module_suites(args.group)

    if args.print_plan:
        print(json.dumps(plan_summary(repo_root, group=args.group), ensure_ascii=False, indent=2))
        return 0

    if args.verify_reports_only:
        verification = verify_junit_reports(repo_root, suites=selected_suites)
        print(json.dumps(verification, ensure_ascii=False, indent=2))
        return 0 if verification["status"] == "PASS" else 1

    if args.static_only:
        exit_code, report = run_suite(
            repo_root,
            group=args.group,
            run_static=True,
            run_gradle=False,
            verify_reports=False,
        )
        print(json.dumps(report, ensure_ascii=False, indent=2))
        return exit_code

    exit_code, report = run_suite(
        repo_root,
        group=args.group,
        run_static=not args.skip_static,
        run_gradle=True,
        verify_reports=True,
    )
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
