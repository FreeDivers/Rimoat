"""Read-only audit of packaged translations, resource references, and catalog label coverage.

Run: python -B tools/audit_i18n.py
Prints JSON to stdout and returns nonzero for structural resource errors, disallowed
i18n patterns (AppStrings literal/Chinese fallbacks, localizedLabel Chinese literals, and
U+00B7 separators), and Chinese UX writing redlines (AGENTS.md section 5.2). Catalog
coverage and Japanese Han matches are reported for review.
No databases, assets, resources, or user data are modified.
"""

from collections import Counter
import json
from pathlib import Path
import re
import sqlite3
import sys
import xml.etree.ElementTree as ET
import zlib

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "core-i18n/src/main/res"
SOURCES = sorted(ROOT.glob("*/src/main/java/org/qinyan/rimoat"))
LOCALES = ("values", "values-en", "values-zh", "values-b+zh+Hant", "values-ja")
EXPECTED_TAGS = {"zh-CN", "zh-Hant", "en", "ja"}
HAN = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff]")
KOTLIN_COMMENT_OR_STRING = re.compile(
    r'//[^\n]*|/\*[\s\S]*?\*/|"""([\s\S]*?)"""|"([^"\n\\]*(?:\\.[^"\n\\]*)*)"'
)
APP_STRINGS_LITERAL_ARGUMENT = re.compile(
    r'AppStrings\.get\(\s*(?:org\.qinyan\.rimoat\.)?R\.string\.(\w+)\s*,\s*'
    r'("""[\s\S]*?"""|"(?:\\.|[^"\\])*")'
)
LOCALIZED_LABEL_CHINESE_LITERAL = re.compile(
    r'(?:org\.qinyan\.rimoat\.i18n\.)?localizedLabel\(\s*'
    r'("""[\s\S]*?"""|"(?:\\.|[^"\\])*")'
)
FORMAT = re.compile(r"%(?:(\d+)\$)?([-#+ 0,(<]*)(?:\d+)?(?:\.\d+)?([tT][a-zA-Z]|[a-zA-Z%])")
REFERENCE = re.compile(r"(?<![\w.])(?:org\.qinyan\.rimoat\.)?R\.(string|plurals)\.(\w+)")
LANGUAGE_NAMES = {"settings_language_traditional_chinese", "language_chinese", "language_english", "language_japanese"}
CHINESE_UX_LOCALES = ("values-zh", "values-b+zh+Hant")
UX_BANNED_TERMS = tuple(sorted({
    "不是", "而是", "不仅", "不僅", "重新定义", "重新定義", "不止于", "不止於", "先别急着", "先別急著",
    "咱", "就是说", "就是說", "摸清", "要稳", "要穩", "开小差", "開小差", "宝子", "寶子", "小主",
    "赋能", "賦能", "抓手", "闭环", "閉環", "心智", "丝滑", "絲滑", "沉浸式", "保驾护航", "保駕護航",
    "第二大脑", "第二大腦",
    "不完全", "不足以证明", "不足以證明", "不能证明", "不能證明", "不能仅凭", "不能僅憑",
    "只能证明", "只能證明", "不能只看", "不能只凭", "不能只憑", "不能仅看", "不能僅看",
    "不能做", "不足以说明", "不足以說明", "不必然", "并非", "並非", "并不是", "並不是",
    "不是说", "不是說", "尚不能", "不代表", "不能据此", "不能據此", "不等于", "不等於",
    "不意味着", "不意味著", "不能确认", "不能確認", "不能简单", "不能簡單", "不构成", "不構成",
    "不能", "不一定", "不能把", "不保证", "不保證", "更准确地说", "更準確地說", "不能承诺", "不能承諾",
    "无法证明", "無法證明", "不能确定", "不能確定", "不能当作", "不能當作", "无法说明", "無法說明",
    "不能断定", "不能斷定", "不能仅靠", "不能僅靠", "并不能", "並不能", "不能说明", "不能說明",
    "不能推出", "不能断言", "不能斷言", "不能视为", "不能視為", "只能说明", "只能說明",
    "不能认定", "不能認定", "并不", "並不", "不等同于", "不等同於", "不证明", "不證明",
}, key=len, reverse=True))
UX_MECHANICAL_SYNTAX = re.compile(
    r"您|进行.{1,8}操作|進行.{1,8}操作|完成.{1,8}配置|实现.{1,8}功能|實現.{1,8}功能"
    r"|被(?:系统|系統)?成功|没有.{1,10}也没有|沒有.{1,10}也沒有|[~～]|[哦呢呀][。！？!?]?$"
)
UX_LOW_LEVEL_JARGON = re.compile(
    r"认领|認領|端点|端點|句柄|音频焦点|音訊焦點|编码器|編碼器|PCM|回滚|回滾"
    r"|回退中断|回退中斷|提交的导入|提交的匯入|无法提交|無法提交|字节|位元組"
    r"|标识|識別碼|缓冲区|緩衝區|完整性校验|完整性驗證|UsbManager"
)
UX_REDUNDANT_DISCLAIMER = re.compile(
    r"数据未更新|資料未更新|原文件已保留|原檔案已保留|原遥控器已保留|原遙控器已保留"
    r"|原码库已保留|原碼庫已保留|原配置已保留|原設定已保留|未被修改|未受影响|未受影響"
    r"|保留现状|保留現狀"
)
EN_UX_REDLINES = re.compile(
    r"(?i)ConsumerIrManager|UsbManager|START_LEARN|\bPCM\b|audio focus|claim\b[^\n]{0,30}\binterface"
    r"|\bendpoints?\b|\bencoder\b|integrity verification|committed import|buffer response|checksum"
    r"|\b(?:remote|button|widget|device) IDs?\b|data was not changed|current data was not modified"
    r"|current data has been protected|the original(?: remote)? was kept|original configuration was kept"
    r"|original changes were kept|nothing was changed"
)
JA_UX_REDLINES = re.compile(
    r"ConsumerIrManager|UsbManager|START_LEARN|PCM|オーディオフォーカス|インターフェースを取得"
    r"|エンドポイント|エンコーダー|整合性検証|確定済みの?インポート|バッファー応答"
    r"|(?:リモコン|ボタン|ウィジェット|USB 機器)\s*ID|データは変更されていません"
    r"|元の(?:ファイル|リモコン|ライブラリ|設定)は保持されています|元の設定を保持しました"
    r"|現在のデータは保護されています"
)


def relative(path):
    return path.relative_to(ROOT).as_posix()


def resource_text(element):
    return "".join(element.itertext())


def load_resources(directory, errors):
    entries = {}
    for path in sorted((RES / directory).glob("*.xml")):
        try:
            tree = ET.parse(path)
        except ET.ParseError as error:
            errors.append({"kind": "xml_parse", "file": relative(path), "detail": str(error)})
            continue
        for element in tree.getroot():
            if element.tag not in {"string", "plurals"}:
                continue
            key = element.tag + "/" + element.attrib["name"]
            if key in entries:
                errors.append({"kind": "duplicate_resource", "locale": directory, "key": key})
            values = {"value": resource_text(element)} if element.tag == "string" else {
                item.attrib["quantity"]: resource_text(item) for item in element.findall("item")
            }
            if element.tag == "plurals" and len(values) != len(element.findall("item")):
                errors.append({"kind": "duplicate_plural_quantity", "locale": directory, "key": key})
            entries[key] = {
                "file": relative(path), "values": values,
                "formatted": element.attrib.get("formatted", "true"),
                "translatable": element.attrib.get("translatable", "true"),
            }
    return entries


def placeholders(value):
    """Compare argument identities/types while allowing translated argument order/repetition."""
    signature = set()
    implicit = 0
    previous = None
    for match in FORMAT.finditer(value):
        index, flags, conversion = match.groups()
        if conversion in {"%", "n"}:
            continue
        if "<" in flags:
            argument = previous
        elif index:
            argument = int(index)
        else:
            implicit += 1
            argument = implicit
        signature.add((argument, conversion.lower()))
        previous = argument
    return sorted(signature, key=lambda pair: (pair[0] or 0, pair[1]))


def audit_resources(errors):
    bundles = {locale: load_resources(locale, errors) for locale in LOCALES}
    baseline = bundles["values"]
    for locale, entries in bundles.items():
        missing = sorted(key for key in baseline.keys() - entries.keys()
                         if baseline[key]["translatable"] != "false")
        extra = sorted(entries.keys() - baseline.keys())
        if missing or extra:
            errors.append({"kind": "resource_coverage", "locale": locale, "missing": missing, "extra": extra})
        for key, entry in entries.items():
            if key.startswith("plurals/"):
                required = {"one", "other"} if locale in {"values", "values-en"} else {"other"}
                missing_quantities = sorted(required - entry["values"].keys())
                if missing_quantities:
                    errors.append({"kind": "plural_coverage", "locale": locale, "key": key, "missing": missing_quantities})
            if key not in baseline:
                continue
            base = baseline[key]
            if locale == "values-en" and any(entry[field] != base[field] for field in ("values", "formatted", "translatable")):
                errors.append({"kind": "default_english_mismatch", "key": key})
            if base["formatted"] == "false":
                continue
            source_value = base["values"].get("value", base["values"].get("other", ""))
            expected = placeholders(source_value)
            for quantity, value in entry["values"].items():
                actual = placeholders(value)
                if actual != expected:
                    errors.append({"kind": "placeholder_mismatch", "locale": locale, "key": key,
                                   "quantity": quantity, "expected": expected, "actual": actual})
    reference_count = 0
    source_files = 0
    for path in sorted(ROOT.glob("*/src/*/java/**/*.kt")):
        source_files += 1
        for line, text in enumerate(path.read_text(encoding="utf-8-sig").splitlines(), 1):
            for kind, name in REFERENCE.findall(text):
                reference_count += 1
                key = kind + "/" + name
                if key not in baseline:
                    errors.append({"kind": "missing_source_resource", "file": relative(path), "line": line, "key": key})
    config = ROOT / "app/src/main/res/xml/locales_config.xml"
    configured = [element.attrib["{http://schemas.android.com/apk/res/android}name"] for element in ET.parse(config).getroot()]
    if set(configured) != EXPECTED_TAGS or len(configured) != len(EXPECTED_TAGS):
        errors.append({"kind": "locale_config", "expected": sorted(EXPECTED_TAGS), "actual": configured})
    manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot().find("application")
    if manifest is None or manifest.attrib.get("{http://schemas.android.com/apk/res/android}localeConfig") != "@xml/locales_config":
        errors.append({"kind": "manifest_locale_config"})
    suspicious = {"english_han_values": [], "japanese_identical_to_chinese_candidates": []}
    for locale in ("values-en", "values-ja"):
        for key, entry in bundles[locale].items():
            if key.split("/", 1)[1] in LANGUAGE_NAMES:
                continue
            for quantity, value in entry["values"].items():
                if not HAN.search(value):
                    continue
                item = {"key": key, "quantity": quantity, "value": value}
                if locale == "values-en":
                    suspicious["english_han_values"].append(item)
                else:
                    chinese = bundles["values-zh"].get(key, {}).get("values", {})
                    if value == chinese.get(quantity, chinese.get("other")):
                        suspicious["japanese_identical_to_chinese_candidates"].append(item)
    if suspicious["english_han_values"]:
        errors.append({"kind": "english_contains_han", "count": len(suspicious["english_han_values"])})
    return bundles, {
        "locales": {locale: {"strings": sum(key.startswith("string/") for key in entries),
                              "plurals": sum(key.startswith("plurals/") for key in entries),
                              "shared_nontranslatable_fallbacks": sum(
                                  key not in entries and entry["translatable"] == "false" for key, entry in baseline.items()
                              )} for locale, entries in bundles.items()},
        "configured_tags": configured, "source_files": source_files, "source_resource_references": reference_count,
        "literal_review": suspicious,
        "literal_review_note": "Japanese shares Han spellings with Chinese. Identical values are candidates for human review, not automatic failures; language names are excluded.",
    }


def catalog_translation_maps():
    """Read the narrow Kotlin mapping declarations instead of duplicating the catalog taxonomy."""
    legacy = (ROOT / "core-data/src/main/java/org/qinyan/rimoat/data/LegacyLabelMap.kt").read_text("utf-8")
    labels = (ROOT / "core-i18n/src/main/java/org/qinyan/rimoat/i18n/ButtonKeyLabels.kt").read_text("utf-8")
    resources = dict(re.findall(r'ButtonKey\.(\w+)\s*->\s*R\.string\.(\w+)', labels))
    translated = {label: resources[key] for label, key in
                  re.findall(r'"([^"\n]+)"\s+to\s+ButtonKey\.(\w+)', legacy) if key in resources}
    catalog_labels = (ROOT / "core-i18n/src/main/java/org/qinyan/rimoat/i18n/CatalogKeyLabels.kt").read_text("utf-8")
    fallback_resources = dict(re.findall(
        r'CatalogFallbackLabel\.(\w+)\s*->\s*R\.string\.(\w+)', catalog_labels))
    translated.update({label: fallback_resources[key] for label, key in re.findall(
        r'"([^"\n]+)"\s*->\s*CatalogFallbackLabel\.(\w+)', legacy) if key in fallback_resources})
    translated["OK"] = "control_ok"
    catalog = legacy
    typed_block = catalog.split("private val catalogAliases", 1)[1].split("private val catalogLabelAliases", 1)[0]
    typed = {}
    for number, mappings in re.findall(r'(-?\d+)\s+to\s+mapOf\((.*?)\)', typed_block, re.S):
        typed[int(number)] = dict(re.findall(r'"([^"\n]+)"\s+to\s+"([^"\n]+)"', mappings))
    alias_block = catalog.split("private val catalogLabelAliases", 1)[1].split("private val catalogCanonicalNames", 1)[0]
    aliases = dict(re.findall(r'"([^"\n]+)"\s+to\s+"([^"\n]+)"', alias_block))
    return translated, typed, aliases


def audit_catalog(bundles):
    database = ROOT / "app/src/main/assets/catalog_v1.db"
    translated, typed, aliases = catalog_translation_maps()
    summaries = {}
    # mode=ro explicitly prevents SQLite journal/schema/data writes.
    with sqlite3.connect(database.as_uri() + "?mode=ro", uri=True) as connection:
        for legacy in (0, 1):
            occurrences = chinese_occurrences = translated_occurrences = key_sets = 0
            chinese_names = set()
            unresolved = Counter()
            unresolved_types = Counter()
            examples = {}
            for (blob,) in connection.execute("SELECT data FROM key_sets WHERE legacy=?", (legacy,)):
                key_sets += 1
                for row in json.loads(zlib.decompress(blob)):
                    occurrences += 1
                    key_type, label = row[0], (row[1] or "").strip()
                    if not HAN.search(label):
                        continue
                    chinese_occurrences += 1
                    chinese_names.add(label)
                    normalized = typed.get(key_type, {}).get(label, aliases.get(label, label))
                    is_digit = key_type in range(10) and label in {str(key_type), f"数字键 {key_type}", f"数字键{key_type}"}
                    is_preset = re.fullmatch(r"开机_(制冷|制热)_(\d{2})度", label) is not None
                    key = translated.get(normalized)
                    english = bundles["values-en"].get("string/" + (key or ""), {}).get("values", {}).get("value", normalized)
                    if is_digit or is_preset or not HAN.search(english):
                        translated_occurrences += 1
                    else:
                        unresolved[label] += 1
                        unresolved_types[key_type] += 1
                        examples.setdefault(label, key_type)
            summaries["current" if legacy == 0 else "legacy"] = {
                "key_sets": key_sets, "key_occurrences": occurrences,
                "han_label_occurrences": chinese_occurrences, "distinct_han_labels": len(chinese_names),
                "translated_han_occurrences_estimate": translated_occurrences,
                "untranslated_han_occurrences_estimate": sum(unresolved.values()),
                "untranslated_distinct_han_labels_estimate": len(unresolved),
                "top_untranslated_labels": [{"label": label, "occurrences": count, "example_key_type": examples[label]}
                                             for label, count in unresolved.most_common(20)],
                "untranslated_occurrences_by_key_type": dict(sorted(unresolved_types.items())),
            }
    return {
        "asset": relative(database), "read_only": True, "sets": summaries,
        "method": "Static estimate of source label display translation using legacy metadata, stable ButtonKey resources and packaged English resources. Runtime category construction and normalized profile labels can differ.",
        "boundary": "Manufacturer/custom catalog labels without a reviewed semantic mapping remain source text. Negative shape/color IDs and shifted legacy IDs are not replaced solely from numeric type. User-entered names/labels are preserved; database assets are not rewritten.",
    }


def strip_kotlin_comments(text):
    return KOTLIN_COMMENT_OR_STRING.sub(
        lambda m: " " if m.group(1) is None and m.group(2) is None else m.group(0),
        text,
    )


def kotlin_string_literals(text):
    for match in KOTLIN_COMMENT_OR_STRING.finditer(text):
        if match.group(1) is not None:
            yield match.group(1)
        elif match.group(2) is not None:
            yield match.group(2)


def audit_ui_i18n_counts(bundles, errors):
    app_strings_literal_argument = 0
    app_strings_chinese_fallback = 0
    localized_label_chinese_literal = 0
    for path in sorted(f for source in SOURCES for f in source.rglob("*.kt")):
        cleaned = strip_kotlin_comments(path.read_text(encoding="utf-8-sig"))
        for match in APP_STRINGS_LITERAL_ARGUMENT.finditer(cleaned):
            app_strings_literal_argument += 1
            line = cleaned.count("\n", 0, match.start()) + 1
            if HAN.search(match.group(2)):
                app_strings_chinese_fallback += 1
                errors.append({
                    "kind": "app_strings_chinese_fallback",
                    "file": relative(path),
                    "line": line,
                    "key": match.group(1),
                })
            else:
                errors.append({
                    "kind": "app_strings_literal_argument",
                    "file": relative(path),
                    "line": line,
                    "key": match.group(1),
                })
        for match in LOCALIZED_LABEL_CHINESE_LITERAL.finditer(cleaned):
            if HAN.search(match.group(1)):
                localized_label_chinese_literal += 1
                line = cleaned.count("\n", 0, match.start()) + 1
                errors.append({
                    "kind": "localized_label_chinese_literal",
                    "file": relative(path),
                    "line": line,
                })

    ui_and_widget_literals = {}
    for scope in ("ui", "widget"):
        count = 0
        for path in sorted(f for source in SOURCES for f in (source / scope).rglob("*.kt")):
            for literal in kotlin_string_literals(path.read_text(encoding="utf-8-sig")):
                if HAN.search(literal):
                    count += 1
        ui_and_widget_literals[scope] = count

    resource_u00b7 = 0
    for locale, entries in bundles.items():
        for key, entry in entries.items():
            for quantity, value in entry["values"].items():
                if "\u00b7" in value:
                    resource_u00b7 += 1
                    errors.append({
                        "kind": "resource_u00b7",
                        "locale": locale,
                        "key": key,
                        "quantity": quantity,
                    })

    ux_copy_violations = 0
    for locale in CHINESE_UX_LOCALES:
        for key, entry in bundles.get(locale, {}).items():
            if entry.get("translatable") == "false":
                continue
            for quantity, value in entry["values"].items():
                matched_term = next((term for term in UX_BANNED_TERMS if term in value), None)
                if matched_term:
                    ux_copy_violations += 1
                    errors.append({
                        "kind": "ux_copy_banned_term",
                        "locale": locale,
                        "key": key,
                        "quantity": quantity,
                        "match": matched_term,
                    })
                for kind, pattern in (
                    ("ux_copy_mechanical_syntax", UX_MECHANICAL_SYNTAX),
                    ("ux_copy_low_level_jargon", UX_LOW_LEVEL_JARGON),
                    ("ux_copy_redundant_disclaimer", UX_REDUNDANT_DISCLAIMER),
                ):
                    hit = pattern.search(value)
                    if hit:
                        ux_copy_violations += 1
                        errors.append({
                            "kind": kind,
                            "locale": locale,
                            "key": key,
                            "quantity": quantity,
                            "match": hit.group(0),
                        })

    for locale, pattern in (("values", EN_UX_REDLINES), ("values-en", EN_UX_REDLINES), ("values-ja", JA_UX_REDLINES)):
        for key, entry in bundles.get(locale, {}).items():
            if entry.get("translatable") == "false":
                continue
            for quantity, value in entry["values"].items():
                hit = pattern.search(value)
                if hit:
                    ux_copy_violations += 1
                    errors.append({
                        "kind": "ux_copy_multilang_redline",
                        "locale": locale,
                        "key": key,
                        "quantity": quantity,
                        "match": hit.group(0),
                    })

    return {
        "app_strings_get_literal_argument": app_strings_literal_argument,
        "app_strings_get_chinese_fallback": app_strings_chinese_fallback,
        "localized_label_chinese_literal": localized_label_chinese_literal,
        "resource_u00b7": resource_u00b7,
        "chinese_ux_copy_violations": ux_copy_violations,
        "ui_and_widget_chinese_literals": {
            "total": sum(ui_and_widget_literals.values()),
            **ui_and_widget_literals,
        },
    }


def audit():
    errors = []
    bundles, resources = audit_resources(errors)
    counts = audit_ui_i18n_counts(bundles, errors)
    return {"status": "PASS" if not errors else "FAIL", "resources": resources,
            "ui_i18n_counts": counts,
            "catalog": audit_catalog(bundles), "errors": errors}


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    result = audit()
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(bool(result["errors"]))
