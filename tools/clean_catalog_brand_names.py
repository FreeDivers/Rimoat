"""Clean Chinese-only brand_en values in app/src/main/assets/catalog_v1.db.

Reproducibly replaces Han-character `name_en` entries in `brands` (and mirrors them to
`remotes.brand_en`) using curated English names and deterministic romanization from the
`pinyin` column, preserving every `brand_idx`, verifying `PRAGMA quick_check == ok`, and
synchronizing `catalog_metadata.version`.

Usage:
  python -B tools/clean_catalog_brand_names.py --check
  python -B tools/clean_catalog_brand_names.py
"""

from __future__ import annotations

import argparse
import contextlib
import json
from pathlib import Path
import re
import sqlite3
import sys

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_DB = ROOT / "app/src/main/assets/catalog_v1.db"
TARGET_CATALOG_VERSION = "10"

HAN_RE = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff]")
FULLWIDTH_PUNCT_MAP = str.maketrans({
    "（": " (",
    "）": ") ",
    "，": ", ",
    "。": " ",
    "、": ", ",
    "·": " ",
    "　": " ",
})

UPPERCASE_TOKENS = {
    "DVD", "VCD", "EVD", "LED", "LCD", "OLED", "QLED", "TV", "HD", "UHD",
    "DIY", "CA", "USB", "HDMI", "AV", "CD", "PC", "AC", "IR", "RF", "KTV",
    "OCN", "TECO", "TCL", "ZECO", "ACTO", "BRI", "FAC", "SONY", "SAMPO",
    "TVIX", "TVLX",
}

# Curated English names for well-known brands, regional broadcast operators, and mixed-script entries.
EXACT_ENGLISH_NAMES: dict[int, str] = {
    69: "Chinasat 9",
    486: "OCN Shanghai",
    487: "Guangxi Cable",
    488: "Guizhou Cable",
    491: "Hunan Cable",
    1707: "Ad Display LCD TV",
    1711: "Jiangxi Cable",
    1716: "Corridor Remote Light",
    1717: "HD Media Player",
    1718: "TViX HD Player",
    1719: "Digital Starry Sky",
    1720: "Satellite",
    1721: "Yinshi Digital TV",
    1723: "Network Media Player",
    1724: "Cable TV",
    1731: "Zhuhai Jiuzhou",
    1739: "Chuangjia Digital",
    1745: "Other",
    1751: "Car Audio & Video",
    1753: "Wasu DVN",
    1757: "Generic",
    1766: "Unknown",
    1771: "Blu-ray DVD",
    1795: "Guangdong Cable Network",
    1799: "HD Player",
    1800: "Ningbo Ninghai",
    1806: "Musical Fidelity",
    1833: "Dare Sony",
    1834: "Xintianli Game VCD",
    1838: "Generic Sony",
    1845: "HD",
    1860: "Car DVD",
    1861: "TECO",
    1873: "Foxconn Blu-ray DVD",
    1875: "Lingyun Q3",
    1878: "Guotou DVD",
    1888: "Yexian Cable",
    1891: "Blu-ray EVD",
    1914: "Baidu Yingbang 2S",
    1924: "Internet TV",
    1932: "Yixin Air Purifier",
    1938: "Epson Projector",
    1940: "Fuss Mini Projector",
    1946: "TCL Air Purifier",
    1951: "KWorld",
    1997: "BY-4F Remote",
    1999: "Bell",
    2004: "Sogood DVD",
    2005: "Sanyo",
    2006: "Maite DVD / Liansheng Amp",
    2016: "Foxconn 60-inch",
    2037: "Aite",
    2038: "Taiwan Taipei bbTV",
    2045: "SAMPO Inverter Fan",
    2046: "Huayang (Dayue)",
    2053: "Fifth Element",
    2057: "Meiju (Universal)",
    2059: "Novel-SuperTV CA",
    2067: "Aipu Broadband",
    2069: "DIY Amplifier",
    2073: "Dingke Universal Board",
    2076: "Skyworth Factory",
    2080: "Transcend",
    2081: "Jinyide 60-inch LED",
    2082: "Kemei",
    2084: "AVerMedia",
    2085: "ZECO",
    2086: "Hisense HD-09A",
    2087: "ACTO",
    2088: "ZECO",
    2098: "DIY Bluetooth Speaker",
    2101: "Tmall",
    12182: "BRI Dr. Hu",
    12316: "Ren-e-Xing",
    12412: "Route 66",
    12473: "FAC Feiying",
    12487: "Chinasat 9",
    12488: "Longyan",
    12489: "Ningde Newland",
    12504: "Zhuhai Cable",
    12508: "Zhujiang Digital",
    12509: "Xianfeng Cable",
    12518: "Zhoushan Wasu",
    12519: "Shanghai Cable",
    12521: "Quanzhou Cable",
    12524: "Suihua Cable",
    12530: "Wujiang",
    12532: "Guangxi Digital TV",
    12538: "Meizhou Cable",
    12541: "Hefei Cable",
    12545: "Tianjin Cable",
    12546: "Shenzhen Topway",
    12547: "Longjiang Network",
    12548: "Chinasat 6",
    12549: "Jingmen Cable",
    12553: "Dongguan Cable",
    12554: "Zhongyuan Oilfield",
    12560: "Puning Digital TV",
    12566: "Hainan Cable",
    12573: "Wujin",
    12629: "Wuhan Digital TV",
    12630: "Suzhou Cable",
    12631: "Yiyang Guoan",
    12632: "Tianyi",
    12633: "Nanchang Cable",
    12635: "Xinjiang Shihezi",
    12644: "Guangdong Cable",
    12646: "Ruian Cable",
    12653: "Xiamen Telecom",
    12654: "Shenzhen Aimeijia",
    12679: "Shantou Cable TV",
    12688: "Shanxi Cable",
    12695: "Yongxin Tongfang",
    12703: "Qingyuan Cable",
    12709: "Haier Water Heater ES50H",
    12755: "Eco Air Cooler",
    12768: "Tmall Magic Box",
    12775: "Portable",
}


def format_pinyin_name(pinyin: str) -> str:
    """Turn a catalog pinyin value into clean Title Case ASCII text."""
    text = (pinyin or "").translate(FULLWIDTH_PUNCT_MAP)
    text = re.sub(r"\s+", " ", text).strip()
    if not text:
        raise ValueError("Missing pinyin fallback for brand with Han name_en")

    # Separate transitions between lowercase pinyin and uppercase acronyms (e.g. "languangDVD").
    text = re.sub(r"([a-z])([A-Z]{2,})", r"\1 \2", text)
    text = re.sub(r"([A-Z]{2,})([a-z])", r"\1 \2", text)
    text = re.sub(r"\s+", " ", text).strip()

    def title_word(match: re.Match[str]) -> str:
        word = match.group(0)
        upper = word.upper()
        if upper in UPPERCASE_TOKENS or (word.isupper() and len(word) <= 4):
            return upper
        if any(c.isdigit() for c in word):
            return word[0].upper() + word[1:]
        return word[0].upper() + word[1:].lower()

    formatted = re.sub(r"[A-Za-z0-9]+", title_word, text)
    formatted = re.sub(r"\(\s+", "(", formatted)
    formatted = re.sub(r"\s+\)", ")", formatted)
    formatted = re.sub(r"\s+", " ", formatted).strip()
    if HAN_RE.search(formatted) or "\u00b7" in formatted or not formatted:
        raise ValueError(f"Failed to produce clean English name from pinyin {pinyin!r}: {formatted!r}")
    return formatted


def compute_english_name(brand_idx: int, name_cn: str, name_en: str, pinyin: str) -> str:
    if brand_idx in EXACT_ENGLISH_NAMES:
        return EXACT_ENGLISH_NAMES[brand_idx]
    return format_pinyin_name(pinyin)


def clean_database(db_path: Path, check_only: bool) -> dict:
    if not db_path.is_file():
        raise FileNotFoundError(f"Catalog database not found: {db_path}")

    uri = db_path.as_uri() + ("?mode=ro" if check_only else "")
    with contextlib.closing(sqlite3.connect(uri, uri=True)) as conn:
        user_version = conn.execute("PRAGMA user_version").fetchone()[0]
        if user_version != 1:
            raise RuntimeError(f"Unexpected catalog PRAGMA user_version={user_version}, expected 1")

        before_brand_ids = {
            row[0] for row in conn.execute("SELECT brand_idx FROM brands")
        }
        before_remote_brand_ids = {
            row[0] for row in conn.execute("SELECT DISTINCT brand_idx FROM remotes")
        }

        targets = [
            row
            for row in conn.execute(
                "SELECT brand_idx, name_cn, name_en, pinyin FROM brands ORDER BY brand_idx"
            )
            if not (row[2] and row[2].strip()) or HAN_RE.search(row[2])
        ]

        updates: list[tuple[str, int]] = []
        samples: list[dict] = []
        for brand_idx, name_cn, name_en, pinyin in targets:
            cleaned = compute_english_name(brand_idx, name_cn or "", name_en or "", pinyin or "")
            if HAN_RE.search(cleaned) or "\u00b7" in cleaned or not cleaned.strip():
                raise RuntimeError(f"Invalid cleaned name for brand_idx={brand_idx}: {cleaned!r}")
            updates.append((cleaned, brand_idx))
            if len(samples) < 20:
                samples.append({
                    "brand_idx": brand_idx,
                    "name_cn": name_cn,
                    "before": name_en,
                    "after": cleaned,
                })

        remotes_with_han_before = sum(
            1
            for (brand_en,) in conn.execute("SELECT brand_en FROM remotes")
            if brand_en and HAN_RE.search(brand_en)
        )

        meta_row = conn.execute(
            "SELECT value FROM catalog_metadata WHERE key='version'"
        ).fetchone()
        current_version = meta_row[0] if meta_row else None
        if not check_only and current_version is not None:
            if (
                current_version.isdigit()
                and TARGET_CATALOG_VERSION.isdigit()
                and int(current_version) > int(TARGET_CATALOG_VERSION)
            ):
                raise RuntimeError(
                    f"Refusing to downgrade catalog_metadata.version from {current_version!r} to {TARGET_CATALOG_VERSION!r}"
                )

        if check_only:
            quick_check = conn.execute("PRAGMA quick_check").fetchone()[0]
            return {
                "mode": "check",
                "db": str(db_path),
                "brands_needing_clean": len(targets),
                "remotes_needing_clean": remotes_with_han_before,
                "catalog_metadata_version": current_version,
                "user_version": user_version,
                "quick_check": quick_check,
                "samples": samples,
            }

        with conn:
            conn.executemany(
                "UPDATE brands SET name_en = ? WHERE brand_idx = ?",
                updates,
            )
            conn.executemany(
                "UPDATE remotes SET brand_en = ? WHERE brand_idx = ?",
                updates,
            )
            # Also sync any residual remote brand_en containing Han from its cleaned brands row.
            conn.execute(
                """
                UPDATE remotes
                SET brand_en = (SELECT b.name_en FROM brands b WHERE b.brand_idx = remotes.brand_idx)
                WHERE brand_idx IN (SELECT brand_idx FROM brands)
                  AND brand_en != (SELECT b.name_en FROM brands b WHERE b.brand_idx = remotes.brand_idx)
                """
            )
            conn.execute(
                "INSERT OR REPLACE INTO catalog_metadata(key, value) VALUES ('version', ?)",
                (TARGET_CATALOG_VERSION,),
            )

        after_brand_ids = {
            row[0] for row in conn.execute("SELECT brand_idx FROM brands")
        }
        after_remote_brand_ids = {
            row[0] for row in conn.execute("SELECT DISTINCT brand_idx FROM remotes")
        }
        if after_brand_ids != before_brand_ids or after_remote_brand_ids != before_remote_brand_ids:
            raise RuntimeError("brand_idx set changed unexpectedly during cleaning")

        remaining_brands_han = sum(
            1
            for (name_en,) in conn.execute("SELECT name_en FROM brands")
            if not (name_en and name_en.strip()) or HAN_RE.search(name_en) or "\u00b7" in name_en
        )
        remaining_remotes_han = sum(
            1
            for (brand_en,) in conn.execute("SELECT brand_en FROM remotes")
            if (brand_en and (HAN_RE.search(brand_en) or "\u00b7" in brand_en))
        )
        quick_check = conn.execute("PRAGMA quick_check").fetchone()[0]
        final_user_version = conn.execute("PRAGMA user_version").fetchone()[0]
        meta_version = conn.execute(
            "SELECT value FROM catalog_metadata WHERE key='version'"
        ).fetchone()[0]

        if remaining_brands_han != 0 or remaining_remotes_han != 0:
            raise RuntimeError(
                f"Residual Han/invalid entries remain: brands={remaining_brands_han}, remotes={remaining_remotes_han}"
            )
        if quick_check != "ok":
            raise RuntimeError(f"SQLite PRAGMA quick_check failed: {quick_check}")
        if final_user_version != 1:
            raise RuntimeError(f"SQLite PRAGMA user_version changed to {final_user_version}")

        return {
            "mode": "apply",
            "db": str(db_path),
            "brands_updated": len(updates),
            "remotes_with_han_before": remotes_with_han_before,
            "remaining_brands_han": remaining_brands_han,
            "remaining_remotes_han": remaining_remotes_han,
            "catalog_metadata_version": meta_version,
            "user_version": final_user_version,
            "quick_check": quick_check,
            "samples": samples,
        }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Clean Chinese-only brand_en entries in catalog_v1.db.")
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="Path to catalog_v1.db")
    parser.add_argument("--check", action="store_true", help="Inspect only without modifying the database")
    args = parser.parse_args(argv)

    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    result = clean_database(args.db, check_only=args.check)
    print(json.dumps(result, ensure_ascii=False, indent=2))
    if args.check and (result["brands_needing_clean"] > 0 or result["remotes_needing_clean"] > 0):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
