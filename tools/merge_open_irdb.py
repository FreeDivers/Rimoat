"""Deterministic multi-source open-source IR catalog merger and offline audit for catalog_v1.db.

Merges strictly GPL-3.0-or-later compatible upstream open-source IR remote repositories into
`app/src/main/assets/catalog_v1.db` with cross-source waveform deduplication:
  1. `Lucaslhm/Flipper-IRDB` (`CC0-1.0`, strictly commits added after `2319685`, excluding `_Converted_/`)
  2. `lirc-remotes` (`GPL-2.0-or-later`, official SourceForge LIRC remote configurations)
  3. `smartHomeHub/SmartIR` (`MIT`, Broadlink `0x26` IR, Pronto Hex, and ESPHome raw waveforms)
  4. `bengtmartensson/GirrLib` (`CC0-1.0`, HARCToolbox Girr XML remote definitions)
  5. Optional verified additions: `flipperdevices/IRDB` (`MIT`), `allterco/shelly-ir-database`
     (`Apache-2.0` + `NOTICE` sub-source filtering), and gated `irext/database` (`MIT`)

Preserves all baseline `13,651` remotes, all `key_sets(legacy=1)` rows untouched, all existing
`brand_idx` rows, and `categories` (1..14), while preserving exact carrier frequencies
(`15000..60000` Hz), dual-state RC5/RC5X/RC6 toggle waveforms (`alternate_signal_id`), semantic
`key_type` mappings, and clean real model names.

Usage:
  python -B tools/merge_open_irdb.py                  # Offline read-only check (same as --check)
  python -B tools/merge_open_irdb.py --check          # Offline read-only check on catalog_v1.db
  python -B tools/merge_open_irdb.py --backfill-only --dry-run --report-json report.json
  python -B tools/merge_open_irdb.py --irdb-dir PATH [--lirc-dir PATH] [--smartir-dir PATH] [--girr-dir PATH]
                                     [--flipper-official-dir PATH] [--shelly-dir PATH] [--irext-dir PATH]
"""

from __future__ import annotations

import argparse
import base64
from collections import Counter, defaultdict
import contextlib
from dataclasses import dataclass, field
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zlib


ROOT = Path(__file__).resolve().parents[1]
DEFAULT_DB = ROOT / "app/src/main/assets/catalog_v1.db"

TARGET_CATALOG_VERSION = "10"
UPSTREAM_FLIPPER_SLUG = "Lucaslhm/Flipper-IRDB"
UPSTREAM_LIRC_SLUG = "lirc-remotes"
UPSTREAM_SMARTIR_SLUG = "smartHomeHub/SmartIR"
UPSTREAM_GIRRLIB_SLUG = "bengtmartensson/GirrLib"
UPSTREAM_FLIPPER_OFFICIAL_SLUG = "flipperdevices/IRDB"
UPSTREAM_SHELLY_SLUG = "allterco/shelly-ir-database"
UPSTREAM_IREXT_SLUG = "irext/database"

CC0_INTRO_COMMIT = "2319685f2cbf0cd3f809609622cade14d24fb819"
EXPECTED_FLIPPER_CC0_LF_SHA256 = "a2010f343487d3f7618affe54f789f5487602331c0a8d03f49e9a7c547cf0499"
BASELINE_MAX_BRAND_IDX = 22791
PRESERVED_V8_MAX_BRAND_IDX = 22851
BASELINE_REMOTE_COUNT = 13651
MAX_DB_SIZE_BYTES = 48 * 1024 * 1024

STRONG_INTERACTIVE_CATEGORIES: frozenset[int] = frozenset({1, 4, 5, 6, 9, 10, 11})
MIN_BUTTONS_CATEGORIES: frozenset[int] = frozenset({7, 8, 13, 14})
CORE_INTERACTIVE_KEY_TYPES: frozenset[int] = frozenset({
    800, 1025, 1026, 1800,  # power / power_on / power_off / second_power
    818, 819, 820, 821, 817, 822, 806, 1010,  # dpad / ok / menu / back / home
    809, 810, 804,  # vol+ / vol- / mute
    826, 1027, 1028, 827, 824, 825, 828, 829,  # play / pause / stop / ff / rew / prev / next
})
STANDARD_COLOR_MEMORY_KEY_TYPES: frozenset[int] = frozenset({-97, -96, -95, -94, -93, -92, -91, -90})

OPEN_JUNK_META_RE = re.compile(
    r"(?i)\b(?:"
    r"mouse\s+buttons?|"
    r"service\s+(?:alternative|mode|menu)|"
    r"factory\s+(?:mode|reset)|"
    r"ez[\s_-]*adjust|"
    r"in[\s_-]*start|"
    r"(?:hdmi|kvm|av|video)[\s_-]*switch(?:er)?|"
    r"digi[\s_-]*matrix|"
    r"microscope|"
    r"infracd|"
    r"creditcard[\s_-]*sized[\s_-]*ir[\s_-]*controller"
    r")\b"
)
OPEN_JUNK_KEY_RE = re.compile(
    r"(?i)\b(?:"
    r"(?:left|right|middle)\s+mouse(?:\s+button)?|"
    r"b\s+mouse\s+(?:left|right)|"
    r"mouse\s+button|"
    r"s[\s_-]*check\s*\(\s*factory\s+mode\s*\)|"
    r"ez[\s_-]*adjust|"
    r"in[\s_-]*start|"
    r"service\s+mode|"
    r"factory\s+mode"
    r")\b"
)
CORE_LABEL_FALLBACK_RE = re.compile(
    r"(?i)(?<![a-z])(?:"
    r"power|pwr|standby|on[\s_/-]?off|off|vol(?:ume)?|mute|menu|home|back|enter|ok|"
    r"up|down|left|right|play|pause|stop|rewind|ffwd"
    r")(?![a-z])"
)
SHELLY_FORBIDDEN_NOTICE_RE = re.compile(
    r"(?i)(?:probonopd|gpl[\s_-]*2\.0[\s_-]*only|gplv2[\s_-]*only|"
    r"\b(?:no\s+license|unlicensed|unknown\s+license|all\s+rights\s+reserved|"
    r"proprietary|cc[\s_-]*by[\s_-]*nc|non[\s_-]*commercial)\b)"
)

MIN_FREQUENCY_HZ = 15_000
MAX_FREQUENCY_HZ = 60_000
MIN_PULSES = 6
MAX_PULSES = 20_000
MAX_TOTAL_DURATION_US = 2_000_000
MIN_BUTTONS_PER_REMOTE = 3

# Broadlink 0x26 IR timer unit: 32.768 kHz crystal (1 / 32768 s = 30.517578125 us/tick),
# verified across 40 NEC/Pioneer/JVC packets in SmartIR (~295 ticks = 9003 us, ~148 ticks = 4517 us).
BROADLINK_IR_TICK_US = 1_000_000.0 / 32768.0

DEFAULT_NEC_FREQUENCY_HZ = 38_000
DEFAULT_SAMSUNG32_FREQUENCY_HZ = 38_000
DEFAULT_SIRC_FREQUENCY_HZ = 40_000
DEFAULT_PIONEER_FREQUENCY_HZ = 40_000
DEFAULT_RC5_FREQUENCY_HZ = 36_000
DEFAULT_RC6_FREQUENCY_HZ = 36_000
DEFAULT_KASEIKYO_FREQUENCY_HZ = 37_000

HAN_RE = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff]")
LEGACY_PLACEHOLDER_MODEL_RE = re.compile(
    r"(?i)(?:_(?:型号|方案|专用方案|通用方案)\d*$|通用.*方案\d*$)"
)

FORBIDDEN_PATH_PREFIXES: tuple[str, ...] = (
    "_Converted_/",
    ".git/",
    ".github/",
)

FORBIDDEN_CONTENT_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("probonopd_irdb", re.compile(r"(?i)probonopd")),
    ("gpl_2_0_only", re.compile(r"(?i)\b(?:gpl-2\.0-only|gplv2-only|version\s+2\s+only\s+of\s+the\s+license)\b")),
    ("free_sample_obligation", re.compile(r"(?i)\b(?:free|hardware)\s+samples?\b")),
    (
        "mandatory_reporting",
        re.compile(
            r"(?i)\b(?:mandatory\s+(?:registration|reporting|notification)|"
            r"must\s+notify\s+the\s+(?:author|copyright\s+holder))\b"
        ),
    ),
)

BASELINE_CATEGORIES: tuple[tuple[int, str, str, str], ...] = (
    (1, "电视", "TV", "tv"),
    (2, "空调", "Air Conditioner", "air"),
    (3, "风扇", "Fan", "fan"),
    (4, "投影仪", "Projector", "pjt"),
    (5, "机顶盒", "STB", "stb"),
    (6, "DVD", "DVD", "dvd"),
    (7, "相机", "Camera", "cam"),
    (8, "红外开关", "IR Switcher", "light"),
    (9, "功放", "Amplifier", "amp"),
    (10, "IPTV", "IPTV", "ipt"),
    (11, "盒子", "OTT Box", "box"),
)

NEW_CATEGORIES: tuple[tuple[int, str, str, str], ...] = (
    (12, "空气净化器", "Air Purifier", "purifier"),
    (13, "热水器", "Water Heater", "heater"),
    (14, "扫地机器人", "Robot Vacuum", "vacuum"),
)

FOLDER_TO_CATEGORY_ID: dict[str, int] = {
    "TVs": 1,
    "Monitors": 1,
    "Touchscreen_Displays": 1,
    "Digital_Signs": 1,
    "Universal_TV_Remotes": 1,
    "ACs": 2,
    "Fans": 3,
    "Projectors": 4,
    "SuperSonic": 4,
    "Whiteboards": 4,
    "Cable_Boxes": 5,
    "DVB-T": 5,
    "TV_Tuner": 5,
    "Blu-Ray": 6,
    "DVD_Players": 6,
    "VCR": 6,
    "Laserdisc": 6,
    "Cameras": 7,
    "Videoconferencing": 7,
    "LED_Lighting": 8,
    "Audio_and_Video_Receivers": 9,
    "SoundBars": 9,
    "Speakers": 9,
    "CD_Players": 9,
    "MiniDisc": 9,
    "Head_Units": 9,
    "Streaming_Devices": 11,
    "Multimedia": 11,
    "Air_Purifiers": 12,
    "Humidifiers": 12,
    "Heaters": 13,
    "Vacuum_Cleaners": 14,
    "Window_cleaners": 14,
    "Dust_Collectors": 14,
}

CURATED_BRAND_ALIASES_TO_IDX: dict[str, int] = {
    "mi": 483,
    "mijia": 483,
    "redmi": 483,
    "xiaomi": 483,
    "smartmi": 2113,
    "zhimi": 2113,
    "airmate": 4,
    "lgelectronics": 37,
    "lg": 37,
    "goldstar": 37,
    "amazon": 314,
    "amazonbasics": 314,
    "firetv": 314,
    "apple": 1689,
    "appletv": 1689,
    "sony": 59,
    "samsung": 54,
    "windfree": 54,
    "panasonic": 48,
    "national": 481,
    "technics": 608,
    "philips": 49,
    "toshiba": 61,
    "sharp": 56,
    "hitachi": 28,
    "mitsubishi": 42,
    "mitsubishielectric": 164,
    "mitsubishiheavy": 104,
    "daikin": 18,
    "fujitsu": 24,
    "fujitsusiemens": 24,
    "sanyo": 55,
    "pioneer": 50,
    "jvc": 33,
    "victor": 33,
    "yamaha": 306,
    "denon": 426,
    "onkyo": 495,
    "kenwood": 159,
    "marantz": 497,
    "harmankardon": 498,
    "bose": 538,
    "jbl": 472,
    "bowersandwilkins": 906,
    "bw": 906,
    "bangandolufsen": 12599,
    "bangolufsen": 12599,
    "bo": 12599,
    "edifier": 12492,
    "cambridgeaudio": 697,
    "nad": 558,
    "rotel": 594,
    "arcam": 696,
    "klipsch": 899,
    "nakamichi": 619,
    "sherwood": 161,
    "tascam": 1775,
    "oppo": 500,
    "dyson": 12479,
    "honeywell": 12480,
    "delonghi": 12714,
    "rinnai": 12718,
    "aosmith": 12725,
    "vanward": 12127,
    "epson": 22,
    "benq": 8,
    "optoma": 47,
    "infocus": 32,
    "casio": 680,
    "viewsonic": 62,
    "xgimi": 12712,
    "gimi": 12712,
    "jmgo": 12769,
    "dangbei": 22785,
    "hisense": 27,
    "haier": 26,
    "tcl": 60,
    "skyworth": 58,
    "changhong": 12,
    "konka": 35,
    "midea": 40,
    "gree": 25,
    "aux": 68,
    "chigo": 13,
    "canon": 9,
    "nikon": 45,
    "olympus": 504,
    "pentax": 505,
    "kodak": 503,
    "logitech": 537,
    "aiwa": 162,
    "akai": 163,
    "asus": 672,
    "teac": 592,
    "nec": 44,
    "acer": 3,
    "dell": 20,
    "hp": 29,
    "huawei": 30,
    "zte": 66,
    "qnap": 1077,
    "wd": 1095,
    "westerndigital": 1095,
    "directv": 693,
    "directtv": 693,
    "comcast": 690,
    "xfinity": 1575,
    "dish": 542,
    "dishnet": 583,
    "dishnetwork": 583,
    "sky": 562,
    "skyq": 562,
    "foxtel": 1563,
    "humax": 745,
    "technisat": 754,
    "topfield": 530,
    "kathrein": 746,
    "tivo": 529,
    "motorola": 43,
    "pace": 590,
    "thomson": 548,
    "thompson": 548,
    "grundig": 605,
    "grunding": 605,
    "loewe": 571,
    "metz": 821,
    "telefunken": 665,
    "sagem": 522,
    "sagemcom": 1488,
    "nokia": 772,
    "dreammultimedia": 1682,
    "dreambox": 637,
    "echostar": 586,
    "scientificatlanta": 523,
    "skymaster": 1180,
    "jerrold": 568,
    "rca": 177,
    "magnavox": 517,
    "emerson": 682,
    "insignia": 514,
    "vizio": 533,
    "westinghouse": 534,
    "lutron": 12608,
    "osram": 12296,
    "europace": 12773,
    "bbk": 7,
    "daewoo": 16,
    "funai": 579,
    "orion": 695,
    "zenith": 622,
    "blackanddecker": 12478,
    "blackdecker": 12478,
    "bellhowell": 694,
    "bellandhowell": 694,
}

CURATED_NEW_BRAND_METADATA: dict[str, tuple[str, str, str, str]] = {
    "ecovacs": ("科沃斯", "Ecovacs", "科沃斯", "kewosi"),
    "roborock": ("石头", "Roborock", "石頭", "shitou"),
    "dreame": ("追觅", "Dreame", "追覓", "zhuimi"),
    "narwal": ("云鲸", "Narwal", "雲鯨", "yunjing"),
    "irobot": ("iRobot", "iRobot", "iRobot", "irobot"),
    "blueair": ("布鲁雅尔", "Blueair", "布魯雅爾", "buluyaer"),
    "iqair": ("IQAir", "IQAir", "IQAir", "iqair"),
    "winix": ("Winix", "Winix", "Winix", "winix"),
    "levoit": ("Levoit", "Levoit", "Levoit", "levoit"),
    "balmuda": ("巴慕达", "Balmuda", "巴慕達", "bamuda"),
    "sennheiser": ("森海塞尔", "Sennheiser", "森海塞爾", "senhaisaier"),
    "dynaudio": ("丹拿", "Dynaudio", "丹拿", "danna"),
    "irisohyama": ("爱丽思", "Iris Ohyama", "愛麗思", "ailisi"),
    "topping": ("拓品", "Topping", "拓品", "tuopin"),
    "roksan": ("乐圣", "Roksan", "樂聖", "lesheng"),
    "oneforall": ("One For All", "One For All", "One For All", "one for all"),
    "hamptonbay": ("Hampton Bay", "Hampton Bay", "Hampton Bay", "hampton bay"),
    "harborbreeze": ("Harbor Breeze", "Harbor Breeze", "Harbor Breeze", "harbor breeze"),
    "lucciair": ("Lucci Air", "Lucci Air", "Lucci Air", "lucci air"),
    "atomberg": ("Atomberg", "Atomberg", "Atomberg", "atomberg"),
    "kdk": ("KDK", "KDK", "KDK", "kdk"),
    "trotec": ("Trotec", "Trotec", "Trotec", "trotec"),
    "klarstein": ("Klarstein", "Klarstein", "Klarstein", "klarstein"),
    "silvercrest": ("SilverCrest", "SilverCrest", "SilverCrest", "silvercrest"),
    "shark": ("鲨客", "Shark", "鯊客", "shake"),
    "anker": ("安克", "Anker", "安克", "anke"),
    "eufy": ("悠飞", "Eufy", "悠飛", "youfei"),
    "ugreen": ("绿联", "Ugreen", "綠聯", "lvlian"),
    "roku": ("Roku", "Roku", "Roku", "roku"),
    "fujifilm": ("富士胶片", "Fujifilm", "富士軟片", "fushijiaopian"),
    "minolta": ("美能达", "Minolta", "美能達", "meinengda"),
    "vornado": ("沃拿多", "Vornado", "沃拿多", "wonaduo"),
    "lasko": ("Lasko", "Lasko", "Lasko", "lasko"),
    "bionaire": ("百奥耐尔", "Bionaire", "百奧耐爾", "baiaonaier"),
    "dreo": ("Dreo", "Dreo", "Dreo", "dreo"),
    "rowenta": ("罗望达", "Rowenta", "羅望達", "luowangda"),
    "dimplex": ("迪普勒斯", "Dimplex", "迪普勒斯", "dipulesi"),
    "hobot": ("玻妞", "HOBOT", "玻妞", "boniu"),
    "ilife": ("智意", "iLife", "智意", "zhiyi"),
    "iclebo": ("iCLEBO", "iCLEBO", "iCLEBO", "iclebo"),
    "yealink": ("亿联", "Yealink", "億聯", "yilian"),
    "ptzoptics": ("PTZOptics", "PTZOptics", "PTZOptics", "ptzoptics"),
    "supersonic": ("SuperSonic", "SuperSonic", "SuperSonic", "supersonic"),
}

UNKNOWN_BRAND_TOKENS = {
    "unknown",
    "brandunknown",
    "genericunknownbrand",
    "generic",
    "other",
    "usercreated",
    "_root_",
    "root",
    "universal",
    "nobrand",
    "rc5",
    "images",
    "homebrew",
    "taobao",
}

UPPERCASE_BRAND_ACRONONYMS = {
    "3M", "AB", "AC", "AD", "ADB", "ADS", "AIM", "AOC", "ATT", "AV", "BBK", "BO",
    "CCE", "CD", "COX", "DCG", "DSE", "DVD", "DVR", "EI", "FTE", "GE", "GVC", "HB",
    "HD", "HP", "HQ", "IBM", "ISP", "ITT", "JBL", "JVC", "KDK", "KHL", "LG", "LPI",
    "MBO", "MCL", "MSI", "NAD", "NEC", "NSE", "NTL", "OKI", "PC", "RCA", "RFT",
    "RIO", "RME", "SAB", "SEG", "SGI", "SMC", "ST", "TCL", "TCM", "TV", "UEI",
    "WD", "ZTE",
}

MODEL_TOKEN_TYPO_FIXES: dict[str, str] = {
    "Purifiy": "Purify",
    "purifiy": "purify",
}

# Pure PC TV-tuner / soundcard / USB-dongle / keyboard-mapping LIRC folders & drivers excluded from home appliances.
LIRC_EXCLUDED_PC_BRAND_DIRS = {
    "abit", "adaptec", "ads", "adstech", "anysee", "aopen", "atiusb", "aureal",
    "avermedia", "awlibusb", "caraca", "compro", "cph03x", "devinput", "dvico",
    "ea65", "freecom", "geniatech", "genius", "gigabyte", "guillemot", "hauppauge",
    "hercules", "ibm", "imon", "iodata", "kanam_accent", "knc_one", "kworld",
    "leadtek", "life-view", "mceusb", "miro", "msi", "nebula_electronics",
    "packard_bell", "pc_expert_tech", "pcmak", "pinnacle_systems", "pixelview",
    "provideo", "sasem", "shuttle", "silitek", "snapstream", "solidtek", "sonyir",
    "speed-link", "streamzap", "system76", "tekram", "terratec", "tevii",
    "thermaltake", "thinkgeek", "tivii", "topseed", "twinhan", "vlsystem", "x10",
}

LIRC_EXCLUDED_DRIVERS = {
    "devinput", "atilibusb", "awlibusb", "caraca", "livedrive_seq",
    "livedrive_midi", "pinsys", "pixelview", "macmini", "asusdh",
    "creative", "creative_infracd", "mouseremote", "mouseremote_ps2",
    "pcir", "logitech", "Silitek",
}


# ---------------------------------------------------------------------------
# Protocol Encoders (bit-exact mirror of IrProtocolEncoder.kt & LIRC transmit.c)
# ---------------------------------------------------------------------------

class LevelPulseBuilder:
    def __init__(self) -> None:
        self.pulses: list[int] = []
        self.last_is_mark: bool = False

    def add(self, is_mark: bool, duration_us: int) -> None:
        if duration_us <= 0:
            return
        if not self.pulses:
            if not is_mark:
                return
            self.pulses.append(duration_us)
            self.last_is_mark = True
            return
        if is_mark == self.last_is_mark:
            self.pulses[-1] += duration_us
        else:
            self.pulses.append(duration_us)
            self.last_is_mark = is_mark

    def build(self) -> tuple[int, ...]:
        if self.pulses and not self.last_is_mark:
            self.pulses.pop()
        return tuple(self.pulses)


def _encode_lsb_bits(
    value: int,
    bit_count: int,
    bit_mark: int,
    one_space: int,
    zero_space: int,
    out: list[int],
) -> None:
    for i in range(bit_count):
        bit = (value >> i) & 1
        out.append(bit_mark)
        out.append(one_space if bit == 1 else zero_space)


def encode_nec(address: int, command: int, extended: bool = False) -> tuple[int, tuple[int, ...]]:
    pattern: list[int] = [9000, 4500]
    byte0 = address & 0xFF
    byte1 = ((address >> 8) & 0xFF) if extended else ((~byte0) & 0xFF)
    byte2 = command & 0xFF
    byte3 = (~byte2) & 0xFF
    for b in (byte0, byte1, byte2, byte3):
        _encode_lsb_bits(b, 8, 560, 1690, 560, pattern)
    pattern.append(560)
    return DEFAULT_NEC_FREQUENCY_HZ, tuple(pattern)


def encode_nec_ext(address: int, command: int) -> tuple[int, tuple[int, ...]]:
    if not (0 <= address <= 0xFFFF and 0 <= command <= 0xFFFF):
        raise ValueError("NECext out of range")
    pattern: list[int] = [9000, 4500]
    _encode_lsb_bits(address, 16, 560, 1690, 560, pattern)
    _encode_lsb_bits(command, 16, 560, 1690, 560, pattern)
    pattern.append(560)
    return DEFAULT_NEC_FREQUENCY_HZ, tuple(pattern)


def encode_nec42(address: int, command: int, extended: bool) -> tuple[int, tuple[int, ...]]:
    pattern: list[int] = [9000, 4500]
    if extended:
        if not (0 <= address <= 0x03FF_FFFF and 0 <= command <= 0xFFFF):
            raise ValueError("NEC42ext out of range")
        _encode_lsb_bits(address, 26, 560, 1690, 560, pattern)
        _encode_lsb_bits(command, 16, 560, 1690, 560, pattern)
    else:
        if not (0 <= address <= 0x1FFF and 0 <= command <= 0xFF):
            raise ValueError("NEC42 out of range")
        inv_addr = (~address) & 0x1FFF
        inv_cmd = (~command) & 0xFF
        _encode_lsb_bits(address, 13, 560, 1690, 560, pattern)
        _encode_lsb_bits(inv_addr, 13, 560, 1690, 560, pattern)
        _encode_lsb_bits(command, 8, 560, 1690, 560, pattern)
        _encode_lsb_bits(inv_cmd, 8, 560, 1690, 560, pattern)
    pattern.append(560)
    return DEFAULT_NEC_FREQUENCY_HZ, tuple(pattern)


def encode_pioneer(address: int, command: int) -> tuple[int, tuple[int, ...]]:
    if not (0 <= address <= 0xFFFF and 0 <= command <= 0xFFFF):
        raise ValueError("Pioneer out of range")

    def single_frame(a8: int, c8: int) -> list[int]:
        fr: list[int] = [8500, 4225]
        for b in (a8 & 0xFF, (~a8) & 0xFF, c8 & 0xFF, (~c8) & 0xFF):
            _encode_lsb_bits(b, 8, 530, 1590, 530, fr)
        fr.append(530)
        return fr

    frame1 = single_frame(address & 0xFF, command & 0xFF)
    if address > 0xFF or command > 0xFF:
        frame2 = single_frame((address >> 8) & 0xFF, (command >> 8) & 0xFF)
        return DEFAULT_PIONEER_FREQUENCY_HZ, tuple(frame1 + [25500] + frame2)
    return DEFAULT_PIONEER_FREQUENCY_HZ, tuple(frame1 + [25500] + frame1)


def encode_samsung32(address: int, command: int) -> tuple[int, tuple[int, ...]]:
    if not (0 <= address <= 0xFF and 0 <= command <= 0xFF):
        raise ValueError("Samsung32 out of range")
    pattern: list[int] = [4500, 4500]
    inv_cmd = (~command) & 0xFF
    _encode_lsb_bits(address, 8, 550, 1650, 550, pattern)
    _encode_lsb_bits(address, 8, 550, 1650, 550, pattern)
    _encode_lsb_bits(command, 8, 550, 1650, 550, pattern)
    _encode_lsb_bits(inv_cmd, 8, 550, 1650, 550, pattern)
    pattern.append(550)
    return DEFAULT_SAMSUNG32_FREQUENCY_HZ, tuple(pattern)


def encode_sirc(address: int, command: int, bits: int) -> tuple[int, tuple[int, ...]]:
    if bits not in (12, 15, 20):
        raise ValueError(f"Unsupported SIRC bits: {bits}")
    max_addr = (1 << (bits - 7)) - 1
    if not (0 <= command <= 0x7F and 0 <= address <= max_addr):
        raise ValueError("SIRC out of range")
    payload = (command & 0x7F) | (address << 7)
    pattern: list[int] = []
    for frame_idx in range(3):
        frame_dur = 2400 + 600
        pattern.extend((2400, 600))
        for bit_idx in range(bits):
            mark = 1200 if ((payload >> bit_idx) & 1) != 0 else 600
            pattern.append(mark)
            frame_dur += mark
            if bit_idx < bits - 1:
                pattern.append(600)
                frame_dur += 600
        if frame_idx < 2:
            gap = max(45_000 - frame_dur, 600)
            pattern.append(gap)
    return DEFAULT_SIRC_FREQUENCY_HZ, tuple(pattern)


def encode_rc5(
    address: int,
    command: int,
    extended: bool,
) -> tuple[tuple[int, tuple[int, ...]], tuple[int, tuple[int, ...]]]:
    max_cmd = 0x7F if extended else 0x3F
    if not (0 <= address <= 0x1F and 0 <= command <= max_cmd):
        raise ValueError("RC5 out of range")
    start2 = (0 if (command & 0x40) != 0 else 1) if extended else 1

    def build_frame(toggle: int) -> tuple[int, ...]:
        builder = LevelPulseBuilder()
        frame_bits = (
            (1 << 13)
            | (start2 << 12)
            | ((toggle & 1) << 11)
            | ((address & 0x1F) << 6)
            | (command & 0x3F)
        )
        for bit_idx in range(13, -1, -1):
            bit = (frame_bits >> bit_idx) & 1
            if bit == 1:
                builder.add(False, 889)
                builder.add(True, 889)
            else:
                builder.add(True, 889)
                builder.add(False, 889)
        return builder.build()

    return (DEFAULT_RC5_FREQUENCY_HZ, build_frame(0)), (DEFAULT_RC5_FREQUENCY_HZ, build_frame(1))


def encode_rc6(address: int, command: int) -> tuple[tuple[int, tuple[int, ...]], tuple[int, tuple[int, ...]]]:
    if not (0 <= address <= 0xFF and 0 <= command <= 0xFF):
        raise ValueError("RC6 out of range")

    def add_rc6_bit(builder: LevelPulseBuilder, bit: int, half_us: int) -> None:
        if bit == 1:
            builder.add(True, half_us)
            builder.add(False, half_us)
        else:
            builder.add(False, half_us)
            builder.add(True, half_us)

    def build_frame(toggle: int) -> tuple[int, ...]:
        builder = LevelPulseBuilder()
        builder.add(True, 2666)
        builder.add(False, 889)
        for b in (1, 0, 0, 0):
            add_rc6_bit(builder, b, 444)
        add_rc6_bit(builder, toggle & 1, 889)
        for bit_idx in range(7, -1, -1):
            add_rc6_bit(builder, (address >> bit_idx) & 1, 444)
        for bit_idx in range(7, -1, -1):
            add_rc6_bit(builder, (command >> bit_idx) & 1, 444)
        return builder.build()

    return (DEFAULT_RC6_FREQUENCY_HZ, build_frame(0)), (DEFAULT_RC6_FREQUENCY_HZ, build_frame(1))


def encode_kaseikyo(address: int, command: int) -> tuple[int, tuple[int, ...]]:
    if not (0 <= address <= 0x03FF_FFFF and 0 <= command <= 0x03FF):
        raise ValueError("Kaseikyo out of range")
    vendor_lo = (address >> 8) & 0xFF
    vendor_hi = (address >> 16) & 0xFF
    vendor_xor = vendor_lo ^ vendor_hi
    vendor_parity = (vendor_xor ^ (vendor_xor >> 4)) & 0x0F
    genre1 = (address >> 4) & 0x0F
    genre2 = address & 0x0F
    dev_id = (address >> 24) & 0x03

    data0 = vendor_lo
    data1 = vendor_hi
    data2 = vendor_parity | (genre1 << 4)
    data3 = genre2 | ((command & 0x0F) << 4)
    data4 = ((command >> 4) & 0x3F) | (dev_id << 6)
    data5 = (data2 ^ data3 ^ data4) & 0xFF

    pattern: list[int] = [3456, 1728]
    for byte_val in (data0, data1, data2, data3, data4, data5):
        _encode_lsb_bits(byte_val, 8, 432, 1296, 432, pattern)
    pattern.append(432)
    return DEFAULT_KASEIKYO_FREQUENCY_HZ, tuple(pattern)


def encode_panasonic_girr(device: int, subdevice: int, function: int) -> tuple[int, tuple[int, ...]]:
    # Standard Panasonic 48-bit Kaseikyo (OEM1=0x02, OEM2=0x20 -> data0=0x02, data1=0x20)
    data0 = 0x02
    data1 = 0x20
    data2 = device & 0xFF
    data3 = subdevice & 0xFF
    data4 = function & 0xFF
    data5 = (data2 ^ data3 ^ data4) & 0xFF
    pattern: list[int] = [3456, 1728]
    for byte_val in (data0, data1, data2, data3, data4, data5):
        _encode_lsb_bits(byte_val, 8, 432, 1296, 432, pattern)
    pattern.append(432)
    return DEFAULT_KASEIKYO_FREQUENCY_HZ, tuple(pattern)


# ---------------------------------------------------------------------------
# Button Semantic Mapping (aligned with IrImportSemantics.kt + LegacyLabelMap.kt)
# ---------------------------------------------------------------------------

SNAKE_BUTTON_ALIASES: dict[str, str] = {
    "power": "POWER",
    "pwr": "POWER",
    "power_key": "POWER",
    "power_toggle": "POWER",
    "power_on_off": "POWER",
    "on_off": "POWER",
    "standby": "POWER",
    "system_power": "POWER",
    "power_on": "POWER_ON",
    "pwr_on": "POWER_ON",
    "turn_on": "POWER_ON",
    "on": "POWER_ON",
    "power_off": "POWER_OFF",
    "pwr_off": "POWER_OFF",
    "turn_off": "POWER_OFF",
    "off": "POWER_OFF",
    "power2": "SECOND_POWER",
    "power_2": "SECOND_POWER",
    "tv_power": "SECOND_POWER",
    "vol_up": "VOLUME_UP",
    "vol_plus": "VOLUME_UP",
    "volume_up": "VOLUME_UP",
    "volume_plus": "VOLUME_UP",
    "vol_inc": "VOLUME_UP",
    "master_vol_plus": "VOLUME_UP",
    "vol_dn": "VOLUME_DOWN",
    "vol_down": "VOLUME_DOWN",
    "vol_minus": "VOLUME_DOWN",
    "volume_down": "VOLUME_DOWN",
    "volume_dn": "VOLUME_DOWN",
    "volume_minus": "VOLUME_DOWN",
    "vol_dec": "VOLUME_DOWN",
    "master_vol_minus": "VOLUME_DOWN",
    "mute": "MUTE",
    "muting": "MUTE",
    "vol_mute": "MUTE",
    "audio_mute": "MUTE",
    "ch_next": "CHANNEL_UP",
    "ch_up": "CHANNEL_UP",
    "ch_plus": "CHANNEL_UP",
    "channel_next": "CHANNEL_UP",
    "channel_up": "CHANNEL_UP",
    "channel_plus": "CHANNEL_UP",
    "next_channel": "CHANNEL_UP",
    "prog_up": "CHANNEL_UP",
    "prog_plus": "CHANNEL_UP",
    "pg_up": "CHANNEL_UP",
    "page_up": "CHANNEL_UP",
    "ch_prev": "CHANNEL_DOWN",
    "ch_dn": "CHANNEL_DOWN",
    "ch_down": "CHANNEL_DOWN",
    "ch_minus": "CHANNEL_DOWN",
    "channel_prev": "CHANNEL_DOWN",
    "channel_down": "CHANNEL_DOWN",
    "channel_dn": "CHANNEL_DOWN",
    "channel_minus": "CHANNEL_DOWN",
    "previous_channel": "CHANNEL_DOWN",
    "prog_down": "CHANNEL_DOWN",
    "prog_minus": "CHANNEL_DOWN",
    "pg_down": "CHANNEL_DOWN",
    "page_down": "CHANNEL_DOWN",
    "page_plus": "CHANNEL_UP",
    "page_minus": "CHANNEL_DOWN",
    "up": "UP",
    "nav_up": "UP",
    "dir_up": "UP",
    "arrow_up": "UP",
    "cursor_up": "UP",
    "down": "DOWN",
    "dn": "DOWN",
    "nav_down": "DOWN",
    "dir_down": "DOWN",
    "arrow_down": "DOWN",
    "cursor_down": "DOWN",
    "left": "LEFT",
    "nav_left": "LEFT",
    "dir_left": "LEFT",
    "arrow_left": "LEFT",
    "cursor_left": "LEFT",
    "right": "RIGHT",
    "nav_right": "RIGHT",
    "dir_right": "RIGHT",
    "arrow_right": "RIGHT",
    "cursor_right": "RIGHT",
    "ok": "OK",
    "enter": "OK",
    "select": "OK",
    "confirm": "OK",
    "center": "OK",
    "back": "BACK",
    "return": "BACK",
    "go_back": "BACK",
    "esc": "BACK",
    "home": "HOME",
    "homepage": "HOME",
    "dish_home": "HOME",
    "smart": "HOME",
    "dock": "HOME",
    "back_to_dock_charging": "HOME",
    "go_home": "HOME",
    "menu": "MENU",
    "main_menu": "MENU",
    "props": "MENU",
    "context_menu": "MENU",
    "top_menu": "TOP_MENU",
    "root_menu": "TOP_MENU",
    "dvd_menu": "TOP_MENU",
    "popup_menu": "POPUP_MENU",
    "option": "POPUP_MENU",
    "options": "POPUP_MENU",
    "source": "SOURCE",
    "sources": "SOURCE",
    "source_select": "SOURCE",
    "input": "SOURCE",
    "input_source": "SOURCE",
    "input_select": "SOURCE",
    "input_sel": "SOURCE",
    "input_mode": "SOURCE",
    "select_input": "SOURCE",
    "tv_input": "SOURCE",
    "video_input": "SOURCE",
    "av": "SOURCE",
    "av_input": "SOURCE",
    "av_source": "SOURCE",
    "tv_av": "SOURCE",
    "av_tv": "SOURCE",
    "aux": "SOURCE",
    "tv_video": "SOURCE",
    "tv_vcr": "SOURCE",
    "cyclewindows": "SOURCE",
    "switchvideomode": "SOURCE",
    "info": "INFO",
    "sys_info": "INFO",
    "help": "INFO",
    "display": "OSD",
    "osd": "OSD",
    "screen": "OSD",
    "view": "OSD",
    "picture": "OSD",
    "exit": "EXIT",
    "quit": "EXIT",
    "cancel": "EXIT",
    "clear": "EXIT",
    "recall": "RECALL",
    "prev_ch": "RECALL",
    "last": "RECALL",
    "last_ch": "RECALL",
    "again": "RECALL",
    "102nd": "DIGITS",
    "digits": "DIGITS",
    "10channelsup": "PLUS_TEN",
    "10_plus": "PLUS_TEN",
    "plus_10": "PLUS_TEN",
    "play": "PLAY",
    "playcd": "PLAY",
    "cd_play": "PLAY",
    "pause": "PAUSE",
    "pausecd": "PAUSE",
    "cd_pause": "PAUSE",
    "play_pause": "PLAY_PAUSE",
    "playpause": "PLAY_PAUSE",
    "start_pause": "PLAY_PAUSE",
    "stop": "STOP",
    "stopcd": "STOP",
    "cd_stop": "STOP",
    "tape_stop": "STOP",
    "fast_forward": "FAST_FORWARD",
    "fastforward": "FAST_FORWARD",
    "fast_fo": "FAST_FORWARD",
    "forward": "FAST_FORWARD",
    "ff": "FAST_FORWARD",
    "fwd": "FAST_FORWARD",
    "ffwd": "FAST_FORWARD",
    "rewind": "REWIND",
    "fast_ba": "REWIND",
    "rew": "REWIND",
    "rev": "REWIND",
    "fb": "REWIND",
    "next": "NEXT",
    "next_track": "NEXT",
    "skip_next": "NEXT",
    "nextsong": "NEXT",
    "prev": "PREVIOUS",
    "previous": "PREVIOUS",
    "prev_track": "PREVIOUS",
    "skip_prev": "PREVIOUS",
    "previoussong": "PREVIOUS",
    "record": "RECORD",
    "rec": "RECORD",
    "slow": "SLOW_PLAY",
    "slow_play": "SLOW_PLAY",
    "video": "VIDEO",
    "eject": "EJECT",
    "ejectcd": "EJECT",
    "ejectclosecd": "EJECT",
    "open_close": "EJECT",
    "open": "EJECT",
    "focus_plus": "FOCUS_PLUS",
    "focus_up": "FOCUS_PLUS",
    "focus_in": "FOCUS_PLUS",
    "focus": "FOCUS_PLUS",
    "focus_minus": "FOCUS_MINUS",
    "focus_down": "FOCUS_MINUS",
    "focus_dn": "FOCUS_MINUS",
    "focus_out": "FOCUS_MINUS",
    "zoom_in": "ZOOM_IN",
    "zoom_plus": "ZOOM_IN",
    "zoom_up": "ZOOM_IN",
    "zoom": "ZOOM_IN",
    "zoom_out": "ZOOM_OUT",
    "zoom_minus": "ZOOM_OUT",
    "zoom_down": "ZOOM_OUT",
    "temp_up": "TEMPERATURE_UP",
    "temp_plus": "TEMPERATURE_UP",
    "temperature_up": "TEMPERATURE_UP",
    "temperature_plus": "TEMPERATURE_UP",
    "heat_up": "TEMPERATURE_UP",
    "heat_plus": "TEMPERATURE_UP",
    "temp_down": "TEMPERATURE_DOWN",
    "temp_dn": "TEMPERATURE_DOWN",
    "temp_minus": "TEMPERATURE_DOWN",
    "temperature_down": "TEMPERATURE_DOWN",
    "temperature_minus": "TEMPERATURE_DOWN",
    "heat_down": "TEMPERATURE_DOWN",
    "heat_minus": "TEMPERATURE_DOWN",
    "fan_speed": "FAN_SPEED",
    "fanspeed": "FAN_SPEED",
    "fanspeed_plus": "FAN_SPEED",
    "speed": "FAN_SPEED",
    "speed_up": "FAN_SPEED",
    "speed_cycle": "FAN_SPEED",
    "wind_speed": "FAN_SPEED",
    "fan": "FAN_SPEED",
    "fan_plus": "FAN_SPEED",
    "airflow": "AIRFLOW",
    "fanspeed_minus": "AIRFLOW",
    "speed_down": "AIRFLOW",
    "speed_dn": "AIRFLOW",
    "fan_minus": "AIRFLOW",
    "swing": "SWING",
    "h_swing": "HORIZONTAL_SWING",
    "horizontal_swing": "HORIZONTAL_SWING",
    "swing_horizontal": "HORIZONTAL_SWING",
    "v_swing": "VERTICAL_SWING",
    "vertical_swing": "VERTICAL_SWING",
    "swing_vertical": "VERTICAL_SWING",
    "oscillate": "OSCILLATION",
    "oscillation": "OSCILLATION",
    "osc": "OSCILLATION",
    "shake": "OSCILLATION",
    "rotate": "OSCILLATION",
    "rotation": "OSCILLATION",
    "wind_type": "WIND_TYPE",
    "wind_mode": "WIND_TYPE",
    "nature": "WIND_TYPE",
    "natural": "WIND_TYPE",
    "breeze": "WIND_TYPE",
    "wind_direction": "WIND_DIRECTION",
    "wind_dir": "WIND_DIRECTION",
    "direction": "WIND_DIRECTION",
    "reverse_direction": "WIND_DIRECTION",
    "timer": "TIMER",
    "time": "TIMER",
    "timeout": "TIMER",
    "off_timer": "TIMER",
    "mode": "MODE",
    "preset_mode": "MODE",
    "light": "LIGHT",
    "lamp": "LIGHT",
    "led": "LIGHT",
    "lights_toggle": "LIGHT",
    "brightness": "BRIGHTNESS",
    "bright": "BRIGHTNESS",
    "brightness_up": "BRIGHTNESS",
    "brightnessup": "BRIGHTNESS",
    "dimmer": "BRIGHTNESS",
    "sleep": "SLEEP",
    "night": "SLEEP",
    "night_mode": "SLEEP",
    "turbo": "TURBO",
    "boost": "TURBO",
    "max": "TURBO",
    "blast": "TURBO",
    "turboclean": "TURBO",
    "eco": "ECO",
    "ecomode": "ECO",
    "ene_save": "ECO",
    "energy_save": "ECO",
    "keep_warm": "KEEP_WARM",
    "mid_temp": "KEEP_WARM",
    "medium_temperature_insulation": "KEEP_WARM",
    "bath_timer": "BATH_TIMER",
    "reservation": "BATH_TIMER",
    "reserve": "BATH_TIMER",
    "ion": "ION",
    "ionizer": "ION",
    "anion": "ION",
    "plasma": "ION",
    "purify": "ION",
    "dry": "DRY",
    "humidify": "HUMIDIFY",
    "humidity": "HUMIDIFY",
    "humidifier": "HUMIDIFY",
    "mist": "HUMIDIFY",
    "clean": "CLEAN",
    "autoclean": "CLEAN",
    "spot": "CLEAN",
    "spotclean": "CLEAN",
    "auto": "AUTO",
    "auto_mode": "AUTO",
    "automatic": "AUTO",
    "fan_auto": "AUTO",
    "auto_clean": "AUTO",
    "lock": "LOCK",
    "child_lock": "LOCK",
    "shutter": "SHUTTER",
    "camera": "SHUTTER",
    "photo": "SHUTTER",
    "shoot": "SHUTTER",
    "capture": "SHUTTER",
    "subtitles": "SUBTITLES",
    "subtitle": "SUBTITLES",
    "sub": "SUBTITLES",
    "cc": "SUBTITLES",
    "audio": "AUDIO_CHANNEL",
    "audio_channel": "AUDIO_CHANNEL",
    "language": "LANGUAGE",
    "title": "TITLE",
    "freeze": "FREEZE",
    "still": "FREEZE",
    "reset": "RESET",
    "pip": "PICTURE_IN_PICTURE",
    "picture_in_picture": "PICTURE_IN_PICTURE",
    "pc": "COMPUTER",
    "computer": "COMPUTER",
    "memory": "MEMORY",
    "memo": "MEMORY",
    "store": "MEMORY",
    "settings": "SETTINGS",
    "setup": "SETTINGS",
    "config": "SETTINGS",
    "set": "SETTINGS",
    "favorite": "FAVORITE",
    "favorites": "FAVORITE",
    "bookmarks": "FAVORITE",
    "fav": "FAVORITE",
    "red": "RED",
    "green": "GREEN",
    "yellow": "YELLOW",
    "blue": "BLUE",
    "orange": "ORANGE",
    "cyan": "CYAN",
    "purple": "PURPLE",
}
for _d in range(10):
    SNAKE_BUTTON_ALIASES[str(_d)] = f"DIGIT_{_d}"
    SNAKE_BUTTON_ALIASES[f"num_{_d}"] = f"DIGIT_{_d}"
    SNAKE_BUTTON_ALIASES[f"numeric_{_d}"] = f"DIGIT_{_d}"
    SNAKE_BUTTON_ALIASES[f"digit_{_d}"] = f"DIGIT_{_d}"

COMPACT_BUTTON_ALIASES: dict[str, str] = {}
for _k, _v in SNAKE_BUTTON_ALIASES.items():
    _c = _k.replace("_", "")
    if _c and _c not in COMPACT_BUTTON_ALIASES:
        COMPACT_BUTTON_ALIASES[_c] = _v

BUTTON_KEY_TO_CATALOG: dict[str, tuple[int, str]] = {
    "DIGIT_0": (0, "0"),
    "DIGIT_1": (1, "1"),
    "DIGIT_2": (2, "2"),
    "DIGIT_3": (3, "3"),
    "DIGIT_4": (4, "4"),
    "DIGIT_5": (5, "5"),
    "DIGIT_6": (6, "6"),
    "DIGIT_7": (7, "7"),
    "DIGIT_8": (8, "8"),
    "DIGIT_9": (9, "9"),
    "POWER": (800, "电源"),
    "SOURCE": (801, "信源"),
    "INFO": (802, "信息"),
    "RECALL": (803, "回看"),
    "MUTE": (804, "静音"),
    "DIGITS": (805, "数位"),
    "BACK": (806, "返回"),
    "CHANNEL_UP": (807, "频道+"),
    "CHANNEL_DOWN": (808, "频道-"),
    "VOLUME_UP": (809, "音量+"),
    "VOLUME_DOWN": (810, "音量-"),
    "TEMPERATURE_UP": (811, "温度+"),
    "TEMPERATURE_DOWN": (812, "温度-"),
    "ZOOM_IN": (813, "放大"),
    "ZOOM_OUT": (814, "缩小"),
    "MEMORY_1": (815, "记忆1"),
    "MEMORY_2": (816, "记忆2"),
    "OK": (817, "OK"),
    "UP": (818, "上"),
    "DOWN": (819, "下"),
    "LEFT": (820, "左"),
    "RIGHT": (821, "右"),
    "MENU": (822, "菜单"),
    "EXIT": (823, "退出"),
    "FAST_FORWARD": (824, "快进"),
    "REWIND": (825, "快退"),
    "PLAY_PAUSE": (826, "播放/暂停"),
    "STOP": (827, "停止"),
    "PREVIOUS": (828, "上一曲"),
    "NEXT": (829, "下一曲"),
    "TOP": (830, "到顶"),
    "BOTTOM": (831, "到底"),
    "MODE": (832, "模式"),
    "AIRFLOW": (833, "风量"),
    "HORIZONTAL_SWING": (834, "左右扫风"),
    "VERTICAL_SWING": (835, "上下扫风"),
    "OSCILLATION": (836, "摇头"),
    "WIND_TYPE": (837, "风类"),
    "FAN_SPEED": (838, "风速"),
    "EJECT": (839, "开仓"),
    "TITLE": (840, "标题"),
    "PLUS_TEN": (841, "+10"),
    "LANGUAGE": (842, "语言"),
    "OSD": (843, "屏显"),
    "AUDIO_CHANNEL": (844, "声道"),
    "STANDARD": (845, "制式"),
    "SUBTITLES": (846, "字幕"),
    "PICTURE_IN_PICTURE": (847, "双画面"),
    "FREEZE": (848, "冻结"),
    "RESET": (849, "复位"),
    "VIDEO": (850, "视频"),
    "SLOW_PLAY": (851, "慢放"),
    "SHUTTER": (852, "快门"),
    "SUB_SHUTTER": (853, "副快门"),
    "CONTINUOUS_UP": (854, "连续上"),
    "CONTINUOUS_DOWN": (855, "连续下"),
    "CONTINUOUS_RIGHT": (856, "连续右"),
    "CONTINUOUS_LEFT": (857, "连续左"),
    "WIND_DIRECTION": (870, "风向"),
    "SWING": (870, "扫风"),
    "LIGHT": (871, "灯光"),
    "TURBO": (872, "超强"),
    "SLEEP": (873, "睡眠"),
    "VENTILATION": (874, "换气"),
    "AUXILIARY_HEAT": (875, "辅热"),
    "TIMER": (876, "定时"),
    "DRY": (877, "干燥"),
    "ION": (878, "负离子"),
    "ECO": (879, "节能"),
    "COMFORT": (880, "舒适"),
    "TEMPERATURE_DISPLAY": (881, "温度显示"),
    "QUICK_COOL": (882, "一键制冷"),
    "QUICK_HEAT": (883, "一键制热"),
    "CLEAN": (884, "自清洁"),
    "AUTO": (900, "自动"),
    "SIGNAL": (901, "信号"),
    "BRIGHTNESS": (902, "亮度"),
    "COMPUTER": (903, "电脑"),
    "COOL_WIND": (1000, "冷风"),
    "HOME": (1010, "主页"),
    "SETTINGS": (1011, "设置"),
    "POPUP_MENU": (1012, "弹出菜单"),
    "TOP_MENU": (1013, "顶菜单"),
    "KEEP_WARM": (1020, "中温保温"),
    "BATH_TIMER": (1021, "预约洗浴"),
    "DECIMAL": (1023, "小数点"),
    "HYPHEN": (1024, "连接符"),
    "POWER_ON": (1025, "开机"),
    "POWER_OFF": (1026, "关机"),
    "PLAY": (1027, "播放"),
    "PAUSE": (1028, "暂停"),
    "RECORD": (1029, "录制"),
    "SECOND_POWER": (1800, "第二电源"),
    "FAVORITE": (2001, "收藏"),
    "NUMBERS": (2002, "数字"),
    "FOCUS_PLUS": (2003, "对焦+"),
    "FOCUS_MINUS": (2003, "对焦-"),
    "HUMIDIFY": (2003, "加湿"),
    "LOCK": (2003, "锁定"),
    "SWITCH": (2003, "切换"),
    "RED": (-97, "红色键"),
    "ORANGE": (-96, "橙色键"),
    "YELLOW": (-95, "黄色键"),
    "GREEN": (-94, "绿色键"),
    "BLUE": (-93, "蓝色键"),
    "CYAN": (-92, "青色键"),
    "PURPLE": (-91, "紫色键"),
    "MEMORY": (-90, "记忆键"),
}


def resolve_button_key(raw_label: str) -> str | None:
    trimmed = raw_label.strip()
    if not trimmed:
        return None
    if trimmed in ("+10", ">10", "+100") or trimmed.lower() == "10+":
        return "PLUS_TEN"
    norm = trimmed.lower()
    if norm.endswith("+") or norm.endswith("^"):
        norm = norm[:-1].rstrip() + "_plus"
    elif norm.endswith("-") or norm.endswith("\u2212"):
        norm = norm[:-1].rstrip() + "_minus"
    norm = norm.replace("+", "_plus_").replace("\u2212", "_minus_")
    snake = re.sub(r"[\s_\-./:]+", "_", norm).strip("_")
    for prefix in ("x_key_", "key_", "btn_", "ir_"):
        if snake.startswith(prefix) and len(snake) > len(prefix):
            snake = snake[len(prefix):]
            break
    if snake in SNAKE_BUTTON_ALIASES:
        return SNAKE_BUTTON_ALIASES[snake]
    compact = re.sub(r"[^a-z0-9]+", "", snake)
    return COMPACT_BUTTON_ALIASES.get(compact)


def clean_custom_button_label(raw_label: str) -> str:
    label = raw_label.strip()
    for prefix in ("X_KEY_", "x_key_", "KEY_", "key_", "BTN_", "btn_"):
        if label.startswith(prefix) and len(label) > len(prefix):
            label = label[len(prefix):]
            break
    label = re.sub(r"[_\s]+", " ", label).replace("\u00b7", " ").strip()
    if label.isupper() and len(label) >= 4 and label not in {"HDMI", "MUTE", "INFO", "MENU", "EXIT", "HOME", "MODE", "AUTO"}:
        label = label.title()
    return label[:40] if label else "Custom"


# ---------------------------------------------------------------------------
# Real Model Name Extraction & Generic/Serial Rejection
# ---------------------------------------------------------------------------

GENERIC_APPLIANCE_WORDS = {
    "tv", "tvs", "smart", "television", "oled", "qled", "lcd", "led", "hd", "uhd", "fhd",
    "ac", "air", "conditioner", "aircon", "portable", "cooler", "window", "split",
    "purifier", "purifiers", "filtration", "system", "cleaner", "cleaners",
    "vacuum", "vaccum", "vacuums", "robot", "robotic",
    "fan", "fans", "tower", "pedestal", "ceiling", "stand", "desk", "oscillating", "bladeless",
    "projector", "projectors", "proj", "mini", "beamer",
    "audio", "video", "receiver", "avr", "amp", "amplifier", "soundbar", "sound", "bar",
    "speaker", "speakers", "subwoofer", "stereo", "hifi", "cd", "player", "minidisc",
    "dvd", "bluray", "blu", "ray", "blueray", "vcr",
    "cable", "box", "stb", "set", "top", "dvb", "dvbt", "sat", "satellite", "tuner",
    "streaming", "stick", "ott", "media",
    "camera", "cameras", "cam", "dslr", "trigger", "remote", "controller", "control",
    "ir", "infrared", "light", "lights", "lighting", "lamp", "strip", "bulb", "candles",
    "heater", "heaters", "space", "patio", "fireplace", "electric", "oil", "filled", "digital",
    "universal", "generic", "oem", "original", "full", "main", "sub", "raw",
    "lircd", "lirc", "conf", "irman", "codes", "discrete",
}

MEANINGLESS_SERIAL_RE = re.compile(
    r"(?i)^(?:config|cfg|code|codes|model|type|ver|version|set|test|remote|unknown|generic|universal|"
    r"default|alt|alternate|new|old|main|sub|ir|device|sample|unit|lirc|lircd|airconditioning)[_\-\s]*\d*$"
)
PURE_SMALL_INDEX_RE = re.compile(r"^\d{1,2}$")
MODEL_COMMENT_EXPLICIT_RE = re.compile(
    r"(?i)\b(?:models?(?:\s+no\.?(?:\s+of\s+remote(?:\s+control)?)?|\s+number)?|"
    r"devices?\s+being\s+controlled(?:\s+by\s+this\s+remote)?|device\(s\)\s+controlled)\s*[:=#]\s*"
    r"([A-Za-z0-9][A-Za-z0-9\-+/._\s]{1,42})"
)
ALNUM_MODEL_TOKEN_RE = re.compile(
    r"\b(?:[A-Za-z]{1,8}[\-_]?\d[A-Za-z0-9\-_+/.]{0,16}|\d{2,5}[A-Za-z]{1,8}[A-Za-z0-9\-_]{0,10})\b"
)


def norm_alnum(text: str) -> str:
    return re.sub(r"[^a-z0-9]+", "", (text or "").lower())


def split_camel_model(text: str) -> str:
    return re.sub(r"([a-z]{3,})([A-Z][a-z]{2,})", r"\1 \2", text)


def strip_brand_and_category_affixes(raw: str, brand_tokens: list[str]) -> str:
    cleaned = re.sub(r"(?i)\.(?:lircd|lirc|irman|girr|ir|conf)+$", "", raw)
    cleaned = re.sub(r"(?i)\.(?:irman|raw|old)$", "", cleaned)
    cleaned = cleaned.replace("_", " ").replace("\u00b7", " ").strip(" ._-")
    cleaned = split_camel_model(cleaned)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()

    for bt in sorted(set(brand_tokens), key=len, reverse=True):
        if not bt:
            continue
        pat = re.compile(r"(?i)^" + re.escape(bt).replace(r"\ ", r"[\s_\-&+]+") + r"(?:[\s_\-:]+|$)")
        cleaned = pat.sub("", cleaned).strip(" ._-")

    tokens = [MODEL_TOKEN_TYPO_FIXES.get(tok, tok) for tok in cleaned.split()]
    while len(tokens) > 1 and norm_alnum(tokens[-1]) in GENERIC_APPLIANCE_WORDS:
        tokens.pop()
    while len(tokens) > 1 and norm_alnum(tokens[0]) in {
        "vacuum", "vaccum", "heater", "fan", "tv", "projector", "soundbar", "infrared", "infrd", "heat", "codes"
    }:
        tokens.pop(0)
        for bt in sorted(set(brand_tokens), key=len, reverse=True):
            if tokens and norm_alnum(tokens[0]) == norm_alnum(bt):
                tokens.pop(0)

    return " ".join(tokens).strip(" ._-")


def is_meaningful_model_candidate(candidate: str, brand_norms: set[str]) -> bool:
    if not candidate or len(candidate) < 2:
        return False
    if HAN_RE.search(candidate) or "\u00b7" in candidate:
        return False
    if any(ord(c) < 32 or ord(c) >= 127 for c in candidate):
        return False
    if LEGACY_PLACEHOLDER_MODEL_RE.search(candidate):
        return False
    if MEANINGLESS_SERIAL_RE.match(candidate) or PURE_SMALL_INDEX_RE.match(candidate):
        return False
    if re.match(r"(?i)^(?:no\.?\s*of\b.*|no\s+identification\b.*|all\s+[a-z0-9_]+\s+codes\b.*)$", candidate):
        return False
    if re.match(r"^[\d,\-\s]+$", candidate) and "," in candidate:
        return False
    tokens = [t for t in re.split(r"[\s_\-/()+]+", candidate) if t]
    if not tokens:
        return False
    non_generic = [
        t for t in tokens
        if norm_alnum(t) not in GENERIC_APPLIANCE_WORDS
        and norm_alnum(t) not in brand_norms
        and not MEANINGLESS_SERIAL_RE.match(t)
    ]
    if not non_generic:
        return False
    if len(non_generic) == 1 and len(non_generic[0]) < 2:
        return False
    return True


def extract_model_from_comments(comments: list[str], brand_tokens: list[str], brand_norms: set[str]) -> str | None:
    for raw_line in comments[:25]:
        line = re.sub(r"https?://\S+", "", raw_line).strip(" #-*")
        if not line or len(line) > 120:
            continue
        low = line.lower()
        if any(skip in low for skip in (
            "captured ", "protocol:", "address:", "turn on/off", "unknown exact",
            "not created", "contributed by", "kernel", "irrecord", "lirc -", "version"
        )):
            continue
        m = MODEL_COMMENT_EXPLICIT_RE.search(line)
        if m:
            raw_val = m.group(1).split(",")[0].strip(" )]#.,")
            cand = strip_brand_and_category_affixes(raw_val, brand_tokens)
            if is_meaningful_model_candidate(cand, brand_norms):
                return cand
    found_codes: list[str] = []
    for raw_line in comments[:12]:
        line = re.sub(r"https?://\S+", "", raw_line)
        if any(skip in line.lower() for skip in ("captured ", " by ", "protocol:", "address:", "commit", "lirc", "irrecord", "gcc", "linux")):
            continue
        for tok in ALNUM_MODEL_TOKEN_RE.findall(line):
            nt = norm_alnum(tok)
            if nt in brand_norms or nt in GENERIC_APPLIANCE_WORDS:
                continue
            if re.match(r"(?i)^(?:20\d\d|19\d\d|38khz|40khz|36khz|56khz|v\d+|gen\d+|\d+in|\d+inch|\d+w|\d+cm|rc5|rc6|x86|i386|amd64)$", nt):
                continue
            if tok not in found_codes:
                found_codes.append(tok)
    if found_codes:
        return " / ".join(found_codes[:2])
    return None


def extract_real_model_name(
    stem: str,
    sub_dirs: list[str],
    comments: list[str],
    brand_en: str,
    raw_brand_folder: str,
) -> str | None:
    brand_tokens = [brand_en, raw_brand_folder, raw_brand_folder.replace("_", " ")]
    brand_norms = {norm_alnum(x) for x in brand_tokens if norm_alnum(x)}

    stem_cand = strip_brand_and_category_affixes(stem, brand_tokens)
    comment_cand = extract_model_from_comments(comments, brand_tokens, brand_norms)

    if is_meaningful_model_candidate(stem_cand, brand_norms):
        if (
            comment_cand
            and is_meaningful_model_candidate(comment_cand, brand_norms)
            and ALNUM_MODEL_TOKEN_RE.search(comment_cand)
            and not ALNUM_MODEL_TOKEN_RE.search(stem_cand)
            and norm_alnum(comment_cand) not in norm_alnum(stem_cand)
            and len(comment_cand) <= 18
        ):
            return f"{stem_cand} ({comment_cand})"[:64]
        return stem_cand[:64]

    for sd in reversed(sub_dirs):
        sd_cand = strip_brand_and_category_affixes(sd, brand_tokens)
        if is_meaningful_model_candidate(sd_cand, brand_norms):
            return sd_cand[:64]

    if comment_cand and is_meaningful_model_candidate(comment_cand, brand_norms):
        return comment_cand[:64]

    return None


# ---------------------------------------------------------------------------
# Shared Button Waveform Builder & Pulse Validation
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class ParsedButtonWaveform:
    key_type: int
    key_name: str
    semantic_id: str
    primary_freq: int
    primary_pulses: tuple[int, ...]
    alt_freq: int | None = None
    alt_pulses: tuple[int, ...] | None = None
    protocol: str = "RAW"


def _validate_and_clean_pulses(freq: int, pulses: list[int]) -> tuple[int, tuple[int, ...]]:
    if not (MIN_FREQUENCY_HZ <= freq <= MAX_FREQUENCY_HZ):
        raise ValueError(f"Frequency out of range: {freq}")
    if not pulses or any(p <= 0 for p in pulses):
        raise ValueError("Non-positive pulse duration")
    if len(pulses) >= 2 and len(pulses) % 2 == 0:
        pulses = pulses[:-1]
    if not (MIN_PULSES <= len(pulses) <= MAX_PULSES):
        raise ValueError(f"Invalid pulse length: {len(pulses)}")
    if sum(pulses) >= MAX_TOTAL_DURATION_US:
        raise ValueError("Total pulse duration >= 2s")
    return freq, tuple(pulses)


class ButtonAccumulator:
    def __init__(self) -> None:
        self.buttons: list[ParsedButtonWaveform] = []
        self.used_semantic_ids: set[str] = set()
        self.used_labels: set[str] = set()
        self.resolved_bkeys: set[str] = set()

    def add(
        self,
        raw_name: str,
        primary: tuple[int, tuple[int, ...]],
        alternate: tuple[int, tuple[int, ...]] | None = None,
        proto_tag: str = "RAW",
        explicit_bkey: str | None = None,
        drop_duplicate_bkey: bool = False,
    ) -> bool:
        raw_name = raw_name.strip()
        if not raw_name or len(raw_name) > 100:
            return False
        if len(self.buttons) >= 256:
            return False

        bkey = explicit_bkey or resolve_button_key(raw_name)
        if bkey and bkey in BUTTON_KEY_TO_CATALOG:
            kt, cname = BUTTON_KEY_TO_CATALOG[bkey]
            sem_id = f"BK:{bkey}"
            if sem_id in self.used_semantic_ids or cname in self.used_labels:
                if drop_duplicate_bkey:
                    return False
                custom_lbl = clean_custom_button_label(raw_name)
                if not custom_lbl or custom_lbl.lower() == cname.lower() or custom_lbl in self.used_labels:
                    return False
                kt, cname, sem_id = 2003, custom_lbl, f"CUSTOM:{custom_lbl.lower()}"
                if sem_id in self.used_semantic_ids:
                    return False
            else:
                self.resolved_bkeys.add(bkey)
        else:
            cname = clean_custom_button_label(raw_name)
            if not cname or HAN_RE.search(cname):
                return False
            kt = 2003
            sem_id = f"CUSTOM:{cname.lower()}"
            if sem_id in self.used_semantic_ids or cname in self.used_labels:
                return False

        self.used_semantic_ids.add(sem_id)
        self.used_labels.add(cname)
        self.buttons.append(
            ParsedButtonWaveform(
                key_type=kt,
                key_name=cname,
                semantic_id=sem_id,
                primary_freq=primary[0],
                primary_pulses=primary[1],
                alt_freq=alternate[0] if alternate else None,
                alt_pulses=alternate[1] if alternate else None,
                protocol=proto_tag,
            )
        )
        return True


def decode_pronto_hex(pronto_str: str) -> tuple[int, tuple[int, ...]] | None:
    parts = pronto_str.strip().split()
    if len(parts) < 6:
        return None
    try:
        words = [int(w, 16) for w in parts]
    except ValueError:
        return None
    if words[0] != 0x0000 or words[1] <= 0:
        return None
    freq = int(round(1_000_000.0 / (words[1] * 0.241246)))
    freq = max(MIN_FREQUENCY_HZ, min(MAX_FREQUENCY_HZ, freq)) if 14_000 <= freq <= 62_000 else freq
    pair_count = words[2] + words[3]
    if pair_count <= 0 or len(words) < 4 + 2 * pair_count:
        return None
    unit_us = 1_000_000.0 / freq
    pulses = [max(1, int(round(c * unit_us))) for c in words[4 : 4 + 2 * pair_count]]
    try:
        return _validate_and_clean_pulses(freq, pulses)
    except ValueError:
        return None


# ---------------------------------------------------------------------------
# Source A: Flipper .ir Parser
# ---------------------------------------------------------------------------

def _parse_flipper_hex_le(raw: str) -> int:
    parts = raw.strip().split()
    if len(parts) not in (1, 2, 4) or any(not re.fullmatch(r"[0-9a-fA-F]{2}", p) for p in parts):
        raise ValueError(f"Invalid hex field: {raw!r}")
    return sum(int(byte_hex, 16) << (8 * idx) for idx, byte_hex in enumerate(parts))


def parse_flipper_ir_file(
    text: str,
    protocol_counter: Counter,
    skipped_protocol_counter: Counter,
) -> tuple[list[str], list[ParsedButtonWaveform]]:
    comments: list[str] = []
    header: dict[str, str] = {}
    entries: list[dict[str, str]] = []
    current: dict[str, str] | None = None

    for raw_line in text.lstrip("\ufeff").splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if line.startswith("#"):
            c = line.lstrip("#").strip()
            if c and current is None:
                comments.append(c)
            continue
        if ":" not in line:
            continue
        k, v = line.split(":", 1)
        k = k.strip()
        v = v.strip()
        if not k:
            continue
        if k == "name":
            current = {"name": v}
            entries.append(current)
            if len(entries) > 1024:
                break
        else:
            target = current if current is not None else header
            if k not in target:
                target[k] = v

    filetype = header.get("Filetype", "").strip().lower()
    if filetype not in {"ir signals file", "ir library file", "bruce ir file"} or header.get("Version") != "1" or not entries:
        return comments, []

    acc = ButtonAccumulator()
    for entry in entries:
        raw_name = entry.get("name", "").strip()
        if not raw_name:
            continue
        etype = entry.get("type", "").strip()
        primary: tuple[int, tuple[int, ...]] | None = None
        alternate: tuple[int, tuple[int, ...]] | None = None
        proto_tag = "RAW"

        try:
            if etype == "raw":
                freq = int(entry["frequency"])
                duty = float(entry.get("duty_cycle", "0.33"))
                if not (math.isfinite(duty) and 0.0 < duty < 1.0):
                    continue
                raw_pulses = [int(tok) for tok in entry["data"].split()]
                primary = _validate_and_clean_pulses(freq, raw_pulses)
                proto_tag = "RAW"
                protocol_counter["RAW"] += 1
            elif etype == "parsed":
                proto = entry.get("protocol", "").strip()
                addr = _parse_flipper_hex_le(entry["address"])
                cmd = _parse_flipper_hex_le(entry["command"])
                proto_tag = proto
                if proto == "NEC":
                    if 0 <= addr <= 0xFF and 0 <= cmd <= 0xFF:
                        primary = encode_nec(addr, cmd, extended=False)
                    elif 0 <= addr <= 0xFFFF and 0 <= cmd <= 0xFFFF:
                        primary = encode_nec_ext(addr, cmd) if cmd > 0xFF else encode_nec(addr, cmd, extended=True)
                    else:
                        continue
                elif proto == "NECext":
                    if not (0 <= addr <= 0xFFFF and 0 <= cmd <= 0xFFFF):
                        continue
                    primary = encode_nec_ext(addr, cmd)
                elif proto == "NEC42":
                    if not (0 <= addr <= 0x1FFF and 0 <= cmd <= 0xFF):
                        continue
                    primary = encode_nec42(addr, cmd, extended=False)
                elif proto == "NEC42ext":
                    if not (0 <= addr <= 0x03FF_FFFF and 0 <= cmd <= 0xFFFF):
                        continue
                    primary = encode_nec42(addr, cmd, extended=True)
                elif proto == "Pioneer":
                    primary = encode_pioneer(addr, cmd)
                elif proto == "Samsung32":
                    primary = encode_samsung32(addr, cmd)
                elif proto == "SIRC":
                    primary = encode_sirc(addr, cmd, bits=12)
                elif proto == "SIRC15":
                    primary = encode_sirc(addr, cmd, bits=15)
                elif proto == "SIRC20":
                    primary = encode_sirc(addr, cmd, bits=20)
                elif proto == "RC5":
                    primary, alternate = encode_rc5(addr, cmd, extended=False)
                elif proto == "RC5X":
                    primary, alternate = encode_rc5(addr, cmd, extended=True)
                elif proto == "RC6":
                    primary, alternate = encode_rc6(addr, cmd)
                elif proto == "Kaseikyo":
                    primary = encode_kaseikyo(addr, cmd)
                else:
                    skipped_protocol_counter[proto or "UNKNOWN"] += 1
                    continue
                primary = _validate_and_clean_pulses(primary[0], list(primary[1]))
                if alternate is not None:
                    alternate = _validate_and_clean_pulses(alternate[0], list(alternate[1]))
                protocol_counter[proto] += 1
            else:
                continue
        except (KeyError, ValueError):
            continue

        if primary is not None:
            acc.add(raw_name, primary, alternate, proto_tag)

    return comments, acc.buttons


# ---------------------------------------------------------------------------
# Source B: LIRC (.lircd.conf) Parser, Synthesizer & Appliance Classifier
# ---------------------------------------------------------------------------

@dataclass
class LircRemoteBlock:
    name: str = ""
    driver: str = ""
    comments: list[str] = field(default_factory=list)
    frequency: int | None = None
    bits: int = 0
    flags: set[str] = field(default_factory=set)
    header: tuple[int, int] = (0, 0)
    one: tuple[int, int] = (0, 0)
    zero: tuple[int, int] = (0, 0)
    two: tuple[int, int] = (0, 0)
    three: tuple[int, int] = (0, 0)
    plead: int = 0
    ptrail: int = 0
    foot: tuple[int, int] = (0, 0)
    repeat: tuple[int, int] = (0, 0)
    pre_data_bits: int = 0
    pre_data: int = 0
    post_data_bits: int = 0
    post_data: int = 0
    pre: tuple[int, int] = (0, 0)
    post: tuple[int, int] = (0, 0)
    gap: int = 0
    min_repeat: int = 0
    toggle_bit: int = 0
    toggle_bit_mask: int = 0
    toggle_mask: int = 0
    rc6_mask: int = 0
    codes: list[tuple[str, list[int]]] = field(default_factory=list)
    raw_codes: list[tuple[str, list[int]]] = field(default_factory=list)


def _parse_int_tok(tok: str) -> int:
    t = tok.strip()
    return int(t, 16) if t.lower().startswith("0x") else int(t, 10)


def _bit_reverse(val: int, bits: int) -> int:
    res = 0
    for _ in range(bits):
        res = (res << 1) | (val & 1)
        val >>= 1
    return res


def parse_lirc_conf(text: str) -> tuple[list[str], list[LircRemoteBlock]]:
    file_comments: list[str] = []
    blocks: list[LircRemoteBlock] = []
    section = "TOP"
    cur: LircRemoteBlock | None = None
    cur_raw: tuple[str, list[int]] | None = None
    pending_comments: list[str] = []

    for raw_line in text.lstrip("\ufeff").splitlines():
        stripped = raw_line.strip()
        if stripped.startswith("#"):
            c = stripped.lstrip("#").strip()
            if c:
                if not blocks and cur is None:
                    file_comments.append(c)
                if cur is not None:
                    cur.comments.append(c)
                else:
                    pending_comments.append(c)
            continue
        line = raw_line.split("#", 1)[0].strip()
        if not line:
            continue

        low = line.lower()
        if section == "TOP":
            if re.match(r"^begin\s+remote$", low):
                cur = LircRemoteBlock()
                cur.comments.extend(pending_comments)
                pending_comments.clear()
                blocks.append(cur)
                section = "REMOTE"
        elif section == "REMOTE":
            assert cur is not None
            if re.match(r"^end\s+remote$", low):
                cur = None
                section = "TOP"
            elif re.match(r"^begin\s+codes$", low):
                section = "CODES"
            elif re.match(r"^begin\s+raw_codes$", low):
                cur_raw = None
                section = "RAW_CODES"
            else:
                toks = line.split()
                key = toks[0].lower()
                try:
                    if key == "name" and len(toks) >= 2:
                        cur.name = line[len(toks[0]):].strip()
                    elif key == "driver" and len(toks) >= 2:
                        cur.driver = toks[1].strip().lower()
                    elif key == "frequency" and len(toks) >= 2:
                        cur.frequency = _parse_int_tok(toks[1])
                    elif key == "bits" and len(toks) >= 2:
                        cur.bits = _parse_int_tok(toks[1])
                    elif key == "flags" and len(toks) >= 2:
                        for fl in re.split(r"[|\s]+", line[len(toks[0]):].strip()):
                            if fl:
                                cur.flags.add(fl.upper())
                    elif key == "header" and len(toks) >= 3:
                        cur.header = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "one" and len(toks) >= 3:
                        cur.one = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "zero" and len(toks) >= 3:
                        cur.zero = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "two" and len(toks) >= 3:
                        cur.two = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "three" and len(toks) >= 3:
                        cur.three = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "plead" and len(toks) >= 2:
                        cur.plead = _parse_int_tok(toks[1])
                    elif key == "ptrail" and len(toks) >= 2:
                        cur.ptrail = _parse_int_tok(toks[1])
                    elif key == "foot" and len(toks) >= 3:
                        cur.foot = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "repeat" and len(toks) >= 3:
                        cur.repeat = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "pre_data_bits" and len(toks) >= 2:
                        cur.pre_data_bits = _parse_int_tok(toks[1])
                    elif key == "pre_data" and len(toks) >= 2:
                        cur.pre_data = _parse_int_tok(toks[1])
                    elif key == "post_data_bits" and len(toks) >= 2:
                        cur.post_data_bits = _parse_int_tok(toks[1])
                    elif key == "post_data" and len(toks) >= 2:
                        cur.post_data = _parse_int_tok(toks[1])
                    elif key == "pre" and len(toks) >= 3:
                        cur.pre = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "post" and len(toks) >= 3:
                        cur.post = (_parse_int_tok(toks[1]), _parse_int_tok(toks[2]))
                    elif key == "gap" and len(toks) >= 2:
                        cur.gap = _parse_int_tok(toks[1])
                    elif key == "min_repeat" and len(toks) >= 2:
                        cur.min_repeat = _parse_int_tok(toks[1])
                    elif key == "toggle_bit" and len(toks) >= 2:
                        cur.toggle_bit = _parse_int_tok(toks[1])
                    elif key == "toggle_bit_mask" and len(toks) >= 2:
                        cur.toggle_bit_mask = _parse_int_tok(toks[1])
                    elif key == "toggle_mask" and len(toks) >= 2:
                        cur.toggle_mask = _parse_int_tok(toks[1])
                    elif key == "rc6_mask" and len(toks) >= 2:
                        cur.rc6_mask = _parse_int_tok(toks[1])
                except ValueError:
                    continue
        elif section == "CODES":
            assert cur is not None
            if re.match(r"^end\s+codes$", low):
                section = "REMOTE"
            else:
                toks = line.split()
                if len(toks) >= 2 and len(cur.codes) < 512:
                    k_tok = toks[0].strip()
                    was_m = re.search(r"#\s*Was:\s*([^\r\n#]+)", raw_line, re.I)
                    if was_m:
                        was_lbl = was_m.group(1).strip()
                        ku = k_tok.upper()
                        if (
                            ku in {
                                "KEY_CYCLEWINDOWS", "KEY_AUX", "KEY_SLOW", "KEY_POWER2",
                                "KEY_SAVE", "KEY_CONFIG", "KEY_VENDOR", "KEY_AB",
                                "KEY_PROG1", "KEY_PROG2", "KEY_PROG3", "KEY_PROG4",
                            }
                            or re.fullmatch(r"KEY_[A-Z]|KEY_F\d{1,2}", ku)
                            or (ku == "KEY_ENTER" and resolve_button_key(was_lbl) in {"BACK", "EXIT"})
                        ):
                            if resolve_button_key(was_lbl) is not None:
                                k_tok = was_lbl
                    try:
                        cur.codes.append((k_tok, [_parse_int_tok(t) for t in toks[1:]]))
                    except ValueError:
                        continue
        elif section == "RAW_CODES":
            assert cur is not None
            if re.match(r"^end\s+raw_codes$", low):
                cur_raw = None
                section = "REMOTE"
            else:
                toks = line.split()
                if toks[0].lower() == "name":
                    kname = line[len(toks[0]):].strip()
                    if kname and len(cur.raw_codes) < 512:
                        cur_raw = (kname, [])
                        cur.raw_codes.append(cur_raw)
                elif cur_raw is not None:
                    try:
                        for t in toks:
                            cur_raw[1].append(_parse_int_tok(t))
                    except ValueError:
                        continue
    return file_comments, blocks


def synthesize_lirc_block_buttons(
    rem: LircRemoteBlock,
    brand_folder: str,
    protocol_counter: Counter,
    skipped_protocol_counter: Counter,
) -> tuple[list[ParsedButtonWaveform], set[str]]:
    acc = ButtonAccumulator()

    # 1. Raw codes
    if rem.raw_codes:
        raw_freq = rem.frequency if (rem.frequency and rem.frequency > 0) else 38_000
        for kname, pulses in rem.raw_codes:
            if kname.upper().startswith(("MOUSE_", "BTN_LEFT", "BTN_RIGHT", "BTN_MIDDLE")):
                continue
            try:
                cleaned = _validate_and_clean_pulses(raw_freq, list(pulses))
            except ValueError:
                continue
            if acc.add(kname, cleaned, None, "LIRC_RAW"):
                protocol_counter["LIRC_RAW"] += 1

    # 2. Parametric codes (bit-exact mirror of LIRC lib/transmit.c + config_file.c)
    if rem.codes:
        flags = set(rem.flags)
        unsupported = flags & {"GRUNDIG", "BO", "SERIAL", "GOLDSTAR"}
        if unsupported:
            skipped_protocol_counter["LIRC_" + sorted(unsupported)[0]] += len(rem.codes)
            return acc.buttons, acc.resolved_bkeys

        is_rc5 = bool(flags & {"RC5", "SHIFT_ENC"})
        is_rc6 = "RC6" in flags
        is_rcmm = "RCMM" in flags
        is_xmp = "XMP" in flags
        is_biphase = is_rc5 or is_rc6
        is_space_first = "SPACE_FIRST" in flags
        is_reverse = "REVERSE" in flags

        all_bits = rem.pre_data_bits + rem.bits + rem.post_data_bits
        if all_bits <= 0 or all_bits > 128 or rem.bits <= 0 or rem.bits > 64:
            return acc.buttons, acc.resolved_bkeys

        one = rem.one
        zero = rem.zero
        header = rem.header
        plead = rem.plead

        if is_rc5:
            if one == (0, 0):
                one = (889, 889)
            if zero == (0, 0):
                zero = (889, 889)
            if plead == 0 and header == (0, 0) and all_bits == 13:
                plead = 889
        elif is_rc6:
            if header == (0, 0):
                header = (2666, 889)
            if one == (0, 0):
                one = (444, 444)
            if zero == (0, 0):
                zero = (444, 444)

        valid_timings = True
        if is_rcmm:
            if any(pair[0] <= 0 or pair[1] <= 0 for pair in (zero, one, rem.two, rem.three)):
                valid_timings = False
            if rem.pre_data_bits % 2 != 0 or rem.bits % 2 != 0 or rem.post_data_bits % 2 != 0:
                valid_timings = False
        elif is_xmp:
            if zero[0] <= 0 or zero[1] <= 0 or one[1] <= 0:
                valid_timings = False
            if rem.pre_data_bits % 4 != 0 or rem.bits % 4 != 0 or rem.post_data_bits % 4 != 0:
                valid_timings = False
        else:
            if one[0] <= 0 or one[1] <= 0 or zero[0] <= 0 or zero[1] <= 0:
                valid_timings = False

        if not valid_timings:
            return acc.buttons, acc.resolved_bkeys

        freq = rem.frequency
        if freq is None or freq <= 0:
            if is_rc5 or is_rc6 or is_rcmm:
                freq = 36_000
            elif brand_folder.lower() == "sony" and 2100 <= header[0] <= 2700 and 450 <= header[1] <= 750:
                freq = 40_000
            elif all_bits == 48 and 3200 <= header[0] <= 3700 and 1550 <= header[1] <= 1900:
                freq = 37_000
            elif brand_folder.lower() == "pioneer" and 8200 <= header[0] <= 8800 and 4000 <= header[1] <= 4450:
                freq = 40_000
            else:
                freq = 38_000

        if not (MIN_FREQUENCY_HZ <= freq <= MAX_FREQUENCY_HZ):
            return acc.buttons, acc.resolved_bkeys

        rc6_mask = rem.rc6_mask
        toggle_bit_mask = rem.toggle_bit_mask
        if is_rc6 and rc6_mask == 0:
            if 0 < rem.toggle_bit <= all_bits:
                rc6_mask = 1 << (all_bits - rem.toggle_bit)
            elif all_bits >= 5:
                rc6_mask = 1 << (all_bits - 5)
        if rem.toggle_bit > 0 and toggle_bit_mask == 0 and rem.toggle_bit <= all_bits:
            toggle_bit_mask = 1 << (all_bits - rem.toggle_bit)
        if is_rc5 and toggle_bit_mask == 0 and rem.toggle_mask == 0 and all_bits == 13 and plead > 0:
            toggle_bit_mask = 0x800

        pre_val = _bit_reverse(rem.pre_data, rem.pre_data_bits) if (is_reverse and rem.pre_data_bits > 0) else rem.pre_data
        post_val = _bit_reverse(rem.post_data, rem.post_data_bits) if (is_reverse and rem.post_data_bits > 0) else rem.post_data
        tbm_bits = toggle_bit_mask.bit_count()

        def apply_toggle(bit_val: int, mask: int, toggle_active: bool) -> int:
            b = bit_val & 1
            if toggle_bit_mask and (mask & toggle_bit_mask):
                if tbm_bits == 1:
                    b = 1 if toggle_active else 0
                elif toggle_active:
                    b ^= 1
            if rem.toggle_mask and (mask & rem.toggle_mask) and toggle_active:
                b ^= 1
            return b

        def send_data_segment(builder: LevelPulseBuilder, data_in: int, nbits: int, done: int, toggle_active: bool) -> None:
            if nbits <= 0:
                return
            data = _bit_reverse(data_in, nbits)
            mask = 1 << (all_bits - 1 - done)
            if is_rcmm:
                for _ in range(0, nbits, 2):
                    b0 = apply_toggle(data, mask, toggle_active)
                    b1 = apply_toggle(data >> 1, mask >> 1, toggle_active)
                    dibit = (b1 << 1) | b0
                    pair = zero if dibit == 0 else (one if dibit == 2 else (rem.two if dibit == 1 else rem.three))
                    builder.add(True, pair[0])
                    builder.add(False, pair[1])
                    data >>= 2
                    mask >>= 2
                return
            if is_xmp:
                for _ in range(0, nbits, 4):
                    nibble = _bit_reverse(data & 0xF, 4)
                    builder.add(True, zero[0])
                    builder.add(False, zero[1] + nibble * one[1])
                    data >>= 4
                return
            for _ in range(nbits):
                b = apply_toggle(data, mask, toggle_active)
                if b == 1:
                    if is_biphase:
                        mult = 2 if (mask & rc6_mask) else 1
                        builder.add(False, mult * one[1])
                        builder.add(True, mult * one[0])
                    elif is_space_first:
                        builder.add(False, one[1])
                        builder.add(True, one[0])
                    else:
                        builder.add(True, one[0])
                        builder.add(False, one[1])
                else:
                    if mask & rc6_mask:
                        builder.add(True, 2 * zero[0])
                        builder.add(False, 2 * zero[1])
                    elif is_space_first:
                        builder.add(False, zero[1])
                        builder.add(True, zero[0])
                    else:
                        builder.add(True, zero[0])
                        builder.add(False, zero[1])
                data >>= 1
                mask >>= 1

        def build_single_frame(cval: int, is_rep: bool, toggle_active: bool, single_code: bool) -> tuple[int, ...]:
            b = LevelPulseBuilder()
            if is_rep and rem.repeat[0] > 0 and rem.repeat[1] > 0 and single_code:
                if "REPEAT_HEADER" in flags and header[0] > 0 and header[1] > 0:
                    b.add(True, header[0])
                    b.add(False, header[1])
                if plead > 0:
                    b.add(True, plead)
                b.add(True, rem.repeat[0])
                b.add(False, rem.repeat[1])
                if rem.ptrail > 0:
                    b.add(True, rem.ptrail)
                return b.build()

            if (not is_rep or "NO_HEAD_REP" not in flags) and header[0] > 0 and header[1] > 0:
                b.add(True, header[0])
                b.add(False, header[1])
            if plead > 0:
                b.add(True, plead)
            if rem.pre_data_bits > 0:
                send_data_segment(b, pre_val, rem.pre_data_bits, 0, toggle_active)
            if rem.pre[0] > 0 and rem.pre[1] > 0:
                b.add(True, rem.pre[0])
                b.add(False, rem.pre[1])
            send_data_segment(b, cval, rem.bits, rem.pre_data_bits, toggle_active)
            if rem.post[0] > 0 and rem.post[1] > 0:
                b.add(True, rem.post[0])
                b.add(False, rem.post[1])
            if rem.post_data_bits > 0:
                send_data_segment(b, post_val, rem.post_data_bits, rem.pre_data_bits + rem.bits, toggle_active)
            if rem.ptrail > 0:
                b.add(True, rem.ptrail)
            if (not is_rep or "NO_FOOT_REP" not in flags) and rem.foot[0] > 0 and rem.foot[1] > 0:
                b.add(False, rem.foot[0])
                b.add(True, rem.foot[1])
            return b.build()

        def build_full_waveform(seq_vals: list[int], toggle_active: bool) -> tuple[int, tuple[int, ...]] | None:
            single_code = len(seq_vals) == 1
            frames: list[tuple[int, ...]] = []
            if not single_code:
                for idx, cv in enumerate(seq_vals[:4]):
                    fr = build_single_frame(cv, is_rep=(idx > 0), toggle_active=toggle_active, single_code=False)
                    if not fr:
                        return None
                    frames.append(fr)
            else:
                fr0 = build_single_frame(seq_vals[0], is_rep=False, toggle_active=toggle_active, single_code=True)
                if not fr0:
                    return None
                frames.append(fr0)
                rep_count = min(max(rem.min_repeat, 0), 2)
                if rep_count > 0 and rem.gap > 0:
                    for _ in range(rep_count):
                        fr_rep = build_single_frame(seq_vals[0], is_rep=True, toggle_active=toggle_active, single_code=True)
                        if fr_rep:
                            frames.append(fr_rep)

            candidate_pulses = list(frames[0])
            if len(frames) > 1:
                merged: list[int] = []
                ok_multi = True
                for idx, fr in enumerate(frames):
                    merged.extend(fr)
                    if idx < len(frames) - 1:
                        fsum = sum(fr)
                        if idx == 0 and "NO_HEAD_REP" in flags and "CONST_LENGTH" in flags and header[0] > 0 and header[1] > 0:
                            fsum -= header[0] + header[1]
                        gap_us = (rem.gap - fsum) if ("CONST_LENGTH" in flags and rem.gap > fsum) else (rem.gap if rem.gap > 0 else 45_000)
                        gap_us = max(gap_us, 600)
                        if gap_us > 150_000:
                            ok_multi = False
                            break
                        merged.append(gap_us)
                if ok_multi and sum(merged) < MAX_TOTAL_DURATION_US:
                    candidate_pulses = merged

            try:
                return _validate_and_clean_pulses(freq, candidate_pulses)
            except ValueError:
                return None

        proto_tag = (
            "LIRC_RC6" if is_rc6 else
            "LIRC_RC5" if is_rc5 else
            "LIRC_RCMM" if is_rcmm else
            "LIRC_XMP" if is_xmp else
            "LIRC_SPACE_ENC"
        )
        has_dual_toggle = is_biphase and (toggle_bit_mask != 0 or rem.toggle_mask != 0)

        for kname, raw_seq in rem.codes:
            if not raw_seq or kname.upper().startswith(("MOUSE_", "BTN_LEFT", "BTN_RIGHT", "BTN_MIDDLE")):
                continue
            seq_vals = [_bit_reverse(c, rem.bits) if is_reverse else c for c in raw_seq]
            # In LIRC RC6, bit polarity is inverted relative to Philips RC6, so toggle_active=True corresponds to Philips T=0.
            state0_flag = True if (is_rc6 and tbm_bits == 1) else False
            p0 = build_full_waveform(seq_vals, state0_flag)
            if p0 is None:
                continue
            alt = None
            if has_dual_toggle:
                p1 = build_full_waveform(seq_vals, not state0_flag)
                if p1 is not None and p1[1] != p0[1]:
                    alt = p1
            if acc.add(kname, p0, alt, proto_tag):
                protocol_counter[proto_tag] += 1

    return acc.buttons, acc.resolved_bkeys


LIRC_PURE_AUDIO_BRANDS = {
    "advanced_acoustic", "arcam", "audiolab", "audiosource", "bose", "cambridge_audio",
    "denon", "dynaudio", "edifier", "eltax", "f&d", "harman_kardon", "jbl", "kanto",
    "kenwood", "klipsch", "lexicon", "marantz", "meridian", "nad", "nakamichi",
    "nubert", "onkyo", "quadral", "rega", "rio", "rme", "roksan", "rotel",
    "sennheiser", "sherwood", "slim_devices", "sven", "t+a", "tascam", "teac",
    "technics", "teufel", "tivoli", "topping", "yamaha",
}
LIRC_PURE_STB_BRANDS = {
    "accesshd", "adb", "allsat", "amstrad", "astro", "atlanta_dth", "azbox",
    "canalsat", "captiveworks", "chaparral", "comag", "comcast", "coolsat", "cox",
    "cryptobox", "directv", "dishnet", "dream_multimedia", "eagle_aspen", "echostar",
    "eltasat", "euroconsumers", "expressvu", "ferguson", "fortec", "foxtel", "fresat",
    "fte_maximal", "fuba", "galaxis", "general_instrument", "golden_interstart",
    "golden_media", "hirschmann", "hivion", "home_cable", "homecast", "hughes",
    "humax", "jerrold", "kaon", "kathrein", "lemon", "lifesat", "manhattan",
    "metronic", "multi_canal", "multichoice", "mvision", "nagra", "netgem",
    "nextwave", "ntl", "octaltv", "optex", "pace", "palcom", "panasat", "pansat",
    "phonotrend", "radix", " sab", "sagem", "satelco", "schwaiger",
    "scientific_atlanta", "sharpsat", "sky", "skymaster", "sonicview", "starsat",
    "starview", "strong", "technisat", "technotrend", "teleka", "telenet", "televes",
    "time_warner_cable", "tivo", "topfield", "triax", "viewsat", "virgin_media",
    "vuplus", "xoro", "zehnder", "zinwell",
}
LIRC_PURE_IPTV_BRANDS = {
    "amino", "cisco", "entone", "free", "infomir", "now_broadband_tv",
    "starhub", "t-online", "telecom_italia",
}
LIRC_PURE_BOX_BRANDS = {
    "amlogic", "apple", "archos", "boxee", "d-link", "dolamee", "droidbox",
    "dune", "linksys", "matricom", "minix", "netgear", "nvidia", "popcorn_hour",
    "qnap", "roku", "seagate", "sigma_designs", "sumvision", "syabas", "wd",
    "xtreamer", "zyxel",
}
LIRC_PURE_PJT_BRANDS = {
    "3m", "barco", "christie", "elmo", "infocus", "optoma", "proxima",
}
LIRC_PURE_CAMERA_BRANDS = {
    "canon", "chinon", "fujifilm", "kodak", "konica", "leica", "minolta",
    "nikon", "olympus", "pentax",
}
LIRC_PURE_LIGHT_BRANDS = {
    "i24", "iris_ohyama", "lightingever", "lutron", "osram", "takizumi",
}


def classify_lirc_category(
    brand_folder: str,
    model_stem: str,
    remote_name: str,
    comments: list[str],
    bkeys: set[str],
) -> int | None:
    bf = brand_folder.lower()
    stem_up = model_stem.upper()
    probe = f"{brand_folder} {model_stem} {remote_name} " + " ".join(comments[:25])
    probe_low = probe.lower()
    probe_no_theater = re.sub(r"(?i)\bhome\s+theat(?:er|re)\b", " ", probe_low)

    # 0. Exclude non-appliance bathroom bidets, electric fireplaces, PC laptops, and videoconferencing units
    if (
        bf in {"brondell", "dimplex", "whalen", "whalen_furniture"}
        or re.search(r"\b(?:bidet|fireplace|vaio|video[\s_-]*conferenc(?:e|ing))\b", probe_low)
    ):
        return None
    mode_suffix_m = re.search(r"(?i)[_\-\s](TV|DVD|VCR|BD|BLURAY|STB|SAT|CBL|CABLE|DVB|AMP|CD|TUNER|AUX)$", remote_name.strip())
    explicit_block_mode = mode_suffix_m.group(1).upper() if mode_suffix_m else None
    if explicit_block_mode in {"DVD", "VCR", "BD", "BLURAY"}:
        return 6
    if explicit_block_mode in {"STB", "SAT", "CBL", "CABLE", "DVB"}:
        return 5
    if explicit_block_mode in {"AMP", "CD", "TUNER", "AUX"}:
        return 9
    if explicit_block_mode == "TV":
        return 1

    # 1. Specialized appliances first (Vacuum, Purifier, Heater, AC, Fan, Light, Camera, Projector)
    if bf == "irobot" or re.search(r"\b(roomba|scooba|braava|deebot|robovac|hombot|navibot|robot\s*vacuum|vacuum\s*cleaner)\b", probe_low):
        return 14
    if re.search(r"\b(air\s*purifier|purifier|humidifier|plasmacluster|air\s*cleaner)\b", probe_low):
        return 12
    if bf in {"rinnai", "tansun"} or re.search(
        r"\b(water\s*heater|space\s*heater|ceramic\s*heater|infrared\s*heater|electric\s*heater)\b",
        probe_no_theater,
    ):
        return 13
    if re.search(r"\b(air\s*conditioner|aircon|window[_\-\s]*ac|split[_\-\s]*ac|portable\s*ac)\b", probe_low) or bf in {"ciat", "frigidaire", "carrier"}:
        return 2
    if bf in {"dyson", "hampton_bay", "harbor_breeze", "lasko", "bionaire", "vornado", "lucci_air", "atomberg", "kdk"} or re.search(
        r"\b(ceiling[_\-\s]*fan|tower[_\-\s]*fan|pedestal[_\-\s]*fan|stand[_\-\s]*fan|desk[_\-\s]*fan|wall[_\-\s]*fan|sfn\d+)\b",
        probe_low,
    ):
        return 3
    if ("OSCILLATION" in bkeys or "WIND_TYPE" in bkeys or "FAN_SPEED" in bkeys) and not (
        bkeys & {"CHANNEL_UP", "CHANNEL_DOWN", "VOLUME_UP", "VOLUME_DOWN", "PLAY", "EJECT"}
    ):
        if "ION" in bkeys or "HUMIDIFY" in bkeys:
            return 12
        if "TEMPERATURE_UP" in bkeys or "TEMPERATURE_DOWN" in bkeys:
            return 2
        return 3

    if bf in LIRC_PURE_LIGHT_BRANDS or re.search(
        r"\b(dimmer|light\s*control|ceiling\s*light|led\s*strip|led\s*bulb|rgb\s*controller|candle)\b",
        probe_low,
    ):
        return 8

    # Camera check (before Canon LV-* projector check)
    if bf == "canon" and re.match(r"^LV[\-_]", stem_up):
        return 4
    if bf in LIRC_PURE_CAMERA_BRANDS or re.search(
        r"\b(dslr|camcorder|handycam|cyber[\-\s]*shot|digital\s*camera|camera\s*remote|shutter|rmt[\-_]dslr|wl[\-_]d|rc[\-_][156]\b|ml[\-_]l3)\b",
        probe_low,
    ):
        return 7
    if "SHUTTER" in bkeys and not (bkeys & {"CHANNEL_UP", "CHANNEL_DOWN", "EJECT"}):
        return 7

    # Projector check
    if bf in LIRC_PURE_PJT_BRANDS:
        return 4
    if (
        (bf == "epson" and not re.search(r"\bprinter\b", probe_low))
        or (bf == "benq" and re.match(r"^(?:MP|W\d|PB|PE|MS|MW|MX|TH|HT|TK|GV|GP)", stem_up))
        or (bf == "sony" and re.match(r"^(?:RM[\-_]PJ|VPL[\-_]|V500)", stem_up))
        or (bf == "panasonic" and re.match(r"^PT[\-_]", stem_up))
        or (bf == "sanyo" and re.match(r"^(?:PLC|PLV|LP|CXKT|CXWY)", stem_up))
        or (bf == "nec" and re.match(r"^(?:RD[\-_]|NP[\-_]|LT|VT|MT|RU[\-_]M)", stem_up))
        or (bf == "toshiba" and re.match(r"^TDP[\-_]", stem_up))
        or (bf == "hitachi" and re.match(r"^CP[\-_]", stem_up))
        or (bf == "mitsubishi" and re.match(r"^(?:XD|HC|HD1000|LVP|XL)", stem_up))
        or (bf == "casio" and re.match(r"^(?:XJ|YT)", stem_up))
        or re.search(r"\b(projector|beamer|keystone)\b", probe_low)
        or (("FOCUS_PLUS" in bkeys or "FOCUS_MINUS" in bkeys or "FREEZE" in bkeys) and "CHANNEL_UP" not in bkeys)
    ):
        return 4

    # OTT Streaming Box / Media Player
    if bf in LIRC_PURE_BOX_BRANDS or re.search(
        r"\b(apple[_\-\s]*tv|fire[_\-\s]*tv|roku|o!play|oplay|wdtv|wd[_\-\s]*tv|popcorn\s*hour|media\s*streamer|streaming\s*player|android\s*tv\s*box|mibox)\b",
        probe_low,
    ):
        return 11

    # IPTV
    if bf in LIRC_PURE_IPTV_BRANDS or re.search(r"\b(iptv|freebox|livebox|b860h|mag25\d)\b", probe_low):
        return 10

    # STB (Satellite / Cable / DVB / PVR)
    if bf in LIRC_PURE_STB_BRANDS or re.search(
        r"\b(satellite|dvb[\-\s]*[stc2]?|set[\-\s]*top|cable\s*box|digital\s*receiver|sat\s*receiver|freeview|dbox2?|digibox|sky\+|skyq)\b",
        probe_low,
    ):
        return 5

    # Sony / Panasonic / Pioneer / Samsung / LG / Toshiba model-prefix disambiguation
    if bf == "sony":
        if re.match(r"^(?:RM[\-_](?:ED|GA|GD|Y|W|T|J|C|KZ)|RMT[\-_]TX|KDL|KD[\-_]|KV[\-_]|Bravia)", stem_up, re.I):
            return 1
        if re.match(r"^(?:RMT[\-_](?:B|D|V)|DVP[\-_]|BDP[\-_]|SLV[\-_]|RDR[\-_])", stem_up):
            return 6
        if re.match(r"^(?:RM[\-_](?:AAU|ADU|AMU|S|U|PP|SR|SC|D|MC|LJ|LP|RK|X)|RMT[\-_]C|STR[\-_]|CMT[\-_]|MHC[\-_]|TA[\-_]|CDP[\-_]|MDS[\-_])", stem_up):
            return 9
    if bf == "pioneer":
        if re.match(r"^(?:CU[\-_]DV|VXX|DVL|DV[\-_]|BDP[\-_]|CLD[\-_])", stem_up):
            return 6
        if re.match(r"^(?:CU[\-_](?:SX|XR|VSX|PD|F|A)|AXD|VSX|SX|PD|DEH|KEH)", stem_up):
            return 9
    if bf == "samsung":
        if re.match(r"^(?:AA59|BN59|TM\d|UE\d|UN\d|LE\d|LN\d|PS\d)", stem_up):
            return 1
        if re.match(r"^(?:AK59|AH59[\-_]02|DVD|BD[\-_])", stem_up):
            return 6
        if re.match(r"^(?:AH59|HT[\-_]|HW[\-_])", stem_up):
            return 9

    # Explicit DVD / Blu-ray / VCR cues
    if re.search(r"\b(dvd|blu[\-\s]*ray|bluray|bd\s*player|hd[\-\s]*dvd|vcr|videocassette|video\s*recorder|laserdisc|vcd)\b", probe_low):
        if not re.search(r"\b(av\s*receiver|amplifier|home\s*theat)\b", probe_low):
            return 6

    # Explicit Audio / Amplifier / Hi-Fi / CD cues (including Receiver (AV1/AV2) remotes)
    if bf in LIRC_PURE_AUDIO_BRANDS or re.search(
        r"\b(amplifier|av\s*receiver|audio\s*receiver|receiver\s*\(\s*av\d+\s*\)|receiver[\s_-]+av\d+|soundbar|sound\s*bar|hi[\-\s]*fi|hifi|stereo|cd\s*player|minidisc|tape\s*deck|tuner|subwoofer|speaker|equalizer|boombox|car\s*stereo|head\s*unit|wave\s*radio)\b",
        probe_low,
    ):
        return 9

    # Explicit TV cues
    if re.search(r"\b(television|lcd\s*tv|plasma\s*tv|crt\s*tv|led\s*tv|smart\s*tv|color\s*tv|colour\s*tv|\btv\b)\b", probe_low):
        return 1

    # Fallback by button semantics
    if "EJECT" in bkeys and (bkeys & {"PLAY", "PAUSE", "PLAY_PAUSE", "STOP", "TITLE", "SUBTITLES", "TOP_MENU"}):
        return 6
    if "CHANNEL_UP" in bkeys or "CHANNEL_DOWN" in bkeys:
        if (bkeys & {"RED", "GREEN", "YELLOW", "BLUE"}) and ("RECORD" in bkeys or "FAVORITE" in bkeys) and "SOURCE" not in bkeys:
            return 5
        return 1
    if (bkeys & {"PLAY", "PAUSE", "PLAY_PAUSE", "STOP", "NEXT", "PREVIOUS"}) and ("VOLUME_UP" in bkeys or "MUTE" in bkeys):
        return 9
    if ("VOLUME_UP" in bkeys or "VOLUME_DOWN" in bkeys) and (bkeys & {"MUTE", "SOURCE", "MENU", "DIGIT_1", "DIGIT_2"}):
        return 1
    if {"UP", "DOWN", "LEFT", "RIGHT", "OK"}.issubset(bkeys):
        return 11
    if "BRIGHTNESS" in bkeys or "LIGHT" in bkeys:
        return 8
    return None


# ---------------------------------------------------------------------------
# Source C: SmartIR (MIT) Broadlink 0x26 / Pronto / ESPHome Raw Parser
# ---------------------------------------------------------------------------

def decode_broadlink_0x26(b64_str: str, is_sony: bool = False) -> tuple[int, tuple[int, ...]] | None:
    s = b64_str.strip()
    if not s:
        return None
    pad = (-len(s)) % 4
    try:
        raw = base64.b64decode(s + ("=" * pad), validate=False)
    except Exception:
        return None
    # Physical layer hard check: ONLY accept 0x26 (IR); strictly reject 0xB2 / 0xB1 / 0xD7 RF!
    if len(raw) < 8 or raw[0] != 0x26:
        return None
    plen = raw[2] | (raw[3] << 8)
    if plen <= 0:
        return None
    payload = raw[4 : min(len(raw), 4 + plen)]
    pulses: list[int] = []
    i = 0
    n = len(payload)
    while i < n:
        if i + 1 < n and payload[i] == 0x0D and payload[i + 1] == 0x05:
            break
        if i + 2 < n and payload[i] == 0x00 and payload[i + 1] == 0x0D and payload[i + 2] == 0x05:
            break
        ticks = payload[i]
        i += 1
        if ticks == 0:
            if i + 1 >= n:
                break
            ticks = (payload[i] << 8) | payload[i + 1]
            i += 2
        us = max(1, int(round(ticks * BROADLINK_IR_TICK_US)))
        pulses.append(us)

    if not pulses:
        return None
    freq = 40_000 if (is_sony and len(pulses) >= 6 and 2100 <= pulses[0] <= 2750 and 450 <= pulses[1] <= 780) else 38_000
    try:
        return _validate_and_clean_pulses(freq, pulses)
    except ValueError:
        return None


def decode_tasmota_ir_json(raw_str: str) -> tuple[int, tuple[int, ...]] | None:
    try:
        obj = json.loads(raw_str)
    except Exception:
        return None
    if not isinstance(obj, dict):
        return None
    proto = str(obj.get("Protocol") or "").strip().upper()
    bits = int(obj.get("Bits") or 0)
    data_str = str(obj.get("Data") or "").strip()
    if not proto or not data_str:
        return None
    try:
        val = _parse_int_tok(data_str)
    except ValueError:
        return None
    if proto in {"NEC", "NECEXT"} and bits == 32:
        pulses: list[int] = [9000, 4500]
        for shift in range(31, -1, -1):
            bit = (val >> shift) & 1
            pulses.append(560)
            pulses.append(1690 if bit else 560)
        pulses.append(560)
        try:
            return _validate_and_clean_pulses(38_000, pulses)
        except ValueError:
            return None
    if proto == "SAMSUNG" and bits == 32:
        pulses = [4500, 4500]
        for shift in range(31, -1, -1):
            bit = (val >> shift) & 1
            pulses.append(560)
            pulses.append(1690 if bit else 560)
        pulses.append(560)
        try:
            return _validate_and_clean_pulses(38_000, pulses)
        except ValueError:
            return None
    if proto == "SONY" and bits in {12, 15, 20}:
        pulses = [2400, 600]
        for idx, shift in enumerate(range(bits - 1, -1, -1)):
            bit = (val >> shift) & 1
            pulses.append(1200 if bit else 600)
            if idx < bits - 1:
                pulses.append(600)
        try:
            return _validate_and_clean_pulses(40_000, pulses)
        except ValueError:
            return None
    return None


def decode_esphome_raw(raw_str: str, is_sony: bool = False) -> tuple[int, tuple[int, ...]] | None:
    s = raw_str.strip()
    if not s:
        return None
    if s.startswith("{"):
        return decode_tasmota_ir_json(s)
    try:
        arr = json.loads(s) if s.startswith("[") else [int(x.strip()) for x in s.split(",") if x.strip()]
    except Exception:
        return None
    if not isinstance(arr, list) or len(arr) < MIN_PULSES:
        return None
    builder = LevelPulseBuilder()
    has_neg = any(isinstance(x, (int, float)) and x < 0 for x in arr)
    for idx, val in enumerate(arr):
        if not isinstance(val, (int, float)) or int(val) == 0:
            continue
        iv = int(round(val))
        if has_neg:
            builder.add(iv > 0, abs(iv))
        else:
            builder.add(idx % 2 == 0, abs(iv))
    pulses = list(builder.build())
    if not pulses:
        return None
    freq = 40_000 if (is_sony and len(pulses) >= 6 and 2100 <= pulses[0] <= 2750 and 450 <= pulses[1] <= 780) else 38_000
    try:
        return _validate_and_clean_pulses(freq, pulses)
    except ValueError:
        return None


def decode_smartir_signal(
    encoding: str,
    payload: str,
    is_sony: bool,
    protocol_counter: Counter,
    rejection_counter: Counter,
) -> tuple[tuple[int, tuple[int, ...]], str] | None:
    enc = (encoding or "").strip()
    if enc == "Base64":
        s = payload.strip()
        if not s:
            return None
        try:
            raw_head = base64.b64decode(s[:12] + "===", validate=False)
        except Exception:
            return None
        if not raw_head:
            return None
        if raw_head[0] != 0x26:
            rejection_counter[f"smartir_non_ir_rf_packet:0x{raw_head[0]:02x}"] += 1
            return None
        res = decode_broadlink_0x26(s, is_sony=is_sony)
        if res is not None:
            protocol_counter["SMARTIR_BROADLINK_0x26"] += 1
            return res, "SMARTIR_BROADLINK_0x26"
    elif enc == "Pronto":
        res = decode_pronto_hex(payload)
        if res is not None:
            protocol_counter["SMARTIR_PRONTO"] += 1
            return res, "SMARTIR_PRONTO"
    elif enc == "Raw":
        res = decode_esphome_raw(payload, is_sony=is_sony)
        if res is not None:
            protocol_counter["SMARTIR_ESPHOME_RAW"] += 1
            return res, "SMARTIR_ESPHOME_RAW"
    return None


def parse_smartir_json_commands(
    domain: str,
    data: dict,
    is_sony: bool,
    protocol_counter: Counter,
    rejection_counter: Counter,
) -> tuple[list[ParsedButtonWaveform], set[str]]:
    enc = str(data.get("commandsEncoding", "")).strip()
    cmds = data.get("commands")
    if not isinstance(cmds, dict) or enc not in {"Base64", "Pronto", "Raw"}:
        return [], set()

    acc = ButtonAccumulator()
    has_on = any(k.lower() in {"on", "power", "toggle"} for k in cmds)

    def add_leaf(label: str, val: str, explicit_bkey: str | None = None) -> None:
        decoded = decode_smartir_signal(enc, val, is_sony, protocol_counter, rejection_counter)
        if decoded is not None:
            acc.add(label, decoded[0], None, decoded[1], explicit_bkey=explicit_bkey)

    if domain == "climate":
        # Only used for heat-only heaters (e.g. Rinnai Enduro / Dynamo / Avenger)
        if isinstance(cmds.get("off"), str):
            add_leaf("Off", cmds["off"], explicit_bkey="POWER_OFF")
        heat_map = cmds.get("heat")
        if isinstance(heat_map, dict):
            first_power_assigned = False
            for fan_mode, temp_dict in heat_map.items():
                if isinstance(temp_dict, str):
                    bkey = "POWER_ON" if not first_power_assigned else None
                    first_power_assigned = True
                    add_leaf(f"Heat {fan_mode}", temp_dict, explicit_bkey=bkey)
                elif isinstance(temp_dict, dict):
                    sorted_temps = sorted(
                        temp_dict.items(),
                        key=lambda kv: (float(kv[0]) if re.fullmatch(r"\d+(?:\.\d+)?", str(kv[0])) else 999.0, str(kv[0])),
                    )
                    # Handle step-macro arrays (e.g. Rinnai Enduro / Dynamo / Avenger: [PowerOn, TempDown..., TempUp...])
                    list_entries = [(tk, cv) for tk, cv in sorted_temps if isinstance(cv, list) and cv]
                    if list_entries:
                        first_list = [x.strip() for x in list_entries[0][1] if isinstance(x, str) and x.strip()]
                        if first_list:
                            on_pkt = first_list[0]
                            if not first_power_assigned:
                                add_leaf("On", on_pkt, explicit_bkey="POWER_ON")
                                first_power_assigned = True
                            down_pkt = next((x for x in first_list[1:] if x != on_pkt), None)
                            if down_pkt:
                                add_leaf("Temp -", down_pkt, explicit_bkey="TEMPERATURE_DOWN")
                            up_pkt: str | None = None
                            for _tk, cv in list_entries[1:]:
                                strs = [x.strip() for x in cv if isinstance(x, str) and x.strip()]
                                cand_up = next((x for x in reversed(strs) if x not in {on_pkt, down_pkt}), None)
                                if cand_up:
                                    up_pkt = cand_up
                                    break
                            if up_pkt:
                                add_leaf("Temp +", up_pkt, explicit_bkey="TEMPERATURE_UP")
                    # Pick representative comfort temperatures so the panel stays crisp
                    for idx, (temp_k, code_str) in enumerate(sorted_temps):
                        if not isinstance(code_str, str):
                            continue
                        if not first_power_assigned and str(temp_k) in {"20", "21", "22"}:
                            add_leaf("On", code_str, explicit_bkey="POWER_ON")
                            first_power_assigned = True
                        if idx == 0 or idx == len(sorted_temps) - 1 or str(temp_k) in {"18", "20", "22", "24", "26"}:
                            lbl = f"{temp_k}C" if str(fan_mode).lower() in {"default", "auto", "low"} else f"{fan_mode.title()} {temp_k}C"
                            add_leaf(lbl, code_str)
            if not first_power_assigned:
                for fan_mode, temp_dict in heat_map.items():
                    if isinstance(temp_dict, dict):
                        for temp_k, code_str in temp_dict.items():
                            if isinstance(code_str, str):
                                add_leaf("On", code_str, explicit_bkey="POWER_ON")
                                first_power_assigned = True
                                break
                    if first_power_assigned:
                        break
        return acc.buttons, acc.resolved_bkeys

    # Fan, Light, Media Player
    fan_speed_primary_assigned = False
    source_primary_assigned = False

    for k, v in cmds.items():
        kl = k.strip().lower()
        if isinstance(v, str):
            bkey: str | None = None
            lbl = k
            if kl == "off":
                bkey = "POWER_OFF" if has_on else "POWER"
            elif kl == "on":
                bkey = "POWER_ON"
            elif kl in {"power", "toggle"}:
                bkey = "POWER"
            elif kl == "volumeup":
                bkey = "VOLUME_UP"
            elif kl == "volumedown":
                bkey = "VOLUME_DOWN"
            elif kl == "previouschannel":
                bkey = "CHANNEL_DOWN"
            elif kl == "nextchannel":
                bkey = "CHANNEL_UP"
            elif kl in {"oscillate", "swing"}:
                bkey = "OSCILLATION"
            elif kl in {"direction", "reverse"}:
                bkey = "WIND_DIRECTION"
            add_leaf(lbl, v, explicit_bkey=bkey)
        elif isinstance(v, dict):
            if kl == "sources":
                for sk, sv in v.items():
                    if not isinstance(sv, str):
                        continue
                    skl = sk.strip().lower()
                    if not source_primary_assigned and skl in {"input", "source", "toggle", "av", "tv"}:
                        add_leaf(sk, sv, explicit_bkey="SOURCE")
                        source_primary_assigned = True
                    else:
                        add_leaf(sk, sv)
                if not source_primary_assigned:
                    for sk, sv in v.items():
                        if isinstance(sv, str):
                            # Keep clean named inputs; also ensure SOURCE is mapped if key is generic
                            break
            elif kl in {"default", "normal"}:
                items = [(sk, sv) for sk, sv in v.items() if isinstance(sv, str)]
                for idx, (sk, sv) in enumerate(items):
                    if not fan_speed_primary_assigned and idx == 0:
                        add_leaf("Fan Speed", sv, explicit_bkey="FAN_SPEED")
                        fan_speed_primary_assigned = True
                    add_leaf(f"Speed {sk.title()}", sv)
            elif kl == "preset_mode":
                for sk, sv in v.items():
                    if isinstance(sv, str):
                        add_leaf(sk, sv)
            else:
                # Named fan mode dict (e.g. "nature": {"low": ..., "high": ...}, "sleep": {...})
                items = [(sk, sv) for sk, sv in v.items() if isinstance(sv, str)]
                if items:
                    mode_bkey = resolve_button_key(kl)
                    if mode_bkey in {"WIND_TYPE", "SLEEP", "AUTO", "TURBO", "ECO", "ION"}:
                        add_leaf(kl, items[0][1], explicit_bkey=mode_bkey)
                    for sk, sv in items:
                        add_leaf(f"{k.title()} {sk.title()}", sv)

    return acc.buttons, acc.resolved_bkeys


def classify_smartir_category(domain: str, mfg: str, model_str: str, bkeys: set[str]) -> int:
    probe = f"{mfg} {model_str}".lower()
    if domain == "light":
        return 8
    if domain == "climate":
        return 13
    if domain == "fan":
        if any(w in probe for w in ("purifier", "purify", "air cleaner", "hepa", "plasmacluster")) or "ION" in bkeys:
            return 12
        return 3
    # media_player
    if any(w in probe for w in ("optoma", "epson", "benq", "projector", "hd27", "mg-850hd")):
        return 4
    if any(w in probe for w in ("mibox", "mi box", "apple tv", "roku", "fire tv", "shield")):
        return 11
    if any(w in probe for w in ("b860h", "iptv", "mag25")):
        return 10
    if any(w in probe for w in ("skyq", "sky q", "tds850", "tdc850", "pvr", "meo", "j-103bf")):
        return 5
    if any(w in probe for w in (
        "yamaha", "denon", "onkyo", "marantz", "pioneer", "cambridge audio", "rme",
        "edifier", "kanto", "logitech", "jbl", "bose", "avr-", "rx-v", "rx-5", "htr-",
        "yas-", "ax-", "axr", "z906", "z-5500", "z-5450", "sb160", "jblbar", "gsb-810",
        "ht-j", "soundbar", "dac"
    )):
        return 9
    return 1


# ---------------------------------------------------------------------------
# Source D: GirrLib (.girr XML, CC0-1.0) Parser
# ---------------------------------------------------------------------------

def parse_girr_file(
    xml_path: Path,
    protocol_counter: Counter,
    skipped_protocol_counter: Counter,
) -> list[tuple[str, str, str, list[str], list[ParsedButtonWaveform], set[str]]]:
    """Return list of (manufacturer, model_name, device_class, comments, buttons, bkeys)."""
    try:
        raw_bytes = xml_path.read_bytes()
        root = ET.fromstring(raw_bytes)
    except Exception:
        return []

    def local_tag(el: ET.Element) -> str:
        return el.tag.split("}")[-1]

    remotes_out: list[tuple[str, str, str, list[str], list[ParsedButtonWaveform], set[str]]] = []
    remote_elems = [el for el in root.iter() if local_tag(el) == "remote"]

    for rem_el in remote_elems:
        mfg = (rem_el.attrib.get("manufacturer") or "").strip()
        mdl = (
            rem_el.attrib.get("model")
            or rem_el.attrib.get("displayName")
            or rem_el.attrib.get("remoteName")
            or rem_el.attrib.get("name")
            or ""
        ).strip()
        dclass = (rem_el.attrib.get("deviceClass") or "").strip()
        notes = [rem_el.attrib.get("comment", "")]
        for ch in rem_el:
            if local_tag(ch) == "notes" and ch.text:
                notes.append(ch.text.strip())

        # Inherit commandSet-level protocol parameters if defined
        acc = ButtonAccumulator()
        for cs_el in [el for el in rem_el.iter() if local_tag(el) == "commandSet"]:
            cs_proto = ""
            cs_params: dict[str, int] = {}
            for child in cs_el:
                if local_tag(child) == "parameters":
                    cs_proto = (child.attrib.get("protocol") or "").strip().lower()
                    for p_el in child:
                        if local_tag(p_el) == "parameter":
                            pn = (p_el.attrib.get("name") or "").strip().upper()
                            pv = (p_el.attrib.get("value") or "").strip()
                            try:
                                cs_params[pn] = _parse_int_tok(pv)
                            except ValueError:
                                pass

            for cmd_el in [child for child in cs_el if local_tag(child) == "command"]:
                cname = (cmd_el.attrib.get("name") or "").strip()
                if not cname:
                    continue
                primary: tuple[int, tuple[int, ...]] | None = None
                alternate: tuple[int, tuple[int, ...]] | None = None
                proto_tag = "GIRR"

                # 1. Try <ccf> Pronto Hex first if present
                ccf_el = next((c for c in cmd_el if local_tag(c) == "ccf" and c.text), None)
                if ccf_el is not None and ccf_el.text:
                    pr = decode_pronto_hex(ccf_el.text)
                    if pr is not None:
                        primary = pr
                        proto_tag = "GIRR_CCF"

                # 2. Try <raw>
                if primary is None:
                    raw_el = next((c for c in cmd_el if local_tag(c) == "raw"), None)
                    if raw_el is not None:
                        try:
                            rfreq = int(raw_el.attrib.get("frequency", "38000"))
                        except ValueError:
                            rfreq = 38_000
                        seq_texts: list[str] = []
                        for sub_el in raw_el:
                            if local_tag(sub_el) in {"intro", "repeat"} and sub_el.text:
                                seq_texts.append(sub_el.text)
                        if not seq_texts and raw_el.text:
                            seq_texts.append(raw_el.text)
                        pulses: list[int] = []
                        for st in seq_texts:
                            for tok in st.split():
                                try:
                                    pulses.append(abs(int(tok)))
                                except ValueError:
                                    pass
                        try:
                            primary = _validate_and_clean_pulses(rfreq, pulses)
                            proto_tag = "GIRR_RAW"
                        except ValueError:
                            primary = None

                # 3. Try <parameters>
                if primary is None:
                    p_node = next((c for c in cmd_el if local_tag(c) == "parameters"), None)
                    proto = cs_proto
                    params = dict(cs_params)
                    if p_node is not None:
                        if p_node.attrib.get("protocol"):
                            proto = p_node.attrib["protocol"].strip().lower()
                        for pe in p_node:
                            if local_tag(pe) == "parameter":
                                pn = (pe.attrib.get("name") or "").strip().upper()
                                pv = (pe.attrib.get("value") or "").strip()
                                try:
                                    params[pn] = _parse_int_tok(pv)
                                except ValueError:
                                    pass
                    # Command-level F attribute shorthand
                    if "F" not in params and cmd_el.attrib.get("F"):
                        try:
                            params["F"] = _parse_int_tok(cmd_el.attrib["F"])
                        except ValueError:
                            pass

                    if proto and "F" in params:
                        d_val = params.get("D", 0)
                        s_val = params.get("S")
                        f_val = params["F"]
                        try:
                            if proto in {"nec1", "nec2", "nec"}:
                                addr16 = (d_val & 0xFF) | (((s_val & 0xFF) if s_val is not None else ((~d_val) & 0xFF)) << 8)
                                primary = encode_nec(addr16, f_val, extended=(s_val is not None))
                                proto_tag = "GIRR_NEC"
                            elif proto == "rc5":
                                primary, alternate = encode_rc5(d_val, f_val, extended=True)
                                proto_tag = "GIRR_RC5"
                            elif proto == "rc6":
                                primary, alternate = encode_rc6(d_val, f_val)
                                proto_tag = "GIRR_RC6"
                            elif proto in {"sony12", "sony15", "sony20"}:
                                sbits = int(proto.replace("sony", ""))
                                addr_s = d_val if sbits != 20 else ((d_val & 0x1F) | ((s_val or 0) << 5))
                                primary = encode_sirc(addr_s, f_val, bits=sbits)
                                proto_tag = f"GIRR_{proto.upper()}"
                            elif proto == "panasonic":
                                primary = encode_panasonic_girr(d_val, s_val or 0, f_val)
                                proto_tag = "GIRR_PANASONIC"
                            elif proto == "samsung32":
                                primary = encode_samsung32(d_val, f_val)
                                proto_tag = "GIRR_SAMSUNG32"
                            elif proto == "pioneer":
                                primary = encode_pioneer(d_val, f_val)
                                proto_tag = "GIRR_PIONEER"
                            else:
                                skipped_protocol_counter[f"GIRR:{proto}"] += 1
                        except ValueError:
                            primary = None

                if primary is not None:
                    try:
                        primary = _validate_and_clean_pulses(primary[0], list(primary[1]))
                        if alternate is not None:
                            alternate = _validate_and_clean_pulses(alternate[0], list(alternate[1]))
                    except ValueError:
                        continue
                    if acc.add(cname, primary, alternate, proto_tag):
                        protocol_counter[proto_tag] += 1

        if len(acc.buttons) >= MIN_BUTTONS_PER_REMOTE:
            remotes_out.append((mfg, mdl, dclass, notes, acc.buttons, acc.resolved_bkeys))

    return remotes_out


def classify_girr_category(brand_folder: str, model_str: str, dclass: str, bkeys: set[str]) -> int | None:
    dc = dclass.strip().lower()
    probe_low = f"{brand_folder} {model_str} {dclass}".lower()
    if re.search(r"\b(?:bidet|fireplace|vaio|video[\s_-]*conferenc(?:e|ing))\b", probe_low):
        return None
    if re.search(r"\breceiver\s*\(\s*av\d+\s*\)|\breceiver[\s_-]+av\d+\b", probe_low):
        return 9
    if dc in {"tv"}:
        return 1
    if dc in {"hvac"}:
        return 2
    if dc in {"projector", "screen"}:
        return 4
    if dc in {"sat", "stb", "cable"}:
        return 5
    if dc in {"bluray", "dvd", "vcr", "ultra bluray", "ld", "laserdisk"}:
        return 6
    if dc in {"camera"}:
        return 7
    if dc in {"light", "ha"}:
        return 8
    if dc in {
        "audio", "misc_audio", "receiver", "av receiver", "avr", "soundbar",
        "cd", "tape", "tuner", "surround sound processor", "headphone amplifier",
        "bluetooth_transceiver",
    }:
        return 9
    if dc in {"media streamer", "video streamer", "streamer", "media player", "mediacenter"}:
        return 11
    if dc in {"game console", "keyboard"}:
        return None
    return classify_lirc_category(brand_folder, model_str, model_str, [dclass], bkeys)


# ---------------------------------------------------------------------------
# Waveform Set Signature (for exact & cross-source deduplication)
# ---------------------------------------------------------------------------

def pulse_bucket_signature(freq: int, pulses: tuple[int, ...]) -> str:
    freq_k = round(freq / 1000.0)
    quantized = [int(round(math.log(max(p, 50)) * 12.0)) for p in pulses]
    raw_str = f"{freq_k}:{len(pulses)}:" + ",".join(map(str, quantized))
    return hashlib.sha1(raw_str.encode("ascii")).hexdigest()[:16]


def remote_waveform_set_signature(buttons: list[ParsedButtonWaveform]) -> frozenset[tuple[str, str, str]]:
    items: set[tuple[str, str, str]] = set()
    for b in buttons:
        p_sig = pulse_bucket_signature(b.primary_freq, b.primary_pulses)
        a_sig = pulse_bucket_signature(b.alt_freq, b.alt_pulses) if (b.alt_freq and b.alt_pulses) else ""
        items.add((b.semantic_id, p_sig, a_sig))
    return frozenset(items)


# ---------------------------------------------------------------------------
# Brand Alignment Engine (preserves all baseline + v8 brand_idx rows without gaps)
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class BrandDescriptor:
    existing_idx: int | None
    norm_key: str
    name_cn: str
    name_en: str
    name_tw: str
    pinyin: str


class BrandAligner:
    def __init__(self, conn: sqlite3.Connection) -> None:
        self.existing_brands: dict[int, tuple[int, str, str, str, str, int]] = {}
        self.remote_counts: Counter[int] = Counter()
        for bidx, cnt in conn.execute("SELECT brand_idx, COUNT(*) FROM remotes GROUP BY brand_idx"):
            self.remote_counts[bidx] = cnt

        self.norm_en_to_candidates: dict[str, list[int]] = defaultdict(list)
        self.norm_cn_to_candidates: dict[str, list[int]] = defaultdict(list)
        self.norm_tw_to_candidates: dict[str, list[int]] = defaultdict(list)
        max_bidx = 0
        max_gid = 1103806850000

        for row in conn.execute(
            "SELECT brand_idx, global_id, name_cn, name_en, name_tw, pinyin, supported_types_mask "
            "FROM brands ORDER BY brand_idx"
        ):
            bidx, gid, ncn, nen, ntw, py, mask = row
            self.existing_brands[bidx] = (gid or 0, ncn or "", nen or "", ntw or "", py or "", mask or 0)
            if bidx > max_bidx:
                max_bidx = bidx
            if gid and gid > max_gid:
                max_gid = gid
            if bidx not in (0, 1745, 1757, 1766):
                nen_norm = norm_alnum(nen or "")
                if nen_norm:
                    self.norm_en_to_candidates[nen_norm].append(bidx)
                if nen and "&" in nen:
                    and_norm = norm_alnum(nen.replace("&", " and "))
                    if and_norm and bidx not in self.norm_en_to_candidates[and_norm]:
                        self.norm_en_to_candidates[and_norm].append(bidx)
                cn_key = (ncn or "").strip().lower()
                if cn_key and cn_key not in {"其它", "其他", "未知", "通用", "万能"}:
                    self.norm_cn_to_candidates[cn_key].append(bidx)
                tw_key = (ntw or "").strip().lower()
                if tw_key and tw_key not in {"其它", "其他", "未知", "通用", "萬能"}:
                    self.norm_tw_to_candidates[tw_key].append(bidx)

        self.initial_max_brand_idx = max_bidx
        self.next_brand_idx = max_bidx + 1
        self.next_global_id = max_gid + 1000
        self.new_brands: dict[int, tuple[int, str, str, str, str, int]] = {}
        self.norm_new_to_idx: dict[str, int] = {}
        self.mask_updates: dict[int, int] = {}

    def _pick_best_existing(self, candidates: list[int], raw_en: str) -> int:
        def rank(bidx: int) -> tuple[int, int, int, int]:
            _, ncn, nen, _, _, _ = self.existing_brands[bidx]
            exact_case = 1 if nen.strip().lower() == raw_en.strip().lower() else 0
            has_han_cn = 1 if HAN_RE.search(ncn) else 0
            rcount = self.remote_counts[bidx]
            return (has_han_cn, rcount, exact_case, -bidx)

        return max(candidates, key=rank)

    @staticmethod
    def format_clean_english_brand(raw_folder: str) -> str:
        text = raw_folder.replace("_and_", " & ").replace("&", " & ").replace("_", " ").replace("+", " & ").strip()
        text = re.sub(r"([a-z]{2,})([A-Z][a-z]{2,})", r"\1 \2", text)
        text = re.sub(r"\s+", " ", text).strip()
        if HAN_RE.search(text) or "\u00b7" in text or not text:
            raise ValueError(f"Invalid English brand name: {raw_folder!r}")

        out_tokens: list[str] = []
        for tok in text.split(" "):
            if tok == "&":
                out_tokens.append("&")
                continue
            up = re.sub(r"[^A-Za-z0-9]", "", tok).upper()
            if up in UPPERCASE_BRAND_ACRONONYMS:
                out_tokens.append(tok.upper())
            elif tok.islower() or tok.isupper():
                out_tokens.append("-".join(part.capitalize() for part in tok.split("-")))
            else:
                out_tokens.append(tok)
        return " ".join(out_tokens)

    def identify(self, top_folder: str, raw_brand_folder: str, stem: str) -> BrandDescriptor | None:
        nb = norm_alnum(raw_brand_folder)
        inferred_folder = raw_brand_folder
        if top_folder == "SuperSonic" and (nb in UNKNOWN_BRAND_TOKENS or not nb or raw_brand_folder == "_ROOT_"):
            nb = "supersonic"
            inferred_folder = "SuperSonic"
        elif nb in UNKNOWN_BRAND_TOKENS or not nb:
            first_tok = re.split(r"[_\-\s]+", stem)[0] if stem else ""
            nf = norm_alnum(first_tok)
            if nf and nf not in UNKNOWN_BRAND_TOKENS and len(nf) >= 3:
                if (
                    nf in CURATED_BRAND_ALIASES_TO_IDX
                    or nf in self.norm_en_to_candidates
                    or nf in CURATED_NEW_BRAND_METADATA
                ):
                    nb = nf
                    inferred_folder = first_tok
            if nb in UNKNOWN_BRAND_TOKENS or not nb:
                return None

        if nb in CURATED_BRAND_ALIASES_TO_IDX:
            bidx = CURATED_BRAND_ALIASES_TO_IDX[nb]
            if bidx in self.existing_brands:
                _, ncn, nen, ntw, py, _ = self.existing_brands[bidx]
                return BrandDescriptor(bidx, f"existing:{bidx}", ncn, nen, ntw, py)

        if nb in self.norm_en_to_candidates:
            bidx = self._pick_best_existing(self.norm_en_to_candidates[nb], inferred_folder)
            _, ncn, nen, ntw, py, _ = self.existing_brands[bidx]
            return BrandDescriptor(bidx, f"existing:{bidx}", ncn, nen, ntw, py)

        if nb in CURATED_NEW_BRAND_METADATA:
            ncn, nen, ntw, py = CURATED_NEW_BRAND_METADATA[nb]
        else:
            try:
                nen = self.format_clean_english_brand(inferred_folder)
            except ValueError:
                return None
            ncn = nen
            ntw = nen
            py = re.sub(r"[^a-zA-Z0-9 ]+", " ", nen).lower().strip()
            py = re.sub(r"\s+", " ", py) or nb

        return BrandDescriptor(None, f"new:{nb}", ncn, nen, ntw, py)

    def identify_multilingual(
        self,
        raw_cn: str,
        raw_en: str,
        raw_tw: str,
        stem: str = "",
    ) -> BrandDescriptor | None:
        """Align brand by CN/TW/EN names against existing Rimoat brands without trusting foreign IDs."""
        cn_clean = (raw_cn or "").strip()
        tw_clean = (raw_tw or "").strip()
        en_clean = (raw_en or "").strip()
        if cn_clean.lower() in {"其它", "其他", "未知", "通用", "万能", "测试"}:
            cn_clean = ""
        if tw_clean.lower() in {"其它", "其他", "未知", "通用", "萬能", "測試"}:
            tw_clean = ""
        if norm_alnum(en_clean) in UNKNOWN_BRAND_TOKENS:
            en_clean = ""
        if not (cn_clean or tw_clean or en_clean):
            return None

        if cn_clean and cn_clean.lower() in self.norm_cn_to_candidates:
            bidx = self._pick_best_existing(self.norm_cn_to_candidates[cn_clean.lower()], en_clean or cn_clean)
            _, ncn, nen, ntw, py, _ = self.existing_brands[bidx]
            return BrandDescriptor(bidx, f"existing:{bidx}", ncn, nen, ntw, py)
        if tw_clean and tw_clean.lower() in self.norm_tw_to_candidates:
            bidx = self._pick_best_existing(self.norm_tw_to_candidates[tw_clean.lower()], en_clean or tw_clean)
            _, ncn, nen, ntw, py, _ = self.existing_brands[bidx]
            return BrandDescriptor(bidx, f"existing:{bidx}", ncn, nen, ntw, py)
        if en_clean:
            desc = self.identify("IRext", en_clean, stem)
            if desc is not None:
                if desc.existing_idx is None:
                    # Prefer valid CN/TW display names only when name_en itself is clean ASCII.
                    if HAN_RE.search(desc.name_en) or "\u00b7" in desc.name_en or not desc.name_en.strip():
                        return None
                    ncn = cn_clean or desc.name_cn
                    ntw = tw_clean or cn_clean or desc.name_tw
                    return BrandDescriptor(None, desc.norm_key, ncn, desc.name_en, ntw, desc.pinyin)
                return desc
        return None

    def materialize(self, desc: BrandDescriptor, category_id: int) -> tuple[int, bool]:
        if desc.existing_idx is not None:
            bidx = desc.existing_idx
            is_reused = True
        elif desc.norm_key in self.norm_new_to_idx:
            bidx = self.norm_new_to_idx[desc.norm_key]
            is_reused = False
        else:
            bidx = self.next_brand_idx
            self.next_brand_idx += 1
            gid = self.next_global_id
            self.next_global_id += 1
            self.new_brands[bidx] = (gid, desc.name_cn, desc.name_en, desc.name_tw, desc.pinyin, 0)
            self.norm_new_to_idx[desc.norm_key] = bidx
            is_reused = False

        bit = 1 << category_id
        if bidx in self.existing_brands:
            _, _, _, _, _, old_mask = self.existing_brands[bidx]
            base_mask = self.mask_updates.get(bidx, old_mask)
            if (base_mask & bit) == 0:
                self.mask_updates[bidx] = base_mask | bit
        else:
            gid, ncn, nen, ntw, py, old_mask = self.new_brands[bidx]
            self.new_brands[bidx] = (gid, ncn, nen, ntw, py, old_mask | bit)

        return bidx, is_reused


# ---------------------------------------------------------------------------
# Upstream License Verification
# ---------------------------------------------------------------------------

def _git_head_sha(repo_dir: Path) -> str:
    return subprocess.check_output(
        ["git", "-C", str(repo_dir), "rev-parse", "HEAD"],
        text=True,
        encoding="utf-8",
    ).strip()


def _has_forbidden_content(text: str) -> str | None:
    for rule_name, rule_re in FORBIDDEN_CONTENT_PATTERNS:
        if rule_re.search(text):
            return rule_name
    return None


def verify_flipper_clone(irdb_dir: Path) -> tuple[str, set[str]]:
    lic_path = irdb_dir / "LICENSE"
    if not lic_path.is_file():
        raise RuntimeError(f"Missing LICENSE in Flipper-IRDB directory: {irdb_dir}")
    lf_bytes = lic_path.read_bytes().replace(b"\r\n", b"\n")
    lf_sha256 = hashlib.sha256(lf_bytes).hexdigest()
    text = lf_bytes.decode("utf-8")
    if "CC0 1.0 Universal" not in text or lf_sha256 != EXPECTED_FLIPPER_CC0_LF_SHA256:
        raise RuntimeError(f"Unexpected Flipper-IRDB CC0-1.0 LICENSE digest: {lf_sha256}")

    head_sha = _git_head_sha(irdb_dir)
    commit_type = subprocess.check_output(
        ["git", "-C", str(irdb_dir), "cat-file", "-t", CC0_INTRO_COMMIT],
        text=True,
        encoding="utf-8",
    ).strip()
    if commit_type != "commit":
        raise RuntimeError(f"Required CC0 boundary commit {CC0_INTRO_COMMIT} missing in git history")

    diff_out = subprocess.check_output(
        ["git", "-C", str(irdb_dir), "diff", "--name-status", f"{CC0_INTRO_COMMIT}..HEAD"],
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    post_cc0_added_files: set[str] = set()
    for line in diff_out.splitlines():
        parts = line.split("\t")
        if len(parts) >= 2 and parts[0].startswith("A") and parts[-1].lower().endswith(".ir"):
            rel = parts[-1]
            if not any(rel.startswith(pref) for pref in FORBIDDEN_PATH_PREFIXES):
                post_cc0_added_files.add(rel)

    if not post_cc0_added_files:
        raise RuntimeError("No post-2319685 CC0-covered .ir files found in Flipper-IRDB")
    return head_sha, post_cc0_added_files


def verify_lirc_clone(lirc_dir: Path) -> str:
    remotes_dir = lirc_dir / "remotes"
    if not remotes_dir.is_dir():
        raise RuntimeError(f"Missing remotes/ directory in lirc-remotes clone: {lirc_dir}")
    # Check index/readme/tools for any forbidden GPL-2.0-only restrictions
    for meta_name in ("index.md", "remotes-checklist.md"):
        mp = lirc_dir / meta_name
        if mp.is_file():
            hit = _has_forbidden_content(mp.read_text(encoding="utf-8", errors="replace"))
            if hit:
                raise RuntimeError(f"Forbidden license restriction {hit} in lirc-remotes/{meta_name}")
    return _git_head_sha(lirc_dir)


def verify_smartir_clone(smartir_dir: Path) -> str:
    lic_path = smartir_dir / "LICENSE"
    if not lic_path.is_file():
        raise RuntimeError(f"Missing LICENSE in SmartIR directory: {smartir_dir}")
    text = lic_path.read_text(encoding="utf-8", errors="replace")
    if "MIT License" not in text or "Permission is hereby granted, free of charge" not in text:
        raise RuntimeError(f"SmartIR LICENSE is not a valid MIT license: {smartir_dir}")
    if _has_forbidden_content(text):
        raise RuntimeError("Forbidden obligation found in SmartIR LICENSE")
    if not (smartir_dir / "codes").is_dir():
        raise RuntimeError(f"Missing codes/ directory in SmartIR clone: {smartir_dir}")
    return _git_head_sha(smartir_dir)


def verify_girrlib_clone(girr_dir: Path) -> str:
    lic_path = girr_dir / "LICENSE"
    if not lic_path.is_file():
        raise RuntimeError(f"Missing LICENSE in GirrLib directory: {girr_dir}")
    text = lic_path.read_text(encoding="utf-8", errors="replace")
    if "CREATIVE COMMONS" not in text.upper() or "Statement of Purpose" not in text:
        raise RuntimeError(f"GirrLib LICENSE is not valid CC0-1.0: {girr_dir}")
    if _has_forbidden_content(text):
        raise RuntimeError("Forbidden obligation found in GirrLib LICENSE")
    if not (girr_dir / "Girr").is_dir():
        raise RuntimeError(f"Missing Girr/ directory in GirrLib clone: {girr_dir}")
    return _git_head_sha(girr_dir)


def _find_license_file(repo_dir: Path) -> Path | None:
    for name in ("LICENSE", "LICENSE.txt", "LICENSE.md", "COPYING"):
        cand = repo_dir / name
        if cand.is_file():
            return cand
    return None


def verify_flipper_official_clone(repo_dir: Path) -> str:
    """Verify MIT license and safety rules for flipperdevices/IRDB."""
    lic_path = _find_license_file(repo_dir)
    if lic_path is None:
        raise RuntimeError(f"Missing LICENSE in flipperdevices/IRDB directory: {repo_dir}")
    text = lic_path.read_text(encoding="utf-8", errors="replace")
    if "MIT License" not in text or "Permission is hereby granted, free of charge" not in text:
        raise RuntimeError(f"flipperdevices/IRDB LICENSE is not a valid MIT license: {repo_dir}")
    hit = _has_forbidden_content(text)
    if hit:
        raise RuntimeError(f"Forbidden license restriction {hit} in flipperdevices/IRDB LICENSE")
    return _git_head_sha(repo_dir)


def parse_shelly_notice_exclusions(notice_path: Path) -> tuple[list[str], set[str]]:
    """Inspect Apache-2.0 NOTICE file and return (summary_lines, excluded_subsource_tokens)."""
    if not notice_path.is_file():
        return [], set()
    summary: list[str] = []
    excluded: set[str] = set()
    lines = notice_path.read_text(encoding="utf-8", errors="replace").splitlines()
    for raw_line in lines:
        line = raw_line.strip()
        if not line:
            continue
        if len(summary) < 80:
            summary.append(line[:200])
        if _has_forbidden_content(line) or SHELLY_FORBIDDEN_NOTICE_RE.search(line):
            for tok in re.findall(r"[A-Za-z0-9][A-Za-z0-9._/\-]{2,}", line):
                low = tok.lower()
                if low not in {
                    "apache", "license", "version", "notice", "copyright", "under",
                    "based", "from", "with", "source", "sources", "that", "this",
                    "contains", "includes", "licensed", "unknown", "rights", "reserved",
                }:
                    excluded.add(low)
            excluded.add(line.lower())
    return summary, excluded


def verify_shelly_clone(repo_dir: Path) -> tuple[str, list[str], set[str]]:
    """Verify Apache-2.0 license and NOTICE sub-source filters for allterco/shelly-ir-database."""
    lic_path = _find_license_file(repo_dir)
    if lic_path is None:
        raise RuntimeError(f"Missing LICENSE in shelly-ir-database directory: {repo_dir}")
    text = lic_path.read_text(encoding="utf-8", errors="replace")
    if "Apache License" not in text or "Version 2.0" not in text:
        raise RuntimeError(f"shelly-ir-database LICENSE is not Apache-2.0: {repo_dir}")
    hit = _has_forbidden_content(text)
    if hit:
        raise RuntimeError(f"Forbidden license restriction {hit} in shelly-ir-database LICENSE")
    notice_summary, excluded_tokens = parse_shelly_notice_exclusions(repo_dir / "NOTICE")
    return _git_head_sha(repo_dir), notice_summary, excluded_tokens


def verify_irext_clone(repo_dir: Path) -> str:
    """Verify MIT license and safety rules for irext/database (gated behind --enable-irext)."""
    lic_path = _find_license_file(repo_dir)
    if lic_path is None:
        raise RuntimeError(f"Missing LICENSE in irext/database directory: {repo_dir}")
    text = lic_path.read_text(encoding="utf-8", errors="replace")
    if "MIT License" not in text or "Permission is hereby granted, free of charge" not in text:
        raise RuntimeError(f"irext/database LICENSE is not a valid MIT license: {repo_dir}")
    hit = _has_forbidden_content(text)
    if hit:
        raise RuntimeError(f"Forbidden license restriction {hit} in irext/database LICENSE")
    return _git_head_sha(repo_dir)


IREXT_EXTRA_FORBIDDEN_RE = re.compile(
    r"(?i)(?:probonopd|ysard|\bagpl\b|gpl[\s_-]*2\.0[\s_-]*only|mi_remote_database)"
)

IREXT_CATEGORY_TO_RIMOAT: dict[int, int] = {
    2: 1,   # TV
    3: 5,   # STB
    4: 11,  # OTT Box
    5: 10,  # IPTV
    6: 6,   # DVD
    7: 3,   # Fan
    8: 4,   # Projector
    9: 9,   # Amplifier / Stereo
    10: 8,  # Light
    11: 5,  # STB (TW)
    12: 14, # Robot Vacuum
    13: 12, # Air Purifier
    14: 3,  # Dyson (DP/HP/TP refined to 12)
    15: 7,  # Camera
    16: 13, # Water Heater
}

_IREXT_GENERIC_REMOTE_NAME_RE = re.compile(r"(?i)^remote_[a-z0-9]+_\d+$")
_IREXT_REMOTE_PREFIX_RE = re.compile(
    r"(?i)^remote_(?:(?:tv|stb|box|iptv|dvd|fan|pjt|projector|amp|stereo|audio|light|cam|camera|heater|vacuum|air|purifier|dyson|cleaning|robot)_+)?"
)

PLACEHOLDER_CANON_CODES: frozenset[tuple[str, str]] = frozenset({
    ("NEC32", "000000ff"),
    ("NEC32", "00000000"),
    ("NEC32", "ffffffff"),
    ("NEC32", "00ff00ff"),
    ("NEC32", "ff00ff00"),
    ("SAM32", "000000ff"),
    ("SAM32", "00000000"),
    ("SAM32", "ffffffff"),
    ("SIRC12", "00000"),
    ("SIRC15", "00000"),
    ("SIRC20", "00000"),
})


def is_placeholder_zero_waveform(
    freq: int,
    pulses: list[int] | tuple[int, ...],
    canon: tuple[str, str] | None = None,
) -> bool:
    """Return True if a waveform is an IRext zero-code or constant-payload placeholder."""
    cw = canon if canon is not None else decode_canonical_waveform(freq, pulses)
    if cw is not None and cw in PLACEHOLDER_CANON_CODES:
        return True
    fr = extract_first_frame_pulses(pulses)
    if len(fr) < 12:
        return False
    # NEC42(addr=0, cmd=0): 13 zero bits, 13 one bits, 8 zero bits, 8 one bits (e.g. OS_103123)
    if len(fr) == 87 and 7500 <= fr[0] <= 10500 and 3500 <= fr[1] <= 5500:
        if all(350 <= fr[i] <= 850 for i in range(2, 87, 2)):
            spaces = [fr[i] for i in range(3, 86, 2)]
            if (
                all(300 <= sp <= 900 for sp in spaces[:13])
                and all(1200 <= sp <= 2100 for sp in spaces[13:26])
                and all(300 <= sp <= 900 for sp in spaces[26:34])
                and all(1200 <= sp <= 2100 for sp in spaces[34:42])
            ):
                return True
    # 24-bit [0x000, 0xFFF] zero template (12 short spaces + 12 long spaces)
    if len(fr) == 51 and fr[0] >= 2500 and fr[1] >= 2500:
        if all(fr[i] <= 1000 for i in range(2, 51, 2)):
            spaces = [fr[i] for i in range(3, 50, 2)]
            if all(sp <= 1000 for sp in spaces[:12]) and all(sp >= 1200 for sp in spaces[12:24]):
                return True
    # Constant-payload dummy waveform (e.g. M50560/NEC/RC5 all-zero bits: OS_103427, OS_103376, OS_103344)
    body = fr[2:] if fr[0] >= 2000 else fr
    marks_q = [max(1, int(round(body[i] / 200.0))) for i in range(0, len(body), 2) if body[i] < 2500]
    spaces_q = [max(1, int(round(body[i] / 200.0))) for i in range(1, len(body), 2) if body[i] < 2500]
    if len(marks_q) >= 8 and len(spaces_q) >= 8 and len(set(marks_q)) <= 1 and len(set(spaces_q)) <= 1:
        return True
    return False


def _locate_irext_sqlite_db(irext_dir: Path) -> Path:
    db_dir = irext_dir / "db"
    if not db_dir.is_dir():
        raise FileNotFoundError(f"Missing db/ directory in irext clone: {irext_dir}")
    matches = sorted(db_dir.glob("irext_db_*_sqlite3.db"))
    if not matches:
        raise FileNotFoundError(f"No irext_db_*_sqlite3.db found in {db_dir}")
    return matches[-1]


def infer_irext_carrier_hz(protocol: str, pulses: tuple[int, ...]) -> int:
    """Infer physical IR carrier frequency from IRext protocol hint or first-frame timing."""
    p = (protocol or "").strip().lower()
    if any(tok in p for tok in ("rc-5", "rc5", "rc-6", "rc6", "saa3010")):
        return 36_000
    if "56k" in p or "rca" in p:
        return 56_000
    if "31.36k" in p:
        return 31_360
    if any(tok in p for tok in ("panasonic", "lc7464", "kaseikyo")):
        return 37_000
    if any(tok in p for tok in ("sony", "sirc", "pioneer")):
        return 40_000
    fr = extract_first_frame_pulses(pulses)
    if len(fr) in (25, 31, 41) and 2050 <= fr[0] <= 2750 and 350 <= fr[1] <= 850:
        return 40_000
    if len(fr) == 99 and 3200 <= fr[0] <= 3700 and 1550 <= fr[1] <= 1900:
        return 37_000
    if 16 <= len(fr) <= 32 and all(650 <= x <= 2050 for x in fr[:8]):
        return 36_000
    return 38_000


def _clean_irext_ascii_token(raw: str) -> str:
    txt = re.sub(r"[^A-Za-z0-9\-_/. +]+", " ", (raw or "").strip())
    txt = re.sub(r"\s+", " ", txt).strip(" ._-+/")
    return txt


def _build_irext_model_name(
    kind: str,
    rec_id: int,
    raw_remote: str,
    protocol: str,
    *,
    is_dyson: bool = False,
    dyson_model: str = "",
) -> str:
    if is_dyson:
        dm = _clean_irext_ascii_token(dyson_model)
        if len(dm) >= 2 and not HAN_RE.search(dm) and not LEGACY_PLACEHOLDER_MODEL_RE.search(dm):
            return dm[:64]
    clean_proto = _clean_irext_ascii_token(protocol)
    if kind == "decode":
        clean_rem = _clean_irext_ascii_token(raw_remote)
        if (
            len(clean_rem) >= 2
            and not _IREXT_GENERIC_REMOTE_NAME_RE.match(clean_rem)
            and not LEGACY_PLACEHOLDER_MODEL_RE.search(clean_rem)
        ):
            stripped = _IREXT_REMOTE_PREFIX_RE.sub("", clean_rem).replace("_", " ").strip(" ._-+/")
            stripped = re.sub(r"\s+", " ", stripped)
            if len(stripped) >= 2 and not stripped.isdigit():
                if stripped.islower():
                    stripped = " ".join(tok.capitalize() for tok in stripped.split(" "))
                clean_rem = stripped
            elif re.match(r"(?i)^remote_[a-z0-9]+_", clean_rem):
                clean_rem = f"IRext-D{rec_id}"
            name = f"{clean_rem} ({clean_proto})" if clean_proto and clean_proto.lower() not in clean_rem.lower() else clean_rem
            return name[:64]
        return (f"IRext-D{rec_id} ({clean_proto})" if clean_proto else f"IRext-D{rec_id}")[:64]
    return (f"IRext-C{rec_id} ({clean_proto})" if clean_proto else f"IRext-C{rec_id}")[:64]


def _parse_irext_pulse_csv(raw_csv: str | None) -> list[int] | None:
    if not raw_csv or not raw_csv.strip():
        return None
    out: list[int] = []
    for tok in raw_csv.split(","):
        t = tok.strip()
        if not t:
            continue
        try:
            v = abs(int(t))
        except ValueError:
            return None
        if v > 0:
            out.append(v)
    return out if out else None


@dataclass
class IrextCandidate:
    source_kind: str  # "decode" | "collect"
    source_priority: int
    rel_path: str
    update_year: str
    category_id: int
    brand_desc: BrandDescriptor
    model_name: str
    buttons: list[ParsedButtonWaveform]
    canon_sig: frozenset[tuple[str, tuple[str, str]]]
    core_wf_map: dict[int, frozenset[tuple[str, str]]]
    std_wf_map: dict[int, frozenset[tuple[str, str]]]


def load_irext_candidates(
    irext_dir: Path,
    aligner: BrandAligner,
    stats_rejection: Counter[str],
    stats_scanned: Counter[str],
    protocol_counter: Counter[str],
) -> tuple[str, list[IrextCandidate], dict]:
    """Read irext/database SQLite read-only, audit safety, and return clean active candidates."""
    db_path = _locate_irext_sqlite_db(irext_dir)
    audit_hits = 0
    with contextlib.closing(sqlite3.connect(db_path.as_uri() + "?mode=ro", uri=True)) as iconn:
        for tbl, cols in (
            ("brand", ("name", "name_en", "contributor")),
            ("remote_index", ("brand_name", "remote", "remote_map", "contributor", "protocol")),
            ("collect_remote", ("name", "brand_name", "remote", "remote_map", "contributor", "protocol")),
            ("ir_protocol", ("name", "analyzed_name", "contributor")),
        ):
            for row in iconn.execute(f"SELECT {', '.join(cols)} FROM {tbl}"):
                probe = " ".join(str(x or "") for x in row)
                if IREXT_EXTRA_FORBIDDEN_RE.search(probe) or _has_forbidden_content(probe):
                    audit_hits += 1
        if audit_hits > 0:
            raise RuntimeError(f"Forbidden license/source marker detected in irext DB: {audit_hits} rows")

        brand_rows: dict[int, tuple[str, str, str]] = {}
        for bid, bcn, ben, btw in iconn.execute("SELECT id, name, name_en, name_tw FROM brand"):
            brand_rows[int(bid)] = (str(bcn or "").strip(), str(ben or "").strip(), str(btw or "").strip())

        def build_buttons_from_rows(
            key_rows: list[tuple[str, str, str]],
            fallback_proto: str,
            src_prefix: str,
        ) -> tuple[list[ParsedButtonWaveform], int]:
            acc = ButtonAccumulator()
            distinct_wfs: set[tuple[str, str]] = set()
            wf_counts: Counter[tuple[str, str]] = Counter()
            for kname, kvalue, kproto in key_rows:
                kl = (kname or "").strip()
                if not kl or kl.lower() == "null":
                    stats_rejection[f"{src_prefix}:null_or_empty_key"] += 1
                    continue
                raw_pulses = _parse_irext_pulse_csv(kvalue)
                if raw_pulses is None or len(raw_pulses) < MIN_PULSES:
                    stats_rejection[f"{src_prefix}:invalid_or_short_pulses"] += 1
                    continue
                freq = infer_irext_carrier_hz(kproto or fallback_proto, tuple(raw_pulses))
                try:
                    cleaned = _validate_and_clean_pulses(freq, raw_pulses)
                except ValueError:
                    stats_rejection[f"{src_prefix}:pulse_validation_failed"] += 1
                    continue
                cw = decode_canonical_waveform(cleaned[0], cleaned[1])
                if is_placeholder_zero_waveform(cleaned[0], cleaned[1], cw):
                    stats_rejection[f"{src_prefix}:placeholder_zero_code"] += 1
                    continue
                proto_tag = "IREXT_DECODE" if src_prefix == "irext_decode" else "IREXT_COLLECT"
                if acc.add(kl, cleaned, None, proto_tag, drop_duplicate_bkey=True):
                    protocol_counter[proto_tag] += 1
                    if cw is not None:
                        distinct_wfs.add(cw)
                        wf_counts[cw] += 1
            return acc.buttons, len(distinct_wfs), (max(wf_counts.values()) if wf_counts else 0)

        def to_candidate(
            kind: str,
            prio: int,
            rec_id: int,
            update_time: str,
            irext_cid: int,
            brand_id: int | None,
            fallback_brand_name: str,
            raw_remote: str,
            proto: str,
            key_rows: list[tuple[str, str, str]],
        ) -> IrextCandidate | None:
            src_prefix = "irext_decode" if kind == "decode" else "irext_collect"
            if irext_cid == 1:
                stats_rejection[f"{src_prefix}:skipped_ac_category"] += 1
                return None
            rimoat_cid = IREXT_CATEGORY_TO_RIMOAT.get(irext_cid)
            if rimoat_cid is None:
                stats_rejection[f"{src_prefix}:unmapped_category"] += 1
                return None

            is_dyson = irext_cid == 14
            dyson_model = fallback_brand_name if is_dyson else ""
            if is_dyson:
                brand_desc = aligner.identify_multilingual("戴森", "Dyson", "戴森", dyson_model)
                if re.match(r"(?i)^(?:DP|HP|TP)", dyson_model.strip()):
                    rimoat_cid = 12  # Air Purifier
                else:
                    rimoat_cid = 3   # Fan
            else:
                bcn, ben, btw = brand_rows.get(brand_id, ("", "", "")) if brand_id is not None else ("", "", "")
                if not bcn and fallback_brand_name:
                    if HAN_RE.search(fallback_brand_name):
                        bcn = fallback_brand_name
                    else:
                        ben = ben or fallback_brand_name
                if not (bcn or ben or btw):
                    stats_rejection[f"{src_prefix}:null_or_missing_brand"] += 1
                    return None
                brand_desc = aligner.identify_multilingual(bcn, ben, btw, raw_remote)

            if brand_desc is None:
                stats_rejection[f"{src_prefix}:unaligned_or_generic_brand"] += 1
                return None

            model_name = _build_irext_model_name(
                kind, rec_id, raw_remote, proto, is_dyson=is_dyson, dyson_model=dyson_model
            )
            if HAN_RE.search(model_name) or "\u00b7" in model_name or LEGACY_PLACEHOLDER_MODEL_RE.search(model_name):
                stats_rejection[f"{src_prefix}:invalid_model_name"] += 1
                return None

            buttons, distinct_wf_cnt, max_same_wf = build_buttons_from_rows(key_rows, proto, src_prefix)
            if distinct_wf_cnt < 2:
                stats_rejection[f"{src_prefix}:single_waveform_repeated"] += 1
                return None
            if max_same_wf >= 3 or (buttons and distinct_wf_cnt * 10 < len(buttons) * 7):
                stats_rejection[f"{src_prefix}:excessive_duplicate_waveforms"] += 1
                return None
            lq_reason = is_low_quality_open_remote(
                rimoat_cid,
                brand_desc.name_en,
                model_name,
                [(b.key_type, b.key_name) for b in buttons],
            )
            if lq_reason is not None:
                stats_rejection[f"{src_prefix}:{lq_reason}"] += 1
                return None

            entries: list[_BackfillKeyEntry] = []
            canon_items: set[tuple[str, tuple[str, str]]] = set()
            kt_to_sem = _canonical_kt_semantic_map()
            for b in buttons:
                cw = decode_canonical_waveform(b.primary_freq, b.primary_pulses)
                if cw is not None:
                    canon_items.add((b.semantic_id, cw))
                entries.append(
                    _BackfillKeyEntry(
                        key_type=b.key_type,
                        key_name=b.key_name,
                        semantic_id=kt_to_sem.get(b.key_type) or b.semantic_id,
                        primary_freq=b.primary_freq,
                        primary_pulses=b.primary_pulses,
                        primary_sid=None,
                        primary_canon=cw,
                    )
                )
            core_map, std_map = _build_candidate_wf_maps(entries)
            year = (update_time or "")[:4] if update_time else "unknown"
            return IrextCandidate(
                source_kind=kind,
                source_priority=prio,
                rel_path=f"irext:{kind}:{rec_id}",
                update_year=year,
                category_id=rimoat_cid,
                brand_desc=brand_desc,
                model_name=model_name,
                buttons=buttons,
                canon_sig=frozenset(canon_items),
                core_wf_map=core_map,
                std_wf_map=std_map,
            )

        candidates: list[IrextCandidate] = []
        scanned_decode = 0
        scanned_collect = 0
        year_counts: Counter[str] = Counter()

        # 1. decode_remote joined with remote_index (status >= 1)
        dec_by_ri: dict[int, list[tuple[str, str, str]]] = defaultdict(list)
        for ri_id, kname, kvalue in iconn.execute(
            """
            SELECT dr.remote_index_id, dr.key_name, dr.key_value
            FROM decode_remote dr
            JOIN remote_index ri ON ri.id = dr.remote_index_id
            WHERE ri.status >= 1 AND ri.category_id != 1
            ORDER BY dr.remote_index_id, dr.key_number, dr.id
            """
        ):
            dec_by_ri[int(ri_id)].append((str(kname or ""), str(kvalue or ""), ""))

        for ri_id, irext_cid, brand_id, bname, rname, proto, status, utime in iconn.execute(
            """
            SELECT id, category_id, brand_id, brand_name, remote, protocol, status, update_time
            FROM remote_index
            ORDER BY id
            """
        ):
            ri_id = int(ri_id)
            if int(status or 0) < 1:
                stats_rejection["irext_decode:inactive_status"] += 1
                continue
            krows = dec_by_ri.get(ri_id)
            if not krows:
                if int(irext_cid or 0) == 1:
                    stats_rejection["irext_decode:skipped_ac_category"] += 1
                continue
            scanned_decode += 1
            stats_scanned["irext_decode"] += 1
            cand = to_candidate(
                "decode",
                7,
                ri_id,
                str(utime or ""),
                int(irext_cid or 0),
                int(brand_id) if brand_id is not None else None,
                str(bname or "").strip(),
                str(rname or "").strip(),
                str(proto or "").strip(),
                krows,
            )
            if cand is not None:
                candidates.append(cand)
                year_counts[f"decode:{cand.update_year}"] += 1

        # 2. collect_key joined with collect_remote (cr.status >= 1 AND ck.status >= 1)
        ck_by_cr: dict[int, list[tuple[str, str, str]]] = defaultdict(list)
        for cr_id, kname, kvalue, kproto in iconn.execute(
            """
            SELECT ck.collect_remote_id, ck.key_name, ck.key_value, ck.protocol
            FROM collect_key ck
            JOIN collect_remote cr ON cr.id = ck.collect_remote_id
            WHERE cr.status >= 1 AND ck.status >= 1 AND cr.category_id != 1
            ORDER BY ck.collect_remote_id, ck.key_id, ck.id
            """
        ):
            ck_by_cr[int(cr_id)].append((str(kname or ""), str(kvalue or ""), str(kproto or "")))

        for cr_id, irext_cid, brand_id, bname, cname, proto, status, utime in iconn.execute(
            """
            SELECT id, category_id, brand_id, brand_name, name, protocol, status, update_time
            FROM collect_remote
            ORDER BY id
            """
        ):
            cr_id = int(cr_id)
            if int(status or 0) < 1:
                stats_rejection["irext_collect:inactive_status"] += 1
                continue
            krows = ck_by_cr.get(cr_id)
            if not krows:
                if int(irext_cid or 0) == 1:
                    stats_rejection["irext_collect:skipped_ac_category"] += 1
                continue
            scanned_collect += 1
            stats_scanned["irext_collect"] += 1
            cand = to_candidate(
                "collect",
                8,
                cr_id,
                str(utime or ""),
                int(irext_cid or 0),
                int(brand_id) if brand_id is not None else None,
                str(bname or "").strip(),
                str(cname or "").strip(),
                str(proto or "").strip(),
                krows,
            )
            if cand is not None:
                candidates.append(cand)
                year_counts[f"collect:{cand.update_year}"] += 1

    meta = {
        "sqlite_db": db_path.name,
        "forbidden_audit_hits": audit_hits,
        "scanned_decode_remotes": scanned_decode,
        "scanned_collect_remotes": scanned_collect,
        "valid_candidates": len(candidates),
        "valid_by_year": dict(sorted(year_counts.items())),
    }
    return str(db_path.name), candidates, meta


def _is_covered_by_existing_remote(
    cand_core: dict[int, frozenset[tuple[str, str]]],
    cand_std: dict[int, frozenset[tuple[str, str]]],
    existing_list: list[tuple[dict[int, frozenset[tuple[str, str]]], dict[int, frozenset[tuple[str, str]]]]],
) -> bool:
    """Return True if an existing remote matches >=2 core keys with 0 conflicts and covers >=80% with 0 new std keys."""
    if not cand_std or len(cand_core) < 2:
        return False
    cand_std_keys = set(cand_std)
    for e_core, e_std in existing_list:
        status, shared_cnt, _protos = _match_candidate_against_target(e_core, e_std, cand_core, cand_std)
        if status != "match" or shared_cnt < 2:
            continue
        new_keys = cand_std_keys - set(e_std)
        if not new_keys and shared_cnt * 5 >= len(cand_core) * 4:
            return True
    return False


def append_incremental_irext_remotes(
    conn: sqlite3.Connection,
    aligner: BrandAligner,
    irext_candidates: list[IrextCandidate],
    stats_rejection: Counter[str],
    *,
    signal_lookup: dict[tuple[int, str], str] | None = None,
) -> dict:
    """Append strictly non-redundant incremental IRext remotes as R_spec_{code}_{bidx}_open_{seq}."""
    kt_to_sem = _canonical_kt_semantic_map()
    cat_key_by_label: dict[str, str] = {v[1]: f"BK:{k}" for k, v in BUTTON_KEY_TO_CATALOG.items()}
    categories_map: dict[int, tuple[str, str, str]] = {
        int(r[0]): (str(r[1]), str(r[2]), str(r[3]))
        for r in conn.execute("SELECT id, name_cn, name_en, code FROM categories ORDER BY id")
    }

    local_sig_lookup: dict[tuple[int, str], str] = signal_lookup if signal_lookup is not None else {}
    sig_canon: dict[str, tuple[str, str] | None] = {}
    next_os_seq = 1
    for sid, freq, blob in conn.execute("SELECT signal_id, frequency, pulses FROM signals"):
        if sid.startswith("OS_"):
            tail = sid[3:]
            if tail.isdigit():
                next_os_seq = max(next_os_seq, int(tail) + 1)
        csv_text = zlib.decompress(blob).decode("utf-8")
        pulses = tuple(abs(int(tok.strip())) for tok in csv_text.split(",") if tok.strip() and int(tok.strip()) != 0)
        local_sig_lookup.setdefault((int(freq), ",".join(map(str, pulses))), sid)
        sig_canon[sid] = decode_canonical_waveform(int(freq), pulses)

    existing_canon_sigs: dict[tuple[int, int], set[frozenset[tuple[str, tuple[str, str]]]]] = defaultdict(set)
    existing_maps: dict[tuple[int, int], list[tuple[dict[int, frozenset[tuple[str, str]]], dict[int, frozenset[tuple[str, str]]]]]] = defaultdict(list)
    existing_wf_pools: dict[tuple[int, int], list[frozenset[tuple[str, str]]]] = defaultdict(list)
    max_open_seq: Counter[tuple[int, int]] = Counter()
    max_model_id: Counter[tuple[int, int]] = Counter()

    for rid, cid, bidx, mid, blob in conn.execute(
        """
        SELECT r.remote_id, r.category_id, r.brand_idx, r.model_id, k.data
        FROM remotes r
        JOIN key_sets k ON k.remote_id = r.remote_id AND k.legacy = 0
        """
    ):
        cid = int(cid)
        bidx = int(bidx)
        max_model_id[(cid, bidx)] = max(max_model_id[(cid, bidx)], int(mid or 0))
        if rid.startswith("R_spec_") and "_open_" in rid:
            tail = rid.rsplit("_", 1)[-1]
            if tail.isdigit():
                max_open_seq[(cid, bidx)] = max(max_open_seq[(cid, bidx)], int(tail))
        if cid == 2:
            continue
        rows = json.loads(zlib.decompress(blob).decode("utf-8"))
        citems: set[tuple[str, tuple[str, str]]] = set()
        wf_only: set[tuple[str, str]] = set()
        core_acc: dict[int, set[tuple[str, str]]] = defaultdict(set)
        std_acc: dict[int, set[tuple[str, str]]] = defaultdict(set)
        for row in rows:
            if len(row) < 3 or not row[2]:
                continue
            kt = int(row[0])
            kname = str(row[1] or "")
            psid = str(row[2])
            cw = sig_canon.get(psid)
            if cw is None:
                continue
            sem = kt_to_sem.get(kt) or cat_key_by_label.get(kname) or f"CUSTOM:{kname.lower()}"
            citems.add((sem, cw))
            wf_only.add(cw)
            if _is_standard_key(kt):
                std_acc[kt].add(cw)
                if _is_core_match_key(kt):
                    core_acc[kt].add(cw)
        if citems:
            existing_canon_sigs[(cid, bidx)].add(frozenset(citems))
        if wf_only:
            existing_wf_pools[(cid, bidx)].append(frozenset(wf_only))
        if core_acc:
            existing_maps[(cid, bidx)].append(
                ({k: frozenset(v) for k, v in core_acc.items()}, {k: frozenset(v) for k, v in std_acc.items()})
            )

    new_signals: list[tuple[str, int, bytes]] = []
    new_remotes: list[tuple[str, int, str, int, str, str, int, str, int]] = []
    new_key_sets: list[tuple[str, int, bytes]] = []
    reused_signal_refs = 0
    used_new_brand_ids: set[int] = set()
    inserted_by_cat: Counter[int] = Counter()
    inserted_by_kind: Counter[str] = Counter()
    inserted_keys_by_cat: Counter[int] = Counter()
    decode_2016_before = 0
    decode_2016_after = 0
    decode_2016_dropped_overlap = 0
    custom_labels: Counter[str] = Counter()
    han_labels: Counter[str] = Counter()
    samples: list[dict] = []

    def get_or_alloc_sig(freq: int, pulses: tuple[int, ...]) -> str:
        nonlocal next_os_seq, reused_signal_refs
        csv_str = ",".join(map(str, pulses))
        key = (freq, csv_str)
        hit = local_sig_lookup.get(key)
        if hit is not None:
            reused_signal_refs += 1
            return hit
        sid = f"OS_{next_os_seq}"
        next_os_seq += 1
        local_sig_lookup[key] = sid
        new_signals.append((sid, freq, zlib.compress(csv_str.encode("utf-8"), level=9)))
        return sid

    ordered = sorted(
        irext_candidates,
        key=lambda c: (c.source_priority, c.category_id, c.brand_desc.name_en.lower(), -len(c.buttons), c.rel_path),
    )

    for cand in ordered:
        is_dec_2016 = cand.source_kind == "decode" and cand.update_year == "2016"
        if is_dec_2016:
            decode_2016_before += 1
        cand_wfs = frozenset(cw for _sem, cw in cand.canon_sig)
        probe_bidx = (
            cand.brand_desc.existing_idx
            if cand.brand_desc.existing_idx is not None
            else aligner.norm_new_to_idx.get(cand.brand_desc.norm_key)
        )
        if probe_bidx is not None:
            cb_probe = (cand.category_id, probe_bidx)
            if cand.canon_sig and cand.canon_sig in existing_canon_sigs[cb_probe]:
                stats_rejection[f"irext_{cand.source_kind}:deduped_exact_canonical"] += 1
                continue
            if _is_covered_by_existing_remote(cand.core_wf_map, cand.std_wf_map, existing_maps[cb_probe]):
                stats_rejection[f"irext_{cand.source_kind}:deduped_covered_by_existing"] += 1
                continue
            if is_dec_2016 and cand_wfs:
                overlapped = any(
                    cand_wfs.issubset(ewfs) or len(cand_wfs & ewfs) * 2 >= len(cand_wfs)
                    for ewfs in existing_wf_pools[cb_probe]
                )
                if overlapped:
                    decode_2016_dropped_overlap += 1
                    stats_rejection["irext_decode:deduped_2016_overlap_ge_50"] += 1
                    continue

        bidx, is_reused = aligner.materialize(cand.brand_desc, cand.category_id)
        cb = (cand.category_id, bidx)
        if is_dec_2016:
            decode_2016_after += 1

        if not is_reused:
            used_new_brand_ids.add(bidx)
        existing_canon_sigs[cb].add(cand.canon_sig)
        if cand_wfs:
            existing_wf_pools[cb].append(cand_wfs)
        existing_maps[cb].append((cand.core_wf_map, cand.std_wf_map))

        max_open_seq[cb] += 1
        oseq = max_open_seq[cb]
        max_model_id[cb] += 1
        mid = max_model_id[cb]
        cat_cn, _cat_en, cat_code = categories_map[cand.category_id]
        remote_id = f"R_spec_{cat_code}_{bidx}_open_{oseq}"

        key_rows: list[list[object]] = []
        for slot_idx, btn in enumerate(cand.buttons):
            psid = get_or_alloc_sig(btn.primary_freq, btn.primary_pulses)
            key_rows.append([btn.key_type, btn.key_name, psid, f"0_{slot_idx}", None])
            if btn.key_type == 2003:
                custom_labels[btn.key_name] += 1
            if HAN_RE.search(btn.key_name):
                han_labels[btn.key_name] += 1

        packed = zlib.compress(
            json.dumps(key_rows, ensure_ascii=False, separators=(",", ":")).encode("utf-8"),
            level=9,
        )
        new_remotes.append(
            (
                remote_id,
                cand.category_id,
                cat_cn,
                bidx,
                cand.brand_desc.name_cn,
                cand.brand_desc.name_en,
                mid,
                cand.model_name,
                len(key_rows),
            )
        )
        new_key_sets.append((remote_id, 0, packed))
        inserted_by_cat[cand.category_id] += 1
        inserted_by_kind[cand.source_kind] += 1
        inserted_keys_by_cat[cand.category_id] += len(key_rows)
        if len(samples) < 10:
            samples.append({
                "remote_id": remote_id,
                "source": f"irext:{cand.source_kind}",
                "category_id": cand.category_id,
                "brand_idx": bidx,
                "brand_en": cand.brand_desc.name_en,
                "model_name": cand.model_name,
                "key_count": len(key_rows),
                "sample_labels": [str(r[1]) for r in key_rows[:10]],
            })

    # Revert mask updates for brands that were only touched by rejected/deduped candidates.
    active_brand_ids = {r[3] for r in new_remotes}
    active_new_brands = [(bidx, *aligner.new_brands[bidx]) for bidx in sorted(used_new_brand_ids & active_brand_ids)]
    active_mask_updates = [
        (mask, bidx)
        for bidx, mask in sorted(aligner.mask_updates.items())
        if bidx in active_brand_ids
    ]

    with conn:
        if active_new_brands:
            conn.executemany(
                "INSERT INTO brands(brand_idx, global_id, name_cn, name_en, name_tw, pinyin, supported_types_mask) VALUES (?, ?, ?, ?, ?, ?, ?)",
                active_new_brands,
            )
        if active_mask_updates:
            conn.executemany(
                "UPDATE brands SET supported_types_mask = ? WHERE brand_idx = ?",
                active_mask_updates,
            )
        if new_signals:
            conn.executemany(
                "INSERT INTO signals(signal_id, frequency, pulses) VALUES (?, ?, ?)",
                new_signals,
            )
        if new_remotes:
            conn.executemany(
                "INSERT INTO remotes(remote_id, category_id, category_name, brand_idx, brand_cn, brand_en, model_id, model_name, key_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                new_remotes,
            )
            conn.executemany(
                "INSERT INTO key_sets(remote_id, legacy, data) VALUES (?, ?, ?)",
                new_key_sets,
            )

    return {
        "new_remotes_total": len(new_remotes),
        "new_keys_total": sum(inserted_keys_by_cat.values()),
        "new_by_source_kind": dict(inserted_by_kind),
        "new_by_category_id": {str(k): inserted_by_cat[k] for k in sorted(inserted_by_cat)},
        "new_keys_by_category_id": {str(k): inserted_keys_by_cat[k] for k in sorted(inserted_keys_by_cat)},
        "new_brands_allocated": len(active_new_brands),
        "decode_2016_before": decode_2016_before,
        "decode_2016_after": decode_2016_after,
        "decode_2016_dropped_overlap_ge_50": decode_2016_dropped_overlap,
        "signals_reused_refs": reused_signal_refs,
        "signals_inserted_new": len(new_signals),
        "unmapped_custom_labels_top": dict(custom_labels.most_common(25)),
        "han_labels_in_new_remotes": dict(han_labels.most_common(25)),
        "samples": samples,
    }


# ---------------------------------------------------------------------------
# Quality Gate & Canonical Waveform Alignment (for strict two-phase backfill)
# ---------------------------------------------------------------------------

def is_low_quality_open_remote(
    category_id: int,
    brand_en: str,
    model_name: str,
    buttons: list[tuple[int, str]],
) -> str | None:
    """Return rejection reason if an open-catalog remote fails quality thresholds, else None."""
    if len(buttons) < MIN_BUTTONS_PER_REMOTE:
        return "fewer_than_3_buttons"
    if category_id not in STRONG_INTERACTIVE_CATEGORIES:
        return None
    meta_probe = f"{brand_en or ''} {model_name or ''}"
    if OPEN_JUNK_META_RE.search(meta_probe):
        return "junk_non_remote_meta"
    junk_key_cnt = sum(1 for _kt, lbl in buttons if OPEN_JUNK_KEY_RE.search(lbl or ""))
    if junk_key_cnt > 0 and junk_key_cnt * 2 >= len(buttons):
        return "junk_non_remote_keys"
    if not any(kt in CORE_INTERACTIVE_KEY_TYPES for kt, _lbl in buttons):
        if not any(CORE_LABEL_FALLBACK_RE.search(lbl or "") for _kt, lbl in buttons):
            return "missing_core_interactive_keys"
    return None


def extract_first_frame_pulses(pulses: list[int] | tuple[int, ...]) -> tuple[int, ...]:
    """Take abs() of pulse widths and truncate at the first inter-frame space >= 12000 us."""
    frame: list[int] = []
    for raw in pulses:
        p = abs(int(raw))
        if p == 0:
            continue
        if len(frame) % 2 == 1 and p >= 12_000:
            break
        frame.append(p)
    if len(frame) >= 2 and len(frame) % 2 == 0:
        frame.pop()
    return tuple(frame)


def decode_canonical_waveform(
    freq: int,
    pulses: list[int] | tuple[int, ...],
) -> tuple[str, str] | None:
    """Decode first frame into NEC32 / SAM32 / SIRC12/15/20, falling back to 200 us quantization."""
    fr = extract_first_frame_pulses(pulses)
    if len(fr) < MIN_PULSES:
        return None
    if len(fr) == 67:
        hm, hs = fr[0], fr[1]
        if 7500 <= hm <= 10500 and 3500 <= hs <= 5500 and all(350 <= fr[i] <= 850 for i in range(2, 67, 2)):
            bits: list[int] = []
            ok = True
            for i in range(3, 66, 2):
                sp = fr[i]
                if 300 <= sp <= 900:
                    bits.append(0)
                elif 1200 <= sp <= 2100:
                    bits.append(1)
                else:
                    ok = False
                    break
            if ok:
                bs = [sum(bits[bi * 8 + j] << j for j in range(8)) for bi in range(4)]
                return ("NEC32", f"{bs[0]:02x}{bs[1]:02x}{bs[2]:02x}{bs[3]:02x}")
        if 3800 <= hm <= 5200 and 3800 <= hs <= 5200 and all(350 <= fr[i] <= 850 for i in range(2, 67, 2)):
            bits = []
            ok = True
            for i in range(3, 66, 2):
                sp = fr[i]
                if 300 <= sp <= 900:
                    bits.append(0)
                elif 1200 <= sp <= 2100:
                    bits.append(1)
                else:
                    ok = False
                    break
            if ok:
                bs = [sum(bits[bi * 8 + j] << j for j in range(8)) for bi in range(4)]
                return ("SAM32", f"{bs[0]:02x}{bs[1]:02x}{bs[2]:02x}{bs[3]:02x}")
    if len(fr) in (25, 31, 41) and 2000 <= fr[0] <= 2800 and 350 <= fr[1] <= 850:
        if all(350 <= fr[i] <= 850 for i in range(3, len(fr), 2)):
            val = 0
            ok = True
            for idx, i in enumerate(range(2, len(fr), 2)):
                mk = fr[i]
                if 350 <= mk <= 850:
                    pass
                elif 950 <= mk <= 1500:
                    val |= 1 << idx
                else:
                    ok = False
                    break
            if ok:
                return (f"SIRC{(len(fr) - 1) // 2}", f"{val:05x}")
    quantized = tuple(max(1, int(round(p / 200.0))) for p in fr)
    freq_bucket = int(round(freq / 2000.0)) * 2
    return ("Q200", f"{freq_bucket}:{len(quantized)}:" + ",".join(map(str, quantized)))


def _is_core_match_key(kt: int) -> bool:
    return kt >= 0 and kt != 2003


def _is_standard_key(kt: int) -> bool:
    return _is_core_match_key(kt) or kt in STANDARD_COLOR_MEMORY_KEY_TYPES


def _canonical_kt_semantic_map() -> dict[int, str]:
    mapping: dict[int, str] = {}
    for bkey, (kt, _lbl) in BUTTON_KEY_TO_CATALOG.items():
        if _is_standard_key(kt) and kt not in mapping:
            mapping[kt] = f"BK:{bkey}"
    return mapping


def _legacy1_digest(conn: sqlite3.Connection) -> tuple[int, str]:
    h = hashlib.sha256()
    cnt = 0
    for rid, data in conn.execute("SELECT remote_id, data FROM key_sets WHERE legacy = 1 ORDER BY remote_id"):
        cnt += 1
        h.update(rid.encode("utf-8"))
        h.update(b"\0")
        h.update(data)
        h.update(b"\n")
    return cnt, h.hexdigest()


@dataclass
class _BackfillKeyEntry:
    key_type: int
    key_name: str
    semantic_id: str
    primary_freq: int
    primary_pulses: tuple[int, ...]
    primary_sid: str | None
    primary_canon: tuple[str, str] | None
    alt_freq: int | None = None
    alt_pulses: tuple[int, ...] | None = None
    alt_sid: str | None = None
    alt_canon: tuple[str, str] | None = None

    @property
    def canon_set(self) -> frozenset[tuple[str, str]]:
        out: set[tuple[str, str]] = set()
        if self.primary_canon is not None:
            out.add(self.primary_canon)
        if self.alt_canon is not None:
            out.add(self.alt_canon)
        return frozenset(out)


@dataclass
class _BackfillCandidate:
    cand_id: str
    source_name: str
    source_priority: int
    category_id: int
    brand_idx: int
    keys: list[_BackfillKeyEntry]
    core_wf_map: dict[int, frozenset[tuple[str, str]]]
    std_wf_map: dict[int, frozenset[tuple[str, str]]]


def _build_candidate_wf_maps(
    keys: list[_BackfillKeyEntry],
) -> tuple[dict[int, frozenset[tuple[str, str]]], dict[int, frozenset[tuple[str, str]]]]:
    core_acc: dict[int, set[tuple[str, str]]] = defaultdict(set)
    std_acc: dict[int, set[tuple[str, str]]] = defaultdict(set)
    for item in keys:
        if is_placeholder_zero_waveform(item.primary_freq, item.primary_pulses, item.primary_canon):
            continue
        cs = item.canon_set
        if not cs:
            continue
        if _is_standard_key(item.key_type):
            std_acc[item.key_type].update(cs)
            if _is_core_match_key(item.key_type):
                core_acc[item.key_type].update(cs)
    return (
        {k: frozenset(v) for k, v in core_acc.items()},
        {k: frozenset(v) for k, v in std_acc.items()},
    )


def _match_candidate_against_target(
    base_core: dict[int, frozenset[tuple[str, str]]],
    base_std: dict[int, frozenset[tuple[str, str]]],
    cand_core: dict[int, frozenset[tuple[str, str]]],
    cand_std: dict[int, frozenset[tuple[str, str]]],
) -> tuple[str, int, set[str]]:
    """Return ('match'|'conflict'|'insufficient', shared_core_count, matched_protocols)."""
    shared_core = set(base_core) & set(cand_core)
    if len(shared_core) < 2:
        return "insufficient", 0, set()
    # Any conflict on ANY shared standard key immediately disqualifies this candidate.
    for kt in set(base_std) & set(cand_std):
        overlap = base_std[kt] & cand_std[kt]
        if not overlap:
            return "conflict", len(shared_core), set()
    protos: set[str] = set()
    for kt in shared_core:
        overlap = base_core[kt] & cand_core[kt]
        if not overlap:
            return "conflict", len(shared_core), set()
        for ptag, _payload in overlap:
            protos.add(ptag)
    return "match", len(shared_core), protos


def _compute_baseline_duplicate_report(
    base_records: list[tuple[str, int, int, str, str, list[list[object]], dict[int, frozenset[tuple[str, str]]]]],
    sig_canon: dict[str, tuple[str, str] | None],
) -> dict:
    groups: dict[tuple[int, frozenset[tuple[int, tuple[str, str]]]], list[tuple[str, int, str, str, int]]] = defaultdict(list)
    for rid, cid, bidx, ben, mname, rows, _core in base_records:
        items: set[tuple[int, tuple[str, str]]] = set()
        for r in rows:
            if len(r) < 3 or not r[2]:
                continue
            cw = sig_canon.get(str(r[2]))
            if cw is not None:
                items.add((int(r[0]), cw))
        if items:
            groups[(cid, frozenset(items))].append((rid, bidx, ben, mname, len(rows)))

    dup_groups = [(k, v) for k, v in groups.items() if len(v) >= 2]
    dup_groups.sort(key=lambda kv: (-len(kv[1]), kv[0][0], kv[1][0][0]))
    return {
        "duplicate_group_count": len(dup_groups),
        "remotes_in_duplicate_groups": sum(len(v) for _k, v in dup_groups),
        "top_groups": [
            {
                "category_id": cid,
                "count": len(members),
                "key_count": members[0][4],
                "samples": [
                    {"remote_id": m[0], "brand_idx": m[1], "brand_en": m[2], "model_name": m[3]}
                    for m in members[:5]
                ],
            }
            for (cid, _sig), members in dup_groups[:20]
        ],
    }


def backfill_existing_remotes(
    conn: sqlite3.Connection,
    extra_candidates: list[tuple[str, int, int, int, str, list[ParsedButtonWaveform]]] | None = None,
    *,
    dry_run: bool = False,
    signal_lookup: dict[tuple[int, str], str] | None = None,
) -> dict:
    """Strictly two-phase, same-protocol, append-only backfill for baseline R_* remotes.

    Each tuple in extra_candidates is (source_name, source_priority, category_id, brand_idx, cand_id, buttons).
    Preserves every baseline remote_id, every existing row/sourceSlot, and every key_sets(legacy=1) row.
    """
    legacy1_before_cnt, legacy1_before_sha = _legacy1_digest(conn)
    baseline_count_before = conn.execute(
        "SELECT COUNT(*) FROM remotes WHERE remote_id NOT LIKE 'R_spec_%_open_%'"
    ).fetchone()[0]

    kt_to_sem = _canonical_kt_semantic_map()
    cat_key_by_label: dict[str, str] = {v[1]: f"BK:{k}" for k, v in BUTTON_KEY_TO_CATALOG.items()}

    # Index all existing signals using abs() pulses for exact reuse and canonical waveform decoding.
    local_sig_lookup: dict[tuple[int, str], str] = signal_lookup if signal_lookup is not None else {}
    sig_decoded: dict[str, tuple[int, tuple[int, ...]]] = {}
    sig_canon: dict[str, tuple[str, str] | None] = {}
    next_os_seq = 1
    for sid, freq, blob in conn.execute("SELECT signal_id, frequency, pulses FROM signals"):
        if sid.startswith("OS_"):
            tail = sid[3:]
            if tail.isdigit():
                next_os_seq = max(next_os_seq, int(tail) + 1)
        csv_text = zlib.decompress(blob).decode("utf-8")
        pulses = tuple(abs(int(tok.strip())) for tok in csv_text.split(",") if tok.strip() and int(tok.strip()) != 0)
        norm_csv = ",".join(map(str, pulses))
        local_sig_lookup.setdefault((int(freq), norm_csv), sid)
        sig_decoded[sid] = (int(freq), pulses)
        sig_canon[sid] = decode_canonical_waveform(int(freq), pulses)

    # Load baseline remotes (excluding AC category 2 dynamic protocol remotes) and in-DB open remotes.
    base_records: list[tuple[str, int, int, str, str, list[list[object]], dict[int, frozenset[tuple[str, str]]]]] = []
    base_std_maps: dict[str, dict[int, frozenset[tuple[str, str]]]] = {}
    cands_by_cb: dict[tuple[int, int], list[_BackfillCandidate]] = defaultdict(list)
    skipped_ac_remotes = 0
    skipped_low_quality_open = 0

    for rid, cid, bidx, ben, mname, blob in conn.execute(
        """
        SELECT r.remote_id, r.category_id, r.brand_idx, r.brand_en, r.model_name, k.data
        FROM remotes r
        JOIN key_sets k ON k.remote_id = r.remote_id AND k.legacy = 0
        ORDER BY r.category_id, r.brand_idx, r.remote_id
        """
    ):
        cid = int(cid)
        bidx = int(bidx)
        rows = json.loads(zlib.decompress(blob).decode("utf-8"))
        is_open = rid.startswith("R_spec_") and "_open_" in rid
        if cid == 2:
            if not is_open:
                skipped_ac_remotes += 1
            continue

        entries: list[_BackfillKeyEntry] = []
        for row in rows:
            if len(row) < 3 or not row[2]:
                continue
            kt = int(row[0])
            kname = str(row[1] or "")
            psid = str(row[2])
            asid = str(row[4]) if (len(row) >= 5 and row[4]) else None
            if psid not in sig_decoded:
                continue
            pfreq, ppulses = sig_decoded[psid]
            pcanon = sig_canon.get(psid)
            afreq, apulses, acanon = (None, None, None)
            if asid and asid in sig_decoded:
                afreq, apulses = sig_decoded[asid]
                acanon = sig_canon.get(asid)
            else:
                asid = None
            sem_id = kt_to_sem.get(kt) or cat_key_by_label.get(kname) or f"CUSTOM:{kname.lower()}"
            entries.append(
                _BackfillKeyEntry(
                    key_type=kt,
                    key_name=kname,
                    semantic_id=sem_id,
                    primary_freq=pfreq,
                    primary_pulses=ppulses,
                    primary_sid=psid,
                    primary_canon=pcanon,
                    alt_freq=afreq,
                    alt_pulses=apulses,
                    alt_sid=asid,
                    alt_canon=acanon,
                )
            )
        core_map, std_map = _build_candidate_wf_maps(entries)
        if is_open:
            lq_reason = is_low_quality_open_remote(
                cid, ben or "", mname or "", [(int(r[0]), str(r[1] or "")) for r in rows]
            )
            if lq_reason is not None:
                skipped_low_quality_open += 1
                continue
            cands_by_cb[(cid, bidx)].append(
                _BackfillCandidate(
                    cand_id=rid,
                    source_name="catalog_open_layer",
                    source_priority=1,
                    category_id=cid,
                    brand_idx=bidx,
                    keys=entries,
                    core_wf_map=core_map,
                    std_wf_map=std_map,
                )
            )
        else:
            base_records.append((rid, cid, bidx, ben or "", mname or "", rows, core_map))
            base_std_maps[rid] = std_map

    # Also register any freshly parsed upstream candidates (not yet inserted into SQLite).
    if extra_candidates:
        for src_name, src_prio, cid, bidx, cand_id, btns in extra_candidates:
            if cid == 2:
                continue
            if is_low_quality_open_remote(cid, "", cand_id, [(b.key_type, b.key_name) for b in btns]) is not None:
                continue
            entries = []
            for b in btns:
                pcanon = decode_canonical_waveform(b.primary_freq, b.primary_pulses)
                acanon = (
                    decode_canonical_waveform(b.alt_freq, b.alt_pulses)
                    if (b.alt_freq and b.alt_pulses)
                    else None
                )
                sem_id = kt_to_sem.get(b.key_type) or b.semantic_id
                entries.append(
                    _BackfillKeyEntry(
                        key_type=b.key_type,
                        key_name=b.key_name,
                        semantic_id=sem_id,
                        primary_freq=b.primary_freq,
                        primary_pulses=b.primary_pulses,
                        primary_sid=None,
                        primary_canon=pcanon,
                        alt_freq=b.alt_freq,
                        alt_pulses=b.alt_pulses,
                        alt_sid=None,
                        alt_canon=acanon,
                    )
                )
            core_map, std_map = _build_candidate_wf_maps(entries)
            cands_by_cb[(cid, bidx)].append(
                _BackfillCandidate(
                    cand_id=cand_id,
                    source_name=src_name,
                    source_priority=src_prio,
                    category_id=cid,
                    brand_idx=bidx,
                    keys=entries,
                    core_wf_map=core_map,
                    std_wf_map=std_map,
                )
            )

    # Read-only cross-brand match audit (never auto-merged).
    inv_cands: dict[tuple[int, int, tuple[str, str]], list[tuple[int, _BackfillCandidate]]] = defaultdict(list)
    for (cid, obidx), clist in cands_by_cb.items():
        for cand in clist:
            for kt, cw_set in cand.core_wf_map.items():
                for cw in cw_set:
                    inv_cands[(cid, kt, cw)].append((obidx, cand))

    cross_brand_pairs = 0
    cross_brand_base_ids: set[str] = set()
    cross_brand_by_cat: Counter[int] = Counter()
    for rid, cid, bbidx, _ben, _mname, _rows, bcore in base_records:
        if len(bcore) < 2:
            continue
        bstd = base_std_maps[rid]
        hit_counts: Counter[int] = Counter()
        cand_objs: dict[int, tuple[int, _BackfillCandidate]] = {}
        for kt, cw_set in bcore.items():
            for cw in cw_set:
                for obidx, cand in inv_cands.get((cid, kt, cw), ()):
                    if obidx == bbidx:
                        continue
                    cid_key = id(cand)
                    hit_counts[cid_key] += 1
                    cand_objs[cid_key] = (obidx, cand)
        matched_this = False
        for cid_key, cnt in hit_counts.items():
            if cnt < 2:
                continue
            _obidx, cand = cand_objs[cid_key]
            status, _shared, _protos = _match_candidate_against_target(bcore, bstd, cand.core_wf_map, cand.std_wf_map)
            if status == "match":
                cross_brand_pairs += 1
                matched_this = True
        if matched_this:
            cross_brand_base_ids.add(rid)
            cross_brand_by_cat[cid] += 1

    dup_report = _compute_baseline_duplicate_report(base_records, sig_canon)

    # Phase 1: Strictly match same (category_id, brand_idx), reject conflicts, stage append-only additions.
    matched_candidate_pairs = 0
    conflict_pairs = 0
    inter_cand_kt_conflicts = 0
    matched_protocols: Counter[str] = Counter()
    backfilled_by_cat: Counter[int] = Counter()
    added_keys_by_cat: Counter[int] = Counter()
    added_by_source: Counter[str] = Counter()
    reused_signal_refs = 0
    new_signals_to_insert: list[tuple[str, int, bytes]] = []
    staged_updates: list[tuple[str, int, bytes]] = []
    sample_backfills: list[dict] = []
    sample_conflicts: list[dict] = []
    estimated_ks_delta_bytes = 0
    estimated_sig_delta_bytes = 0

    def resolve_or_stage_signal(freq: int, pulses: tuple[int, ...], existing_sid: str | None) -> str:
        nonlocal next_os_seq, reused_signal_refs
        nonlocal estimated_sig_delta_bytes
        if existing_sid is not None and existing_sid in sig_decoded:
            reused_signal_refs += 1
            return existing_sid
        norm_csv = ",".join(map(str, pulses))
        key = (freq, norm_csv)
        hit = local_sig_lookup.get(key)
        if hit is not None:
            reused_signal_refs += 1
            return hit
        sid = f"OS_{next_os_seq}"
        next_os_seq += 1
        local_sig_lookup[key] = sid
        sig_decoded[sid] = (freq, pulses)
        blob = zlib.compress(norm_csv.encode("utf-8"), level=9)
        new_signals_to_insert.append((sid, freq, blob))
        estimated_sig_delta_bytes += len(blob) + len(sid) + 16
        return sid

    for rid, cid, bidx, ben, mname, orig_rows, bcore in base_records:
        cands = cands_by_cb.get((cid, bidx))
        if not cands or len(bcore) < 2:
            continue
        bstd = base_std_maps[rid]
        valid_cands: list[tuple[int, _BackfillCandidate, set[str]]] = []
        for cand in cands:
            status, shared_cnt, protos = _match_candidate_against_target(bcore, bstd, cand.core_wf_map, cand.std_wf_map)
            if status == "conflict":
                conflict_pairs += 1
                if len(sample_conflicts) < 20:
                    sample_conflicts.append({
                        "baseline_remote_id": rid,
                        "candidate_id": cand.cand_id,
                        "category_id": cid,
                        "brand_idx": bidx,
                        "shared_core_keys": shared_cnt,
                    })
                continue
            if status == "match":
                matched_candidate_pairs += 1
                for pt in protos:
                    matched_protocols[pt] += 1
                valid_cands.append((shared_cnt, cand, protos))
        if not valid_cands:
            continue

        valid_cands.sort(key=lambda item: (-item[0], item[1].source_priority, -len(item[1].keys), item[1].cand_id))
        existing_kts = {int(r[0]) for r in orig_rows}
        existing_sems = {
            kt_to_sem.get(int(r[0])) or cat_key_by_label.get(str(r[1] or "")) or f"CUSTOM:{str(r[1] or '').lower()}"
            for r in orig_rows
        }
        existing_labels = {str(r[1] or "") for r in orig_rows}
        existing_slots = {str(r[3]) for r in orig_rows if len(r) >= 4 and r[3] is not None}
        existing_sids = {str(r[2]) for r in orig_rows if len(r) >= 3 and r[2]}
        existing_sids.update(str(r[4]) for r in orig_rows if len(r) >= 5 and r[4])
        existing_wfs: set[tuple[str, str]] = set()
        for r in orig_rows:
            if len(r) >= 3 and r[2] and str(r[2]) in sig_canon:
                cw = sig_canon[str(r[2])]
                if cw is not None:
                    existing_wfs.add(cw)
            if len(r) >= 5 and r[4] and str(r[4]) in sig_canon:
                cw = sig_canon[str(r[4])]
                if cw is not None:
                    existing_wfs.add(cw)

        added_rows: list[list[object]] = []
        chosen_wf_by_kt: dict[int, frozenset[tuple[str, str]]] = {}
        next_bf_slot = 0
        for _shared_cnt, cand, _protos in valid_cands:
            # Exclude any waveform shared by >=2 distinct key_types inside this candidate (suspected filler).
            cw_to_kts: dict[tuple[str, str], set[int]] = defaultdict(set)
            for c_item in cand.keys:
                for cw in c_item.canon_set:
                    cw_to_kts[cw].add(c_item.key_type)
            filler_wfs = {cw for cw, kts in cw_to_kts.items() if len(kts) >= 2}

            for item in cand.keys:
                if not _is_standard_key(item.key_type):
                    continue
                if item.key_type in chosen_wf_by_kt:
                    if item.canon_set and chosen_wf_by_kt[item.key_type] and not (item.canon_set & chosen_wf_by_kt[item.key_type]):
                        inter_cand_kt_conflicts += 1
                    continue
                if item.key_type in existing_kts or item.semantic_id in existing_sems or item.key_name in existing_labels:
                    continue
                if OPEN_JUNK_KEY_RE.search(item.key_name):
                    continue
                if is_placeholder_zero_waveform(item.primary_freq, item.primary_pulses, item.primary_canon):
                    continue
                if item.alt_freq is not None and item.alt_pulses is not None and is_placeholder_zero_waveform(item.alt_freq, item.alt_pulses, item.alt_canon):
                    continue
                cset = item.canon_set
                if not cset or (cset & filler_wfs) or (cset & existing_wfs):
                    continue
                psid = resolve_or_stage_signal(item.primary_freq, item.primary_pulses, item.primary_sid)
                if psid in existing_sids:
                    continue
                asid = (
                    resolve_or_stage_signal(item.alt_freq, item.alt_pulses, item.alt_sid)
                    if (item.alt_freq is not None and item.alt_pulses is not None)
                    else None
                )
                if asid is not None and asid in existing_sids:
                    continue
                while f"bf_{next_bf_slot}" in existing_slots:
                    next_bf_slot += 1
                slot = f"bf_{next_bf_slot}"
                next_bf_slot += 1
                added_rows.append([item.key_type, item.key_name, psid, slot, asid])
                existing_kts.add(item.key_type)
                existing_sems.add(item.semantic_id)
                existing_labels.add(item.key_name)
                existing_slots.add(slot)
                existing_sids.add(psid)
                if asid is not None:
                    existing_sids.add(asid)
                existing_wfs.update(cset)
                chosen_wf_by_kt[item.key_type] = cset
                added_by_source[cand.source_name] += 1

        if added_rows:
            merged_rows = list(orig_rows) + added_rows
            old_blob = zlib.compress(
                json.dumps(orig_rows, ensure_ascii=False, separators=(",", ":")).encode("utf-8"),
                level=9,
            )
            new_blob = zlib.compress(
                json.dumps(merged_rows, ensure_ascii=False, separators=(",", ":")).encode("utf-8"),
                level=9,
            )
            estimated_ks_delta_bytes += max(0, len(new_blob) - len(old_blob))
            staged_updates.append((rid, len(merged_rows), new_blob))
            backfilled_by_cat[cid] += 1
            added_keys_by_cat[cid] += len(added_rows)
            if len(sample_backfills) < 20:
                sample_backfills.append({
                    "remote_id": rid,
                    "category_id": cid,
                    "brand_idx": bidx,
                    "brand_en": ben,
                    "model_name": mname,
                    "keys_before": len(orig_rows),
                    "keys_added": len(added_rows),
                    "sample_added_labels": [str(r[1]) for r in added_rows[:8]],
                })

    # Phase 2: Atomic apply when not dry_run.
    if not dry_run and (staged_updates or new_signals_to_insert):
        with conn:
            if new_signals_to_insert:
                conn.executemany(
                    "INSERT INTO signals(signal_id, frequency, pulses) VALUES (?, ?, ?)",
                    new_signals_to_insert,
                )
            for rid, new_kcnt, new_blob in staged_updates:
                conn.execute(
                    "UPDATE key_sets SET data = ? WHERE remote_id = ? AND legacy = 0",
                    (new_blob, rid),
                )
                conn.execute(
                    "UPDATE remotes SET key_count = ? WHERE remote_id = ?",
                    (new_kcnt, rid),
                )

        legacy1_after_cnt, legacy1_after_sha = _legacy1_digest(conn)
        baseline_count_after = conn.execute(
            "SELECT COUNT(*) FROM remotes WHERE remote_id NOT LIKE 'R_spec_%_open_%'"
        ).fetchone()[0]
        if legacy1_after_cnt != legacy1_before_cnt or legacy1_after_sha != legacy1_before_sha:
            raise RuntimeError("key_sets(legacy=1) changed unexpectedly during backfill")
        if baseline_count_after != baseline_count_before or baseline_count_after != BASELINE_REMOTE_COUNT:
            raise RuntimeError(f"Baseline remote count drifted: {baseline_count_after} != {BASELINE_REMOTE_COUNT}")
    else:
        legacy1_after_cnt, legacy1_after_sha = legacy1_before_cnt, legacy1_before_sha

    return {
        "dry_run": dry_run,
        "baseline_remotes_preserved": baseline_count_before,
        "legacy1_rows_unchanged": legacy1_after_cnt,
        "legacy1_sha256": legacy1_after_sha,
        "skipped_ac_remotes": skipped_ac_remotes,
        "skipped_low_quality_open_candidates": skipped_low_quality_open,
        "matched_candidate_pairs": matched_candidate_pairs,
        "conflict_pairs_rejected": conflict_pairs,
        "inter_candidate_kt_conflicts_skipped": inter_cand_kt_conflicts,
        "backfilled_remotes_total": len(staged_updates),
        "added_keys_total": sum(added_keys_by_cat.values()),
        "signals_reused_refs": reused_signal_refs,
        "signals_inserted_new": len(new_signals_to_insert),
        "backfilled_by_category_id": {str(k): backfilled_by_cat[k] for k in sorted(backfilled_by_cat)},
        "added_keys_by_category_id": {str(k): added_keys_by_cat[k] for k in sorted(added_keys_by_cat)},
        "added_keys_by_source": dict(added_by_source.most_common()),
        "matched_protocols": dict(matched_protocols.most_common()),
        "cross_brand_matches_not_merged": {
            "pairs": cross_brand_pairs,
            "unique_baseline_remotes": len(cross_brand_base_ids),
            "by_category_id": {str(k): cross_brand_by_cat[k] for k in sorted(cross_brand_by_cat)},
        },
        "baseline_duplicate_groups": dup_report,
        "estimated_delta_bytes": estimated_ks_delta_bytes + estimated_sig_delta_bytes,
        "sample_backfills": sample_backfills,
        "sample_conflicts": sample_conflicts,
    }


# ---------------------------------------------------------------------------
# Database Reset, Signature Loading, and Multi-Source Merge
# ---------------------------------------------------------------------------

def reset_previous_open_irdb_layer(conn: sqlite3.Connection) -> None:
    """Strip any prior R_spec_%_open_% rows while keeping baseline + v8 brand_idx rows intact."""
    existing_open = conn.execute(
        "SELECT COUNT(*) FROM remotes WHERE remote_id LIKE 'R_spec_%_open_%'"
    ).fetchone()[0]
    if existing_open == 0:
        return
    with conn:
        conn.execute("DELETE FROM key_sets WHERE remote_id LIKE 'R_spec_%_open_%'")
        conn.execute("DELETE FROM remotes WHERE remote_id LIKE 'R_spec_%_open_%'")
        conn.execute("DELETE FROM signals WHERE signal_id LIKE 'OS_%'")
        # Remove only brands allocated beyond v8's 22851 boundary so v8 brand_idx 1..22851 never shift
        conn.execute("DELETE FROM brands WHERE brand_idx > ?", (PRESERVED_V8_MAX_BRAND_IDX,))
        # Recompute masks cleanly from baseline remotes so open-layer mask bits are freshly derived
        conn.execute("UPDATE brands SET supported_types_mask = 0 WHERE brand_idx > ?", (BASELINE_MAX_BRAND_IDX,))
        conn.execute(
            "UPDATE brands SET supported_types_mask = supported_types_mask & ((1 << 12) - 1) "
            "WHERE brand_idx <= ?",
            (BASELINE_MAX_BRAND_IDX,),
        )


def load_existing_catalog_signatures(
    conn: sqlite3.Connection,
) -> tuple[
    dict[tuple[int, str], str],
    dict[tuple[int, str], set[frozenset[tuple[str, str, str]]]],
    dict[tuple[int, int], int],
]:
    signal_lookup: dict[tuple[int, str], str] = {}
    sig_decoded: dict[str, tuple[int, tuple[int, ...]]] = {}

    for sid, freq, blob in conn.execute("SELECT signal_id, frequency, pulses FROM signals"):
        csv_text = zlib.decompress(blob).decode("utf-8")
        pulses = tuple(abs(int(tok.strip())) for tok in csv_text.split(",") if tok.strip() and int(tok.strip()) != 0)
        norm_csv = ",".join(map(str, pulses))
        signal_lookup.setdefault((freq, norm_csv), sid)
        sig_decoded[sid] = (freq, pulses)

    existing_waveforms: dict[tuple[int, str], set[frozenset[tuple[str, str, str]]]] = defaultdict(set)
    max_model_id: dict[tuple[int, int], int] = defaultdict(int)
    cat_key_by_label: dict[str, str] = {v[1]: f"BK:{k}" for k, v in BUTTON_KEY_TO_CATALOG.items()}

    for _rid, cid, bidx, mid, blob in conn.execute(
        """
        SELECT r.remote_id, r.category_id, r.brand_idx, r.model_id, k.data
        FROM remotes r
        JOIN key_sets k ON k.remote_id = r.remote_id AND k.legacy = 0
        """
    ):
        if mid and mid > max_model_id[(cid, bidx)]:
            max_model_id[(cid, bidx)] = mid
        rows = json.loads(zlib.decompress(blob).decode("utf-8"))
        b_list: list[ParsedButtonWaveform] = []
        for row in rows:
            if len(row) < 3:
                continue
            kt = int(row[0])
            kname = str(row[1] or "")
            psid = row[2]
            asid = row[4] if len(row) >= 5 else None
            if not psid or psid not in sig_decoded:
                continue
            pfreq, ppulses = sig_decoded[psid]
            afreq, apulses = sig_decoded[asid] if (asid and asid in sig_decoded) else (None, None)
            resolved_bk = resolve_button_key(kname)
            sem = cat_key_by_label.get(kname) or (f"BK:{resolved_bk}" if resolved_bk else f"CUSTOM:{kname.lower()}")
            b_list.append(ParsedButtonWaveform(kt, kname, sem, pfreq, ppulses, afreq, apulses))
        if b_list:
            existing_waveforms[(cid, f"existing:{bidx}")].add(remote_waveform_set_signature(b_list))

    return signal_lookup, existing_waveforms, max_model_id


@dataclass
class CandidateRemote:
    source_name: str
    source_priority: int
    rel_path: str
    category_id: int
    brand_desc: BrandDescriptor
    model_name: str
    buttons: list[ParsedButtonWaveform]
    sig: frozenset[tuple[str, str, str]]


def merge_database(
    irdb_dir: Path,
    target_db: Path,
    baseline_db: Path | None = None,
    lirc_dir: Path | None = None,
    smartir_dir: Path | None = None,
    smartir_extra_dir: Path | None = None,
    girr_dir: Path | None = None,
    flipper_official_dir: Path | None = None,
    shelly_dir: Path | None = None,
    irext_dir: Path | None = None,
    enable_irext: bool = False,
    dry_run: bool = False,
    catalog_version: str = TARGET_CATALOG_VERSION,
) -> dict:
    source_db = baseline_db or target_db
    if not source_db.is_file():
        raise FileNotFoundError(f"Catalog database not found: {source_db}")

    flipper_sha, post_cc0_files = verify_flipper_clone(irdb_dir)
    lirc_sha = verify_lirc_clone(lirc_dir) if lirc_dir else None
    smartir_sha = verify_smartir_clone(smartir_dir) if smartir_dir else None
    smartir_extra_sha = verify_smartir_clone(smartir_extra_dir) if smartir_extra_dir else None
    girr_sha = verify_girrlib_clone(girr_dir) if girr_dir else None
    flipper_official_sha = verify_flipper_official_clone(flipper_official_dir) if flipper_official_dir else None
    shelly_sha, shelly_notice_summary, shelly_excluded_tokens = (
        verify_shelly_clone(shelly_dir) if shelly_dir else (None, [], set())
    )
    irext_sha = verify_irext_clone(irext_dir) if irext_dir else None

    with tempfile.TemporaryDirectory() as tmpdir:
        work_db = Path(tmpdir) / "catalog_v1_work.db"
        shutil.copy2(source_db, work_db)

        conn = sqlite3.connect(str(work_db))
        try:
            reset_previous_open_irdb_layer(conn)
            conn.execute("VACUUM")
        finally:
            conn.close()

        size_before = work_db.stat().st_size
        conn = sqlite3.connect(str(work_db))
        try:
            before_referenced_brand_ids = {r[0] for r in conn.execute("SELECT DISTINCT brand_idx FROM remotes")}
            before_cat_rows = conn.execute("SELECT id, name_cn, name_en, code FROM categories WHERE id <= 11 ORDER BY id").fetchall()
            before_remotes_count = conn.execute("SELECT COUNT(*) FROM remotes").fetchone()[0]
            before_signals_count = conn.execute("SELECT COUNT(*) FROM signals").fetchone()[0]

            with conn:
                for cid, ncn, nen, code in NEW_CATEGORIES:
                    conn.execute(
                        "INSERT OR REPLACE INTO categories(id, name_cn, name_en, code) VALUES (?, ?, ?, ?)",
                        (cid, ncn, nen, code),
                    )

            categories_map: dict[int, tuple[str, str, str]] = {
                r[0]: (r[1], r[2], r[3])
                for r in conn.execute("SELECT id, name_cn, name_en, code FROM categories ORDER BY id")
            }

            aligner = BrandAligner(conn)
            signal_lookup, existing_waveforms, max_model_id = load_existing_catalog_signatures(conn)

            stats_scanned: Counter[str] = Counter()
            stats_rejection: Counter[str] = Counter()
            protocol_counter: Counter[str] = Counter()
            skipped_protocol_counter: Counter[str] = Counter()
            carrier_freq_counter: Counter[int] = Counter()
            per_source_candidates: Counter[str] = Counter()
            per_source_imported: Counter[str] = Counter()
            dual_state_buttons = 0
            dual_state_remotes = 0
            non_38khz_buttons = 0
            non_38khz_remotes = 0

            grouped_candidates: dict[tuple[int, str, frozenset[tuple[str, str, str]]], list[CandidateRemote]] = defaultdict(list)

            def register_candidate(
                source_name: str,
                source_priority: int,
                rel_path: str,
                category_id: int,
                brand_desc: BrandDescriptor,
                model_name: str,
                buttons: list[ParsedButtonWaveform],
            ) -> None:
                lq_reason = is_low_quality_open_remote(
                    category_id,
                    brand_desc.name_en,
                    model_name,
                    [(b.key_type, b.key_name) for b in buttons],
                )
                if lq_reason is not None:
                    stats_rejection[f"{source_name}:{lq_reason}"] += 1
                    return
                wf_sig = remote_waveform_set_signature(buttons)
                if wf_sig in existing_waveforms[(category_id, brand_desc.norm_key)]:
                    stats_rejection[f"{source_name}:deduped_against_baseline_catalog"] += 1
                    return
                cand = CandidateRemote(
                    source_name=source_name,
                    source_priority=source_priority,
                    rel_path=rel_path,
                    category_id=category_id,
                    brand_desc=brand_desc,
                    model_name=model_name,
                    buttons=buttons,
                    sig=wf_sig,
                )
                grouped_candidates[(category_id, brand_desc.norm_key, wf_sig)].append(cand)
                per_source_candidates[source_name] += 1

            # --- 1. Source A: Lucaslhm/Flipper-IRDB (post-2319685 CC0-1.0) ---
            LEGACY_V8_FLIPPER_FOLDERS = {
                "TVs", "ACs", "Fans", "Projectors", "SuperSonic", "Cable_Boxes", "DVB-T",
                "TV_Tuner", "Blu-Ray", "DVD_Players", "VCR", "Cameras", "Videoconferencing",
                "LED_Lighting", "Audio_and_Video_Receivers", "SoundBars", "Speakers",
                "CD_Players", "MiniDisc", "Streaming_Devices", "Multimedia",
                "Air_Purifiers", "Heaters", "Vacuum_Cleaners",
            }
            all_ir_paths: list[Path] = []
            for root, dirs, files in os.walk(irdb_dir):
                dirs[:] = sorted(d for d in dirs if d not in {".git", ".github", "_Converted_"})
                for fname in sorted(files):
                    if fname.lower().endswith(".ir"):
                        all_ir_paths.append(Path(root) / fname)

            for ir_path in all_ir_paths:
                rel = ir_path.relative_to(irdb_dir).as_posix()
                if any(rel.startswith(pref) for pref in FORBIDDEN_PATH_PREFIXES):
                    stats_rejection["flipper:forbidden_path"] += 1
                    continue
                if rel not in post_cc0_files:
                    stats_rejection["flipper:pre_2319685_excluded"] += 1
                    continue

                parts = rel.split("/")
                top_folder = parts[0]
                raw_brand_folder = parts[1] if len(parts) >= 3 else "_ROOT_"
                sub_dirs = parts[2:-1] if len(parts) > 3 else []

                text = ir_path.read_text(encoding="utf-8", errors="replace")
                hit = _has_forbidden_content(text)
                if hit:
                    stats_rejection[f"flipper:forbidden_content:{hit}"] += 1
                    continue

                comments, buttons = parse_flipper_ir_file(text, protocol_counter, skipped_protocol_counter)
                if top_folder in FOLDER_TO_CATEGORY_ID:
                    category_id = FOLDER_TO_CATEGORY_ID[top_folder]
                    # Upgrade Fans entries that are explicitly Air Purifiers (e.g. Dyson TP7A Purifier Cool)
                    comment_blob = (ir_path.stem + " " + " ".join(comments[:4])).lower()
                    reclassified = False
                    if top_folder == "Fans" and "purifier" in comment_blob:
                        category_id = 12
                        reclassified = True
                    prio = 0 if (top_folder in LEGACY_V8_FLIPPER_FOLDERS and not reclassified) else 1
                elif top_folder == "Miscellaneous":
                    bkeys_misc = {b.semantic_id[3:] for b in buttons if b.semantic_id.startswith("BK:")}
                    inferred_cid = classify_lirc_category(raw_brand_folder, ir_path.stem, ir_path.stem, comments, bkeys_misc)
                    if inferred_cid is None:
                        stats_rejection["flipper:unmapped_misc"] += 1
                        continue
                    category_id = inferred_cid
                    prio = 1
                else:
                    stats_rejection["flipper:unmapped_non_appliance_folder"] += 1
                    continue

                stats_scanned["flipper"] += 1
                if not buttons:
                    stats_rejection["flipper:no_valid_buttons"] += 1
                    continue

                clean_brand_folder = re.sub(r"(?i)\s+(?:hdmi\s+switcher|microscope)$", "", raw_brand_folder).strip()
                brand_desc = aligner.identify(top_folder, clean_brand_folder, ir_path.stem)
                if brand_desc is None:
                    stats_rejection["flipper:unknown_brand"] += 1
                    continue

                real_model = extract_real_model_name(
                    ir_path.stem,
                    sub_dirs,
                    comments,
                    brand_desc.name_en,
                    clean_brand_folder,
                )
                if not real_model:
                    stats_rejection["flipper:generic_model_name"] += 1
                    continue

                register_candidate(
                    source_name=UPSTREAM_FLIPPER_SLUG,
                    source_priority=prio,
                    rel_path=f"flipper:{rel}",
                    category_id=category_id,
                    brand_desc=brand_desc,
                    model_name=real_model,
                    buttons=buttons,
                )

            # --- 2. Source B: Official LIRC lirc-remotes (GPL-2.0-or-later) ---
            if lirc_dir is not None:
                lirc_remotes_root = lirc_dir / "remotes"
                all_lirc_paths: list[Path] = []
                for root, dirs, files in os.walk(lirc_remotes_root):
                    dirs[:] = sorted(d for d in dirs if not d.startswith("."))
                    for fname in sorted(files):
                        low_f = fname.lower()
                        if low_f.endswith(".conf") and not low_f.endswith("lircmd.conf"):
                            all_lirc_paths.append(Path(root) / fname)

                # Deduplicate case-colliding relative paths deterministically on case-insensitive OS
                seen_lirc_rel_lower: set[str] = set()
                for lpath in all_lirc_paths:
                    rel = lpath.relative_to(lirc_remotes_root).as_posix()
                    if rel.lower() in seen_lirc_rel_lower:
                        continue
                    seen_lirc_rel_lower.add(rel.lower())

                    parts = rel.split("/")
                    raw_brand_folder = parts[0] if len(parts) >= 2 else "_ROOT_"
                    if raw_brand_folder.lower() in LIRC_EXCLUDED_PC_BRAND_DIRS:
                        stats_rejection["lirc:excluded_pc_driver_brand"] += 1
                        continue

                    stats_scanned["lirc"] += 1
                    text = lpath.read_text(encoding="latin-1", errors="replace")
                    hit = _has_forbidden_content(text)
                    if hit:
                        stats_rejection[f"lirc:forbidden_content:{hit}"] += 1
                        continue

                    file_comments, blocks = parse_lirc_conf(text)
                    if not blocks:
                        stats_rejection["lirc:no_remote_blocks"] += 1
                        continue

                    file_stem = re.sub(r"(?i)\.(?:lircd|lirc|irman)?\.?conf$", "", lpath.name)
                    brand_desc = aligner.identify("LIRC", raw_brand_folder, file_stem)
                    if brand_desc is None:
                        stats_rejection["lirc:unknown_or_generic_brand"] += 1
                        continue

                    # Coalesce multi-block LIRC files belonging to the same physical remote (e.g. Sony 12-bit + 15-bit)
                    file_block_groups: dict[tuple[int, str], tuple[int, str, list[ParsedButtonWaveform]]] = {}
                    file_block_order: list[tuple[int, str]] = []

                    for blk_idx, blk in enumerate(blocks):
                        if blk.driver and blk.driver in LIRC_EXCLUDED_DRIVERS:
                            stats_rejection["lirc:excluded_driver"] += 1
                            continue
                        buttons, bkeys = synthesize_lirc_block_buttons(
                            blk, raw_brand_folder, protocol_counter, skipped_protocol_counter
                        )
                        if not buttons:
                            continue

                        combined_comments = blk.comments + file_comments
                        stem_for_block = blk.name if (len(blocks) > 1 and blk.name) else file_stem
                        category_id = classify_lirc_category(
                            raw_brand_folder,
                            file_stem,
                            blk.name or file_stem,
                            combined_comments,
                            bkeys,
                        )
                        if category_id is None:
                            stats_rejection["lirc:unclassified_or_pc_only"] += 1
                            continue

                        real_model = extract_real_model_name(
                            stem_for_block,
                            [file_stem] if stem_for_block != file_stem else [],
                            combined_comments,
                            brand_desc.name_en,
                            raw_brand_folder,
                        )
                        if not real_model and blk.name and blk.name != stem_for_block:
                            real_model = extract_real_model_name(
                                blk.name,
                                [],
                                combined_comments,
                                brand_desc.name_en,
                                raw_brand_folder,
                            )
                        if not real_model:
                            stats_rejection["lirc:generic_model_name"] += 1
                            continue

                        gkey = (category_id, norm_alnum(real_model))
                        if gkey not in file_block_groups:
                            file_block_groups[gkey] = (blk_idx, real_model, list(buttons))
                            file_block_order.append(gkey)
                        else:
                            first_idx, first_model, merged_btns = file_block_groups[gkey]
                            used_sems = {b.semantic_id for b in merged_btns}
                            used_names = {b.key_name for b in merged_btns}
                            for btn in buttons:
                                if len(merged_btns) >= 256:
                                    break
                                if btn.semantic_id not in used_sems and btn.key_name not in used_names:
                                    used_sems.add(btn.semantic_id)
                                    used_names.add(btn.key_name)
                                    merged_btns.append(btn)
                            file_block_groups[gkey] = (first_idx, first_model, merged_btns)

                    for gkey in file_block_order:
                        category_id, _ = gkey
                        first_idx, real_model, merged_btns = file_block_groups[gkey]
                        if len(merged_btns) < MIN_BUTTONS_PER_REMOTE:
                            stats_rejection["lirc:fewer_than_3_buttons"] += 1
                            continue
                        register_candidate(
                            source_name=UPSTREAM_LIRC_SLUG,
                            source_priority=2,
                            rel_path=f"lirc:{rel}#{first_idx}",
                            category_id=category_id,
                            brand_desc=brand_desc,
                            model_name=real_model,
                            buttons=merged_btns,
                        )

            # --- 3. Source C: SmartIR (MIT) ---
            smartir_roots: list[tuple[Path, str]] = []
            if smartir_dir is not None:
                smartir_roots.append((smartir_dir, UPSTREAM_SMARTIR_SLUG))
            if smartir_extra_dir is not None:
                smartir_roots.append((smartir_extra_dir, UPSTREAM_SMARTIR_SLUG))

            seen_smartir_files: set[str] = set()
            for sroot, sslug in smartir_roots:
                codes_root = sroot / "codes"
                for domain in ("fan", "light", "media_player", "climate"):
                    ddir = codes_root / domain
                    if not ddir.is_dir():
                        continue
                    for jf in sorted(ddir.glob("*.json")):
                        rel_key = f"{domain}/{jf.name}"
                        if rel_key in seen_smartir_files:
                            continue
                        raw_txt = jf.read_text(encoding="utf-8", errors="replace")
                        hit = _has_forbidden_content(raw_txt)
                        if hit:
                            stats_rejection[f"smartir:forbidden_content:{hit}"] += 1
                            continue
                        try:
                            jdata = json.loads(raw_txt)
                        except json.JSONDecodeError:
                            stats_rejection["smartir:invalid_json"] += 1
                            continue

                        if domain == "climate":
                            ops = [str(x).lower() for x in jdata.get("operationModes", [])]
                            if ops != ["heat"]:
                                continue

                        seen_smartir_files.add(rel_key)
                        stats_scanned["smartir"] += 1

                        mfg = str(jdata.get("manufacturer") or "").strip()
                        raw_models = [str(x).strip() for x in jdata.get("supportedModels", []) if str(x).strip()]
                        if not mfg:
                            stats_rejection["smartir:missing_manufacturer"] += 1
                            continue

                        brand_desc = aligner.identify("SmartIR", mfg, raw_models[0] if raw_models else "")
                        if brand_desc is None:
                            stats_rejection["smartir:unknown_brand"] += 1
                            continue

                        is_sony = brand_desc.existing_idx == 59 or mfg.lower() == "sony"
                        buttons, bkeys = parse_smartir_json_commands(
                            domain, jdata, is_sony, protocol_counter, stats_rejection
                        )
                        if len(buttons) < MIN_BUTTONS_PER_REMOTE:
                            stats_rejection["smartir:fewer_than_3_buttons"] += 1
                            continue

                        clean_models: list[str] = []
                        for rm in raw_models:
                            cm = extract_real_model_name(rm, [], [], brand_desc.name_en, mfg)
                            if cm and norm_alnum(cm) not in {norm_alnum(x) for x in clean_models}:
                                clean_models.append(cm)

                        if not clean_models:
                            stats_rejection["smartir:generic_or_unknown_models"] += 1
                            continue

                        merged_models_label = " / ".join(clean_models[:5])[:80]
                        category_id = classify_smartir_category(domain, mfg, " ".join(clean_models), bkeys)

                        register_candidate(
                            source_name=sslug,
                            source_priority=3,
                            rel_path=f"smartir:{rel_key}",
                            category_id=category_id,
                            brand_desc=brand_desc,
                            model_name=merged_models_label,
                            buttons=buttons,
                        )

            # --- 4. Source D: bengtmartensson/GirrLib (CC0-1.0) ---
            if girr_dir is not None:
                girr_root = girr_dir / "Girr"
                for gpath in sorted(girr_root.rglob("*.girr")):
                    rel = gpath.relative_to(girr_root).as_posix()
                    raw_txt = gpath.read_text(encoding="utf-8", errors="replace")
                    hit = _has_forbidden_content(raw_txt)
                    if hit:
                        stats_rejection[f"girr:forbidden_content:{hit}"] += 1
                        continue
                    stats_scanned["girr"] += 1
                    folder_brand = rel.split("/")[0] if "/" in rel else ""
                    parsed_rems = parse_girr_file(gpath, protocol_counter, skipped_protocol_counter)
                    if not parsed_rems:
                        stats_rejection["girr:no_valid_remotes"] += 1
                        continue
                    for r_idx, (mfg, mdl, dclass, notes, buttons, bkeys) in enumerate(parsed_rems):
                        raw_b = mfg or folder_brand
                        brand_desc = aligner.identify("Girr", raw_b, mdl or gpath.stem)
                        if brand_desc is None:
                            stats_rejection["girr:unknown_brand"] += 1
                            continue
                        cid = classify_girr_category(raw_b, mdl or gpath.stem, dclass, bkeys)
                        if cid is None:
                            stats_rejection["girr:unclassified_category"] += 1
                            continue
                        real_model = extract_real_model_name(
                            mdl or gpath.stem,
                            [gpath.stem] if mdl else [],
                            notes,
                            brand_desc.name_en,
                            raw_b,
                        )
                        if not real_model:
                            stats_rejection["girr:generic_model_name"] += 1
                            continue
                        register_candidate(
                            source_name=UPSTREAM_GIRRLIB_SLUG,
                            source_priority=4,
                            rel_path=f"girr:{rel}#{r_idx}",
                            category_id=cid,
                            brand_desc=brand_desc,
                            model_name=real_model,
                            buttons=buttons,
                        )

            # --- 5. Optional Source E: flipperdevices/IRDB (MIT) ---
            if flipper_official_dir is not None:
                for root, dirs, files in os.walk(flipper_official_dir):
                    dirs[:] = sorted(d for d in dirs if d not in {".git", ".github", "_Converted_"})
                    for fname in sorted(files):
                        if not fname.lower().endswith(".ir"):
                            continue
                        ir_path = Path(root) / fname
                        rel = ir_path.relative_to(flipper_official_dir).as_posix()
                        if any(rel.startswith(pref) for pref in FORBIDDEN_PATH_PREFIXES):
                            stats_rejection["flipper_official:forbidden_path"] += 1
                            continue
                        text = ir_path.read_text(encoding="utf-8", errors="replace")
                        hit = _has_forbidden_content(text)
                        if hit:
                            stats_rejection[f"flipper_official:forbidden_content:{hit}"] += 1
                            continue
                        stats_scanned["flipper_official"] += 1
                        parts = rel.split("/")
                        top_folder = parts[0]
                        raw_brand_folder = parts[1] if len(parts) >= 3 else "_ROOT_"
                        sub_dirs = parts[2:-1] if len(parts) > 3 else []
                        comments, buttons = parse_flipper_ir_file(text, protocol_counter, skipped_protocol_counter)
                        if not buttons:
                            stats_rejection["flipper_official:no_valid_buttons"] += 1
                            continue
                        if top_folder in FOLDER_TO_CATEGORY_ID:
                            category_id = FOLDER_TO_CATEGORY_ID[top_folder]
                        else:
                            bkeys_fo = {b.semantic_id[3:] for b in buttons if b.semantic_id.startswith("BK:")}
                            inferred_cid = classify_lirc_category(raw_brand_folder, ir_path.stem, ir_path.stem, comments, bkeys_fo)
                            if inferred_cid is None:
                                stats_rejection["flipper_official:unmapped_category"] += 1
                                continue
                            category_id = inferred_cid
                        brand_desc = aligner.identify(top_folder, raw_brand_folder, ir_path.stem)
                        if brand_desc is None:
                            stats_rejection["flipper_official:unknown_brand"] += 1
                            continue
                        real_model = extract_real_model_name(ir_path.stem, sub_dirs, comments, brand_desc.name_en, raw_brand_folder)
                        if not real_model:
                            stats_rejection["flipper_official:generic_model_name"] += 1
                            continue
                        register_candidate(
                            source_name=UPSTREAM_FLIPPER_OFFICIAL_SLUG,
                            source_priority=5,
                            rel_path=f"flipper_official:{rel}",
                            category_id=category_id,
                            brand_desc=brand_desc,
                            model_name=real_model,
                            buttons=buttons,
                        )

            # --- 6. Optional Source F: allterco/shelly-ir-database (Apache-2.0 + NOTICE filtering) ---
            if shelly_dir is not None:
                for root, dirs, files in os.walk(shelly_dir):
                    dirs[:] = sorted(d for d in dirs if d not in {".git", ".github", "_Converted_"})
                    for fname in sorted(files):
                        if fname.lower() in {"license", "license.txt", "notice", "readme.md"}:
                            continue
                        fpath = Path(root) / fname
                        rel = fpath.relative_to(shelly_dir).as_posix()
                        rel_low = rel.lower()
                        if any(rel.startswith(pref) for pref in FORBIDDEN_PATH_PREFIXES):
                            stats_rejection["shelly:forbidden_path"] += 1
                            continue
                        if any(tok in rel_low for tok in shelly_excluded_tokens):
                            stats_rejection["shelly:notice_excluded_subsource"] += 1
                            continue
                        if not fname.lower().endswith(".ir"):
                            if fname.lower().endswith((".json", ".conf", ".txt", ".yaml", ".yml")):
                                stats_rejection[f"shelly:unsupported_format:{fpath.suffix.lower()}"] += 1
                            continue
                        text = fpath.read_text(encoding="utf-8", errors="replace")
                        hit = _has_forbidden_content(text)
                        if hit:
                            stats_rejection[f"shelly:forbidden_content:{hit}"] += 1
                            continue
                        if any(tok in text[:1024].lower() for tok in shelly_excluded_tokens):
                            stats_rejection["shelly:notice_excluded_header"] += 1
                            continue
                        stats_scanned["shelly"] += 1
                        parts = rel.split("/")
                        top_folder = parts[0]
                        raw_brand_folder = parts[1] if len(parts) >= 3 else "_ROOT_"
                        sub_dirs = parts[2:-1] if len(parts) > 3 else []
                        comments, buttons = parse_flipper_ir_file(text, protocol_counter, skipped_protocol_counter)
                        if not buttons:
                            stats_rejection["shelly:no_valid_buttons"] += 1
                            continue
                        if top_folder in FOLDER_TO_CATEGORY_ID:
                            category_id = FOLDER_TO_CATEGORY_ID[top_folder]
                        else:
                            bkeys_sh = {b.semantic_id[3:] for b in buttons if b.semantic_id.startswith("BK:")}
                            inferred_cid = classify_lirc_category(raw_brand_folder, fpath.stem, fpath.stem, comments, bkeys_sh)
                            if inferred_cid is None:
                                stats_rejection["shelly:unmapped_category"] += 1
                                continue
                            category_id = inferred_cid
                        brand_desc = aligner.identify(top_folder, raw_brand_folder, fpath.stem)
                        if brand_desc is None:
                            stats_rejection["shelly:unknown_brand"] += 1
                            continue
                        real_model = extract_real_model_name(fpath.stem, sub_dirs, comments, brand_desc.name_en, raw_brand_folder)
                        if not real_model:
                            stats_rejection["shelly:generic_model_name"] += 1
                            continue
                        register_candidate(
                            source_name=UPSTREAM_SHELLY_SLUG,
                            source_priority=6,
                            rel_path=f"shelly:{rel}",
                            category_id=category_id,
                            brand_desc=brand_desc,
                            model_name=real_model,
                            buttons=buttons,
                        )

            # --- 7. Optional Source G: irext/database (MIT, explicitly gated by --enable-irext) ---
            irext_cands: list[IrextCandidate] = []
            irext_meta: dict | None = None
            if irext_dir is not None:
                if not enable_irext:
                    stats_rejection["irext:verified_but_not_enabled"] += 1
                else:
                    _irext_db_name, irext_cands, irext_meta = load_irext_candidates(
                        irext_dir, aligner, stats_rejection, stats_scanned, protocol_counter
                    )

            # --- Materialize Deduplicated Candidates into SQLite ---
            new_signals_to_insert: list[tuple[str, int, bytes]] = []
            new_remotes_to_insert: list[tuple[str, int, str, int, str, str, int, str, int]] = []
            new_key_sets_to_insert: list[tuple[str, int, bytes]] = []

            next_os_sig_seq = 1
            reused_signal_refs = 0
            deduped_open_siblings = 0
            cross_source_deduped_groups = 0
            reused_brand_set: set[int] = set()
            used_new_brand_set: set[int] = set()
            per_cat_imported: Counter[int] = Counter()
            open_seq_per_cat_brand: Counter[tuple[int, int]] = Counter()

            def get_or_alloc_signal_id(freq: int, pulses: tuple[int, ...]) -> str:
                nonlocal next_os_sig_seq, reused_signal_refs
                csv_str = ",".join(map(str, pulses))
                key = (freq, csv_str)
                existing_id = signal_lookup.get(key)
                if existing_id is not None:
                    reused_signal_refs += 1
                    return existing_id
                sid = f"OS_{next_os_sig_seq}"
                next_os_sig_seq += 1
                signal_lookup[key] = sid
                new_signals_to_insert.append((sid, freq, zlib.compress(csv_str.encode("utf-8"), level=9)))
                return sid

            def group_sort_key(
                item: tuple[tuple[int, str, frozenset[tuple[str, str, str]]], list[CandidateRemote]],
            ) -> tuple[int, str, int, str, int, str]:
                (cid, _bkey, _sig), members = item
                best_prio = min(m.source_priority for m in members)
                first_member = min(members, key=lambda m: (m.source_priority, m.model_name.lower(), -len(m.buttons), m.rel_path))
                max_btns = max(len(m.buttons) for m in members)
                return (
                    cid,
                    first_member.brand_desc.name_en.lower(),
                    best_prio,
                    first_member.model_name.lower(),
                    0 if best_prio == 0 else -max_btns,
                    first_member.rel_path,
                )

            seen_cat_brand_model_norm: set[tuple[int, str, str]] = set()
            for (cid, _bkey, _sig), members in sorted(grouped_candidates.items(), key=group_sort_key):
                if len(members) > 1:
                    deduped_open_siblings += len(members) - 1
                    if len({m.source_name for m in members}) > 1:
                        cross_source_deduped_groups += 1

                # Prefer priority-0 Flipper member when tied or preserve v8 representative model naming
                members_sorted = sorted(
                    members,
                    key=lambda m: (m.source_priority, -len(m.buttons), len(m.rel_path), m.rel_path),
                )
                rep = max(members, key=lambda m: (-1 if m.source_priority == 0 else 0, len(m.buttons), -len(m.rel_path)))
                distinct_models: list[str] = []
                seen_mnorm: set[str] = set()
                for m in members_sorted:
                    mn = norm_alnum(m.model_name)
                    if mn and mn not in seen_mnorm:
                        seen_mnorm.add(mn)
                        distinct_models.append(m.model_name)
                merged_model_name = (
                    distinct_models[0][:80]
                    if members_sorted[0].source_priority == 0
                    else " / ".join(distinct_models[:3])[:80]
                )
                model_dedup_key = (cid, rep.brand_desc.norm_key, norm_alnum(merged_model_name))
                if members_sorted[0].source_priority > 0 and model_dedup_key in seen_cat_brand_model_norm:
                    deduped_open_siblings += len(members)
                    continue
                seen_cat_brand_model_norm.add(model_dedup_key)

                cat_cn, _cat_en, cat_code = categories_map[cid]
                bidx, is_reused = aligner.materialize(rep.brand_desc, cid)
                if is_reused:
                    reused_brand_set.add(bidx)
                else:
                    used_new_brand_set.add(bidx)

                open_seq_per_cat_brand[(cid, bidx)] += 1
                oseq = open_seq_per_cat_brand[(cid, bidx)]
                max_model_id[(cid, bidx)] += 1
                mid = max_model_id[(cid, bidx)]
                remote_id = f"R_spec_{cat_code}_{bidx}_open_{oseq}"

                key_rows: list[list[object]] = []
                remote_has_dual = False
                remote_has_non_38k = False

                for slot_idx, btn in enumerate(rep.buttons):
                    psid = get_or_alloc_signal_id(btn.primary_freq, btn.primary_pulses)
                    asid = (
                        get_or_alloc_signal_id(btn.alt_freq, btn.alt_pulses)
                        if (btn.alt_freq is not None and btn.alt_pulses is not None)
                        else None
                    )
                    carrier_freq_counter[btn.primary_freq] += 1
                    if btn.primary_freq != 38_000:
                        non_38khz_buttons += 1
                        remote_has_non_38k = True
                    if asid is not None:
                        dual_state_buttons += 1
                        remote_has_dual = True
                    key_rows.append([btn.key_type, btn.key_name, psid, f"0_{slot_idx}", asid])

                if remote_has_dual:
                    dual_state_remotes += 1
                if remote_has_non_38k:
                    non_38khz_remotes += 1

                packed_ks = zlib.compress(
                    json.dumps(key_rows, ensure_ascii=False, separators=(",", ":")).encode("utf-8"),
                    level=9,
                )
                new_remotes_to_insert.append(
                    (
                        remote_id,
                        cid,
                        cat_cn,
                        bidx,
                        rep.brand_desc.name_cn,
                        rep.brand_desc.name_en,
                        mid,
                        merged_model_name,
                        len(key_rows),
                    )
                )
                new_key_sets_to_insert.append((remote_id, 0, packed_ks))
                per_cat_imported[cid] += 1
                per_source_imported[members_sorted[0].source_name] += 1

            active_new_brands = [
                (bidx, *aligner.new_brands[bidx])
                for bidx in sorted(used_new_brand_set)
            ]

            active_sources = [UPSTREAM_FLIPPER_SLUG]
            active_licenses = ["CC0-1.0"]
            meta_rows: list[tuple[str, str]] = [
                ("version", catalog_version),
                ("open_irdb_commit", flipper_sha),
                ("open_irdb_cc0_since", CC0_INTRO_COMMIT),
            ]
            if lirc_sha:
                active_sources.append(UPSTREAM_LIRC_SLUG)
                if "GPL-2.0-or-later" not in active_licenses:
                    active_licenses.append("GPL-2.0-or-later")
                meta_rows.append(("lirc_remotes_commit", lirc_sha))
            if smartir_sha:
                active_sources.append(UPSTREAM_SMARTIR_SLUG)
                if "MIT" not in active_licenses:
                    active_licenses.append("MIT")
                meta_rows.append(("smartir_commit", smartir_sha))
            if smartir_extra_sha:
                meta_rows.append(("smartir_extra_commit", smartir_extra_sha))
            if girr_sha:
                active_sources.append(UPSTREAM_GIRRLIB_SLUG)
                meta_rows.append(("girrlib_commit", girr_sha))
            if flipper_official_sha:
                active_sources.append(UPSTREAM_FLIPPER_OFFICIAL_SLUG)
                if "MIT" not in active_licenses:
                    active_licenses.append("MIT")
                meta_rows.append(("flipper_official_commit", flipper_official_sha))
            if shelly_sha:
                active_sources.append(UPSTREAM_SHELLY_SLUG)
                if "Apache-2.0" not in active_licenses:
                    active_licenses.append("Apache-2.0")
                meta_rows.append(("shelly_ir_commit", shelly_sha))
            if irext_sha and enable_irext:
                active_sources.append(UPSTREAM_IREXT_SLUG)
                if "MIT" not in active_licenses:
                    active_licenses.append("MIT")
                meta_rows.append(("irext_database_commit", irext_sha))

            meta_rows.append(("open_irdb_source", ",".join(active_sources)))
            meta_rows.append(("open_irdb_license", ",".join(active_licenses)))

            with conn:
                conn.executemany(
                    """
                    INSERT INTO brands(brand_idx, global_id, name_cn, name_en, name_tw, pinyin, supported_types_mask)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    active_new_brands,
                )
                conn.executemany(
                    "UPDATE brands SET supported_types_mask = ? WHERE brand_idx = ?",
                    [(mask, bidx) for bidx, mask in sorted(aligner.mask_updates.items())],
                )
                conn.executemany(
                    "INSERT INTO signals(signal_id, frequency, pulses) VALUES (?, ?, ?)",
                    new_signals_to_insert,
                )
                conn.executemany(
                    """
                    INSERT INTO remotes(remote_id, category_id, category_name, brand_idx, brand_cn, brand_en, model_id, model_name, key_count)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    new_remotes_to_insert,
                )
                conn.executemany(
                    "INSERT INTO key_sets(remote_id, legacy, data) VALUES (?, ?, ?)",
                    new_key_sets_to_insert,
                )
                conn.executemany(
                    "INSERT OR REPLACE INTO catalog_metadata(key, value) VALUES (?, ?)",
                    meta_rows,
                )
                conn.execute(
                    "DELETE FROM brands WHERE NOT EXISTS (SELECT 1 FROM remotes r WHERE r.brand_idx = brands.brand_idx)"
                )

            # Promote brands just inserted above so append_incremental_irext_remotes reuses them cleanly.
            promoted_by_norm: dict[str, BrandDescriptor] = {}
            inserted_new_bidxs = {row[0] for row in active_new_brands}
            for nkey, nbidx in aligner.norm_new_to_idx.items():
                if nbidx in inserted_new_bidxs:
                    gid, ncn, nen, ntw, py, mask = aligner.new_brands[nbidx]
                    aligner.existing_brands[nbidx] = (gid, ncn, nen, ntw, py, mask)
                    promoted_by_norm[nkey] = BrandDescriptor(nbidx, f"existing:{nbidx}", ncn, nen, ntw, py)
            if promoted_by_norm:
                for ic in irext_cands:
                    if ic.brand_desc.existing_idx is None and ic.brand_desc.norm_key in promoted_by_norm:
                        ic.brand_desc = promoted_by_norm[ic.brand_desc.norm_key]
            aligner.norm_new_to_idx.clear()
            aligner.new_brands.clear()
            aligner.mask_updates.clear()

            irext_extra_for_backfill: list[tuple[str, int, int, int, str, list[ParsedButtonWaveform]]] = []
            for ic in irext_cands:
                # Only resolve existing brands for backfill without allocating unused brand rows.
                if ic.brand_desc.existing_idx is not None:
                    irext_extra_for_backfill.append(
                        (f"irext:{ic.source_kind}", ic.source_priority, ic.category_id, ic.brand_desc.existing_idx, ic.rel_path, ic.buttons)
                    )
            backfill_report = backfill_existing_remotes(
                conn,
                extra_candidates=irext_extra_for_backfill or None,
                dry_run=False,
                signal_lookup=signal_lookup,
            )
            irext_insert_report = None
            if irext_cands:
                irext_insert_report = append_incremental_irext_remotes(
                    conn, aligner, irext_cands, stats_rejection, signal_lookup=signal_lookup
                )

            conn.execute("VACUUM")

            after_cat_1_11 = conn.execute(
                "SELECT id, name_cn, name_en, code FROM categories WHERE id <= 11 ORDER BY id"
            ).fetchall()
            after_brand_ids = {r[0] for r in conn.execute("SELECT brand_idx FROM brands")}
            if after_cat_1_11 != before_cat_rows:
                raise RuntimeError("Categories 1..11 were unexpectedly modified")
            if not before_referenced_brand_ids.issubset(after_brand_ids):
                raise RuntimeError("Referenced baseline brand_idx set drifted")

            after_remotes_count = conn.execute("SELECT COUNT(*) FROM remotes").fetchone()[0]
            after_signals_count = conn.execute("SELECT COUNT(*) FROM signals").fetchone()[0]
            per_cat_total = {
                str(cid): cnt
                for cid, cnt in conn.execute("SELECT category_id, COUNT(*) FROM remotes GROUP BY category_id ORDER BY category_id")
            }
        finally:
            conn.close()

        check_report = check_database(work_db, expected_version=catalog_version)
        if check_report["status"] != "PASS":
            raise RuntimeError(f"Merged database failed integrity check: {check_report['errors']}")

        size_after = work_db.stat().st_size
        if not dry_run:
            shutil.copy2(work_db, target_db)

    delta_bytes = size_after - size_before
    return {
        "mode": "merge_dry_run" if dry_run else "merge",
        "dry_run": dry_run,
        "status": "PASS",
        "catalog_version": catalog_version,
        "sources": {
            UPSTREAM_FLIPPER_SLUG: {"commit": flipper_sha, "cc0_since": CC0_INTRO_COMMIT, "license": "CC0-1.0"},
            **(
                {UPSTREAM_LIRC_SLUG: {"commit": lirc_sha, "license": "GPL-2.0-or-later"}}
                if lirc_sha else {}
            ),
            **(
                {UPSTREAM_SMARTIR_SLUG: {"commit": smartir_sha, "extra_commit": smartir_extra_sha, "license": "MIT"}}
                if smartir_sha else {}
            ),
            **(
                {UPSTREAM_GIRRLIB_SLUG: {"commit": girr_sha, "license": "CC0-1.0"}}
                if girr_sha else {}
            ),
            **(
                {UPSTREAM_FLIPPER_OFFICIAL_SLUG: {"commit": flipper_official_sha, "license": "MIT"}}
                if flipper_official_sha else {}
            ),
            **(
                {
                    UPSTREAM_SHELLY_SLUG: {
                        "commit": shelly_sha,
                        "license": "Apache-2.0",
                        "notice_excluded_tokens": sorted(shelly_excluded_tokens)[:30],
                        "notice_lines": len(shelly_notice_summary),
                    }
                }
                if shelly_sha else {}
            ),
            **(
                {
                    UPSTREAM_IREXT_SLUG: {
                        "commit": irext_sha,
                        "license": "MIT",
                        "status": "enabled" if enable_irext else "verified_not_enabled",
                        **({"meta": irext_meta, "inserted": irext_insert_report} if irext_meta else {}),
                    }
                }
                if irext_sha else {}
            ),
        },
        "size": {
            "before_bytes": size_before,
            "after_bytes": size_after,
            "after_mib": round(size_after / (1024.0 * 1024.0), 2),
            "delta_bytes": delta_bytes,
            "delta_kib": round(delta_bytes / 1024.0, 2),
            "growth_percent": round((delta_bytes / size_before) * 100.0, 2),
        },
        "counts": {
            "remotes_before": before_remotes_count,
            "remotes_imported": len(new_remotes_to_insert),
            "remotes_after": after_remotes_count,
            "candidates_by_source": dict(per_source_candidates),
            "imported_by_primary_source": dict(per_source_imported),
            "signals_before": before_signals_count,
            "signals_inserted": len(new_signals_to_insert),
            "signals_reused_refs": reused_signal_refs,
            "signals_after": after_signals_count,
            "existing_brands_reused": len(reused_brand_set),
            "existing_brands_mask_updated": len(aligner.mask_updates),
            "new_brands_allocated": len(active_new_brands),
            "new_brand_idx_range": (
                [active_new_brands[0][0], active_new_brands[-1][0]] if active_new_brands else []
            ),
            "deduped_open_siblings": deduped_open_siblings,
            "cross_source_deduped_groups": cross_source_deduped_groups,
        },
        "imported_by_category_id": {str(k): per_cat_imported[k] for k in sorted(per_cat_imported)},
        "total_by_category_id": per_cat_total,
        "signals": {
            "imported_button_carriers_hz": {str(k): v for k, v in carrier_freq_counter.most_common()},
            "non_38khz_buttons": non_38khz_buttons,
            "non_38khz_remotes": non_38khz_remotes,
            "dual_state_buttons": dual_state_buttons,
            "dual_state_remotes": dual_state_remotes,
            "expanded_protocols": dict(protocol_counter.most_common()),
            "skipped_unsupported_protocols": dict(skipped_protocol_counter.most_common()),
        },
        "rejections": dict(stats_rejection.most_common(40)),
        "scanned_by_source": dict(stats_scanned.most_common()),
        "backfill": backfill_report,
    }


def run_backfill_command(
    target_db: Path,
    *,
    baseline_db: Path | None = None,
    irext_dir: Path | None = None,
    enable_irext: bool = False,
    dry_run: bool = False,
    catalog_version: str | None = None,
) -> dict:
    """Run strict two-phase backfill (plus optional incremental IRext) without resetting existing open layer."""
    source_db = baseline_db or target_db
    if not source_db.is_file():
        raise FileNotFoundError(f"Catalog database not found: {source_db}")

    irext_sha = verify_irext_clone(irext_dir) if irext_dir else None
    size_before = source_db.stat().st_size
    with tempfile.TemporaryDirectory() as tmpdir:
        work_db = Path(tmpdir) / "catalog_v1_backfill.db"
        shutil.copy2(source_db, work_db)

        conn = sqlite3.connect(str(work_db))
        try:
            legacy1_cnt_before, legacy1_sha_before = _legacy1_digest(conn)
            stats_rejection: Counter[str] = Counter()
            stats_scanned: Counter[str] = Counter()
            protocol_counter: Counter[str] = Counter()
            irext_meta: dict | None = None
            irext_cands: list[IrextCandidate] = []
            irext_insert_report: dict | None = None
            aligner = BrandAligner(conn)

            if irext_dir is not None and enable_irext:
                _irext_db_name, irext_cands, irext_meta = load_irext_candidates(
                    irext_dir, aligner, stats_rejection, stats_scanned, protocol_counter
                )
            elif irext_dir is not None:
                stats_rejection["irext:verified_but_not_enabled"] += 1

            irext_extra_for_backfill: list[tuple[str, int, int, int, str, list[ParsedButtonWaveform]]] = []
            for ic in irext_cands:
                if ic.brand_desc.existing_idx is not None:
                    irext_extra_for_backfill.append(
                        (f"irext:{ic.source_kind}", ic.source_priority, ic.category_id, ic.brand_desc.existing_idx, ic.rel_path, ic.buttons)
                    )

            # Always apply to the isolated temp copy so we measure exact post-VACUUM DB size safely.
            bf_report = backfill_existing_remotes(
                conn,
                extra_candidates=irext_extra_for_backfill or None,
                dry_run=False,
            )

            existing_open_ids_before = {
                r[0] for r in conn.execute("SELECT remote_id FROM remotes WHERE remote_id LIKE 'R_spec_%_open_%'")
            }
            if irext_cands:
                irext_insert_report = append_incremental_irext_remotes(
                    conn, aligner, irext_cands, stats_rejection
                )
                if irext_sha and irext_insert_report["new_remotes_total"] > 0:
                    existing_meta = dict(conn.execute("SELECT key, value FROM catalog_metadata").fetchall())
                    sources = [x.strip() for x in (existing_meta.get("open_irdb_source") or "").split(",") if x.strip()]
                    if UPSTREAM_IREXT_SLUG not in sources:
                        sources.append(UPSTREAM_IREXT_SLUG)
                    licenses = [x.strip() for x in (existing_meta.get("open_irdb_license") or "").split(",") if x.strip()]
                    if "MIT" not in licenses:
                        licenses.append("MIT")
                    with conn:
                        conn.executemany(
                            "INSERT OR REPLACE INTO catalog_metadata(key, value) VALUES (?, ?)",
                            [
                                ("irext_database_commit", irext_sha),
                                ("open_irdb_source", ",".join(sources)),
                                ("open_irdb_license", ",".join(licenses)),
                            ],
                        )

            if catalog_version is not None:
                with conn:
                    conn.execute(
                        "INSERT OR REPLACE INTO catalog_metadata(key, value) VALUES ('version', ?)",
                        (catalog_version,),
                    )

            legacy1_cnt_after, legacy1_sha_after = _legacy1_digest(conn)
            if legacy1_cnt_after != legacy1_cnt_before or legacy1_sha_after != legacy1_sha_before:
                raise RuntimeError("key_sets(legacy=1) changed unexpectedly during combined backfill")

            # Hard placeholder & duplicate-signal integrity assertions on the final work DB.
            sig_zero_map: dict[str, bool] = {}
            for sid, freq, blob in conn.execute("SELECT signal_id, frequency, pulses FROM signals"):
                ps = [int(x) for x in zlib.decompress(blob).decode("utf-8").split(",") if x]
                sig_zero_map[sid] = is_placeholder_zero_waveform(int(freq), ps)

            bf_zero_code_count = 0
            bf_remotes_with_dup_signals = 0
            for _rid, blob in conn.execute(
                "SELECT remote_id, data FROM key_sets WHERE legacy = 0 AND remote_id NOT LIKE 'R_spec_%_open_%'"
            ):
                rows = json.loads(zlib.decompress(blob).decode("utf-8"))
                bf_sids = [str(r[2]) for r in rows if len(r) >= 4 and str(r[3] or "").startswith("bf_") and r[2]]
                if not bf_sids:
                    continue
                if len(bf_sids) != len(set(bf_sids)):
                    bf_remotes_with_dup_signals += 1
                orig_sids = {str(r[2]) for r in rows if len(r) >= 4 and not str(r[3] or "").startswith("bf_") and r[2]}
                if any(s in orig_sids for s in bf_sids):
                    bf_remotes_with_dup_signals += 1
                bf_zero_code_count += sum(1 for s in bf_sids if sig_zero_map.get(s, False))

            new_irext_zero_code_count = 0
            new_irext_ge3_same_signal = 0
            all_open_ge3_same_signal = 0
            for rid, blob in conn.execute(
                "SELECT remote_id, data FROM key_sets WHERE legacy = 0 AND remote_id LIKE 'R_spec_%_open_%'"
            ):
                rows = json.loads(zlib.decompress(blob).decode("utf-8"))
                sids = [str(r[2]) for r in rows if len(r) >= 3 and r[2]]
                sc = Counter(sids)
                if sc and sc.most_common(1)[0][1] >= 3:
                    all_open_ge3_same_signal += 1
                    if rid not in existing_open_ids_before:
                        new_irext_ge3_same_signal += 1
                if rid not in existing_open_ids_before:
                    new_irext_zero_code_count += sum(1 for s in sids if sig_zero_map.get(s, False))

            quality_assertions = {
                "bf_zero_code_count": bf_zero_code_count,
                "bf_remotes_with_dup_signals": bf_remotes_with_dup_signals,
                "new_irext_zero_code_count": new_irext_zero_code_count,
                "new_irext_remotes_with_ge3_same_signal": new_irext_ge3_same_signal,
                "all_open_remotes_with_ge3_same_signal": all_open_ge3_same_signal,
            }
            if bf_zero_code_count != 0 or bf_remotes_with_dup_signals != 0 or new_irext_zero_code_count != 0 or new_irext_ge3_same_signal != 0:
                raise RuntimeError(f"Placeholder/duplicate quality assertion failed: {quality_assertions}")

            conn.execute("VACUUM")
        finally:
            conn.close()

        expected_ver = catalog_version or TARGET_CATALOG_VERSION
        check_report = check_database(work_db, expected_version=expected_ver)
        size_after = work_db.stat().st_size
        if check_report["status"] != "PASS":
            raise RuntimeError(f"Backfilled database failed integrity check: {check_report['errors']}")

        if not dry_run:
            shutil.copy2(work_db, target_db)

    bf_report["dry_run"] = dry_run
    delta_bytes = size_after - size_before
    return {
        "mode": "backfill_dry_run" if dry_run else "backfill",
        "dry_run": dry_run,
        "status": "PASS",
        "source_db": str(source_db),
        "target_db": str(target_db),
        "size": {
            "before_bytes": size_before,
            "projected_after_bytes": size_after,
            "projected_after_mib": round(size_after / (1024.0 * 1024.0), 2),
            "delta_bytes": delta_bytes,
            "delta_kib": round(delta_bytes / 1024.0, 2),
            "max_db_size_bytes": MAX_DB_SIZE_BYTES,
            "max_db_size_mib": round(MAX_DB_SIZE_BYTES / (1024.0 * 1024.0), 2),
            "within_budget": size_after <= MAX_DB_SIZE_BYTES,
        },
        "backfill": bf_report,
        "quality_assertions": quality_assertions,
        **(
            {
                "irext": {
                    "commit": irext_sha,
                    "license": "MIT",
                    "status": "enabled" if enable_irext else "verified_not_enabled",
                    "meta": irext_meta,
                    "inserted": irext_insert_report,
                    "rejections": dict(stats_rejection.most_common(40)),
                }
            }
            if irext_dir is not None else {}
        ),
        "check_summary": {
            "status": check_report["status"],
            "catalog_version": check_report.get("catalog_version"),
            "total_remotes": check_report.get("total_remotes"),
            "baseline_remotes": check_report.get("baseline_remotes"),
            "open_irdb_remotes": check_report.get("open_irdb_remotes"),
            "open_irdb_by_category_id": check_report.get("open_irdb_by_category_id"),
            "total_brands": check_report.get("total_brands"),
            "total_signals": check_report.get("total_signals"),
            "open_irdb_source": check_report.get("open_irdb_source"),
            "open_irdb_license": check_report.get("open_irdb_license"),
        },
    }


# ---------------------------------------------------------------------------
# Offline Read-Only Verification (--check)
# ---------------------------------------------------------------------------

ALLOWED_OPEN_CATALOG_LICENSES = {"CC0-1.0", "GPL-2.0-or-later", "MIT", "GPL-3.0-or-later", "LGPL-2.1-or-later", "Apache-2.0", "BSD-3-Clause"}


def check_database(db_path: Path, expected_version: str = TARGET_CATALOG_VERSION) -> dict:
    if not db_path.is_file():
        return {"mode": "check", "status": "FAIL", "errors": [{"kind": "missing_db", "path": str(db_path)}]}

    file_size = db_path.stat().st_size
    errors: list[dict] = []
    if file_size > MAX_DB_SIZE_BYTES:
        errors.append({"kind": "db_exceeds_size_budget", "actual_bytes": file_size, "max_bytes": MAX_DB_SIZE_BYTES})

    with contextlib.closing(sqlite3.connect(db_path.as_uri() + "?mode=ro", uri=True)) as conn:
        user_version = conn.execute("PRAGMA user_version").fetchone()[0]
        if user_version != 1:
            errors.append({"kind": "invalid_user_version", "actual": user_version, "expected": 1})

        quick_check = conn.execute("PRAGMA quick_check").fetchone()[0]
        if quick_check != "ok":
            errors.append({"kind": "quick_check_failed", "detail": quick_check})

        meta = dict(conn.execute("SELECT key, value FROM catalog_metadata").fetchall())
        if meta.get("version") != expected_version:
            errors.append({
                "kind": "catalog_version_mismatch",
                "actual": meta.get("version"),
                "expected": expected_version,
            })

        declared_licenses = [x.strip() for x in (meta.get("open_irdb_license") or "").split(",") if x.strip()]
        if not declared_licenses or any(lic not in ALLOWED_OPEN_CATALOG_LICENSES for lic in declared_licenses):
            errors.append({"kind": "invalid_open_irdb_licenses", "actual": meta.get("open_irdb_license")})
        if meta.get("open_irdb_cc0_since") != CC0_INTRO_COMMIT:
            errors.append({"kind": "invalid_cc0_since_commit", "actual": meta.get("open_irdb_cc0_since")})

        baseline_count = conn.execute(
            "SELECT COUNT(*) FROM remotes WHERE remote_id NOT LIKE 'R_spec_%_open_%'"
        ).fetchone()[0]
        if baseline_count != BASELINE_REMOTE_COUNT:
            errors.append({
                "kind": "baseline_remote_count_drifted",
                "actual": baseline_count,
                "expected": BASELINE_REMOTE_COUNT,
            })

        cat_rows = conn.execute("SELECT id, name_cn, name_en, code FROM categories ORDER BY id").fetchall()
        expected_cats = list(BASELINE_CATEGORIES) + list(NEW_CATEGORIES)
        if cat_rows != expected_cats:
            errors.append({"kind": "categories_mismatch", "actual": cat_rows, "expected": expected_cats})

        for cid, _ncn, _nen, code in expected_cats:
            cnt = conn.execute("SELECT COUNT(*) FROM remotes WHERE category_id = ?", (cid,)).fetchone()[0]
            if cnt <= 0:
                errors.append({"kind": "empty_category", "category_id": cid, "code": code})
            if cid >= 12:
                missing_mask = conn.execute(
                    """
                    SELECT DISTINCT r.brand_idx
                    FROM remotes r
                    JOIN brands b ON b.brand_idx = r.brand_idx
                    WHERE r.category_id = ? AND (b.supported_types_mask & (1 << ?)) = 0
                    """,
                    (cid, cid),
                ).fetchall()
                if missing_mask:
                    errors.append({
                        "kind": "missing_brand_type_mask_bit",
                        "category_id": cid,
                        "brand_ids": [r[0] for r in missing_mask],
                    })

        bad_brands = sum(
            1
            for (nen,) in conn.execute("SELECT name_en FROM brands")
            if not (nen and nen.strip()) or HAN_RE.search(nen) or "\u00b7" in nen
        )
        bad_remote_brands = sum(
            1
            for (ben,) in conn.execute("SELECT brand_en FROM remotes")
            if not (ben and ben.strip()) or HAN_RE.search(ben) or "\u00b7" in ben
        )
        if bad_brands or bad_remote_brands:
            errors.append({
                "kind": "invalid_english_brand_names",
                "brands": bad_brands,
                "remotes": bad_remote_brands,
            })

        open_remotes = conn.execute(
            "SELECT remote_id, category_id, brand_idx, brand_en, model_name, key_count "
            "FROM remotes WHERE remote_id LIKE 'R_spec_%_open_%' ORDER BY remote_id"
        ).fetchall()
        if len(open_remotes) < 1000:
            errors.append({"kind": "insufficient_open_irdb_scale", "actual": len(open_remotes), "min_expected": 1000})

        open_carriers: Counter[int] = Counter()
        open_by_cat: Counter[int] = Counter()
        dual_state_keys = 0
        invalid_models: list[tuple[str, str]] = []
        missing_key_sets: list[str] = []
        physical_errors: list[dict] = []

        # Preload all OS_* signals once for fast O(1) validation across thousands of open remotes
        sig_cache: dict[str, tuple[int, tuple[int, ...]]] = {}
        for sid, freq, blob in conn.execute("SELECT signal_id, frequency, pulses FROM signals WHERE signal_id LIKE 'OS_%'"):
            csv_str = zlib.decompress(blob).decode("utf-8")
            ptup = tuple(int(x) for x in csv_str.split(",") if x)
            sig_cache[sid] = (int(freq), ptup)
            if not (MIN_FREQUENCY_HZ <= int(freq) <= MAX_FREQUENCY_HZ):
                physical_errors.append({"signal_id": sid, "reason": "invalid_freq", "freq": freq})
            elif len(ptup) < MIN_PULSES or len(ptup) > MAX_PULSES or any(p <= 0 for p in ptup) or sum(ptup) >= MAX_TOTAL_DURATION_US:
                physical_errors.append({"signal_id": sid, "reason": "invalid_pulses", "len": len(ptup)})

        def resolve_signal(sid: str) -> tuple[int, tuple[int, ...]] | None:
            if sid in sig_cache:
                return sig_cache[sid]
            row = conn.execute("SELECT frequency, pulses FROM signals WHERE signal_id = ?", (sid,)).fetchone()
            if row is None:
                return None
            csv_str = zlib.decompress(row[1]).decode("utf-8")
            val = (int(row[0]), tuple(int(x) for x in csv_str.split(",") if x))
            sig_cache[sid] = val
            return val

        brand_masks = dict(conn.execute("SELECT brand_idx, supported_types_mask FROM brands").fetchall())

        for rid, cid, bidx, _ben, mname, kcnt in open_remotes:
            open_by_cat[cid] += 1
            m = (mname or "").strip()
            if (
                len(m) < 2
                or HAN_RE.search(m)
                or "\u00b7" in m
                or LEGACY_PLACEHOLDER_MODEL_RE.search(m)
                or any(ord(c) < 32 or ord(c) >= 127 for c in m)
            ):
                invalid_models.append((rid, mname or ""))

            if kcnt < MIN_BUTTONS_PER_REMOTE:
                errors.append({"kind": "open_remote_too_few_keys", "remote_id": rid, "key_count": kcnt})

            bmask = brand_masks.get(bidx)
            if bmask is None or (int(bmask) & (1 << cid)) == 0:
                errors.append({"kind": "open_remote_brand_mask_missing", "remote_id": rid, "brand_idx": bidx, "category_id": cid})

            ks_row = conn.execute(
                "SELECT data FROM key_sets WHERE remote_id = ? AND legacy = 0",
                (rid,),
            ).fetchone()
            if ks_row is None:
                missing_key_sets.append(rid)
                continue

            rows = json.loads(zlib.decompress(ks_row[0]).decode("utf-8"))
            if len(rows) != kcnt or not rows:
                errors.append({"kind": "key_count_mismatch", "remote_id": rid, "expected": kcnt, "actual": len(rows)})

            for entry in rows:
                psid = entry[2]
                asid = entry[4] if len(entry) >= 5 else None
                psig = resolve_signal(psid) if psid else None
                if psig is None:
                    errors.append({"kind": "missing_primary_signal", "remote_id": rid, "signal_id": psid})
                    continue
                open_carriers[psig[0]] += 1
                if asid is not None:
                    asig = resolve_signal(asid)
                    if asig is None:
                        errors.append({"kind": "missing_alternate_signal", "remote_id": rid, "signal_id": asid})
                        continue
                    if psig[0] != asig[0] or psig[1] == asig[1] or not (MIN_FREQUENCY_HZ <= psig[0] <= MAX_FREQUENCY_HZ):
                        errors.append({
                            "kind": "invalid_dual_state_signal",
                            "remote_id": rid,
                            "primary_freq": psig[0],
                            "alt_freq": asig[0],
                        })
                    dual_state_keys += 1

        if physical_errors:
            errors.append({"kind": "invalid_os_signals", "samples": physical_errors[:10]})
        if invalid_models:
            errors.append({"kind": "invalid_open_model_names", "samples": invalid_models[:10]})
        if missing_key_sets:
            errors.append({"kind": "missing_open_key_sets", "samples": missing_key_sets[:10]})

        for required_hz in (36_000, 37_000, 40_000):
            if open_carriers[required_hz] <= 0:
                errors.append({"kind": "missing_non_38khz_carrier", "frequency_hz": required_hz})
        if dual_state_keys <= 0:
            errors.append({"kind": "missing_dual_state_toggle_keys"})

        total_remotes = conn.execute("SELECT COUNT(*) FROM remotes").fetchone()[0]
        total_brands = conn.execute("SELECT COUNT(*) FROM brands").fetchone()[0]
        total_signals = conn.execute("SELECT COUNT(*) FROM signals").fetchone()[0]

        orphan_brands = conn.execute(
            "SELECT COUNT(*) FROM brands b WHERE NOT EXISTS (SELECT 1 FROM remotes r WHERE r.brand_idx = b.brand_idx)"
        ).fetchone()[0]
        if orphan_brands > 0:
            errors.append({"kind": "orphan_brands_present", "count": orphan_brands})

        referenced_os_signals: set[str] = set()
        for (ks_blob,) in conn.execute("SELECT data FROM key_sets WHERE legacy = 0"):
            for entry in json.loads(zlib.decompress(ks_blob).decode("utf-8")):
                if len(entry) >= 3 and entry[2] and str(entry[2]).startswith("OS_"):
                    referenced_os_signals.add(str(entry[2]))
                if len(entry) >= 5 and entry[4] and str(entry[4]).startswith("OS_"):
                    referenced_os_signals.add(str(entry[4]))
        all_os_signal_ids = {sid for sid in sig_cache if sid.startswith("OS_")}
        orphaned_os_signals = len(all_os_signal_ids - referenced_os_signals)
        if orphaned_os_signals > 0:
            errors.append({"kind": "orphaned_os_signals_present", "count": orphaned_os_signals})

        misclassified_open: list[tuple[str, int, str, str]] = []
        for rid, cid, _bidx, ben, mname, _kcnt in open_remotes:
            probe_low = f"{ben or ''} {mname or ''}".lower()
            if cid == 13 and (
                (ben or "").strip().lower() in {"dimplex", "whalen furniture"}
                or re.search(r"\b(?:fireplace|bidet)\b", probe_low)
            ):
                misclassified_open.append((rid, cid, ben or "", mname or ""))
            elif re.search(r"\b(?:bidet|vaio|video[\s_-]*conferenc(?:e|ing))\b", probe_low):
                misclassified_open.append((rid, cid, ben or "", mname or ""))
            elif cid == 1 and re.search(r"\breceiver\s*\(\s*av\d+\s*\)", probe_low):
                misclassified_open.append((rid, cid, ben or "", mname or ""))
        if misclassified_open:
            errors.append({"kind": "misclassified_open_remotes", "samples": misclassified_open[:10]})

    return {
        "mode": "check",
        "status": "PASS" if not errors else "FAIL",
        "catalog_version": meta.get("version"),
        "db_size_bytes": file_size,
        "db_size_mib": round(file_size / (1024.0 * 1024.0), 2),
        "open_irdb_source": meta.get("open_irdb_source"),
        "open_irdb_commit": meta.get("open_irdb_commit"),
        "lirc_remotes_commit": meta.get("lirc_remotes_commit"),
        "smartir_commit": meta.get("smartir_commit"),
        "girrlib_commit": meta.get("girrlib_commit"),
        "open_irdb_license": meta.get("open_irdb_license"),
        "total_remotes": total_remotes,
        "baseline_remotes": baseline_count,
        "open_irdb_remotes": len(open_remotes),
        "open_irdb_by_category_id": {str(k): open_by_cat[k] for k in sorted(open_by_cat)},
        "total_brands": total_brands,
        "orphan_brands": orphan_brands,
        "total_signals": total_signals,
        "open_irdb_button_carriers_hz": {str(k): v for k, v in open_carriers.most_common(15)},
        "open_irdb_dual_state_keys": dual_state_keys,
        "errors": errors,
    }


def sanitize_catalog_database(db_path: Path) -> dict:
    """Deterministically remove misclassified open-IRDB entries, reclassify AV receivers, and prune orphans."""
    if not db_path.is_file():
        raise FileNotFoundError(f"Catalog database not found: {db_path}")

    size_before = db_path.stat().st_size
    with tempfile.TemporaryDirectory() as tmpdir:
        work_db = Path(tmpdir) / "catalog_v1_sanitize.db"
        shutil.copy2(db_path, work_db)

        conn = sqlite3.connect(str(work_db))
        try:
            open_rows = conn.execute(
                "SELECT remote_id, category_id, brand_idx, brand_en, model_name "
                "FROM remotes WHERE remote_id LIKE 'R_spec_%_open_%' ORDER BY remote_id"
            ).fetchall()

            to_delete: list[str] = []
            to_reclassify_amp: list[tuple[str, int, str]] = []
            for rid, cid, bidx, ben, mname in open_rows:
                probe_low = f"{ben or ''} {mname or ''}".lower()
                if cid == 13 and (
                    (ben or "").strip().lower() in {"dimplex", "whalen furniture"}
                    or re.search(r"\b(?:fireplace|bidet)\b", probe_low)
                ):
                    to_delete.append(rid)
                elif re.search(r"\b(?:bidet|vaio|video[\s_-]*conferenc(?:e|ing))\b", probe_low):
                    to_delete.append(rid)
                elif cid == 1 and re.search(r"\breceiver\s*\(\s*av\d+\s*\)", probe_low):
                    to_reclassify_amp.append((rid, bidx, mname or ""))

            amp_cat_cn = conn.execute("SELECT name_cn FROM categories WHERE id = 9").fetchone()[0]
            reclassified_ids: list[tuple[str, str]] = []
            with conn:
                if to_delete:
                    conn.executemany("DELETE FROM key_sets WHERE remote_id = ?", [(r,) for r in to_delete])
                    conn.executemany("DELETE FROM remotes WHERE remote_id = ?", [(r,) for r in to_delete])

                for old_rid, bidx, _mname in to_reclassify_amp:
                    existing_amp_rids = [
                        r[0]
                        for r in conn.execute(
                            "SELECT remote_id FROM remotes WHERE remote_id LIKE ?",
                            (f"R_spec_amp_{bidx}_open_%",),
                        )
                    ]
                    max_seq = 0
                    for erid in existing_amp_rids:
                        tail = erid.rsplit("_", 1)[-1]
                        if tail.isdigit():
                            max_seq = max(max_seq, int(tail))
                    next_seq = max_seq + 1
                    new_rid = f"R_spec_amp_{bidx}_open_{next_seq}"
                    max_mid = conn.execute(
                        "SELECT COALESCE(MAX(model_id), 0) FROM remotes WHERE category_id = 9 AND brand_idx = ?",
                        (bidx,),
                    ).fetchone()[0]
                    conn.execute(
                        "UPDATE remotes SET remote_id = ?, category_id = 9, category_name = ?, model_id = ? WHERE remote_id = ?",
                        (new_rid, amp_cat_cn, int(max_mid) + 1, old_rid),
                    )
                    conn.execute(
                        "UPDATE key_sets SET remote_id = ? WHERE remote_id = ?",
                        (new_rid, old_rid),
                    )
                    reclassified_ids.append((old_rid, new_rid))

                # Garbage-collect orphaned key_sets and unreferenced OS_* signals
                conn.execute(
                    "DELETE FROM key_sets WHERE NOT EXISTS (SELECT 1 FROM remotes r WHERE r.remote_id = key_sets.remote_id)"
                )
                referenced_os: set[str] = set()
                for (ks_blob,) in conn.execute("SELECT data FROM key_sets WHERE legacy = 0"):
                    for entry in json.loads(zlib.decompress(ks_blob).decode("utf-8")):
                        if len(entry) >= 3 and entry[2] and str(entry[2]).startswith("OS_"):
                            referenced_os.add(str(entry[2]))
                        if len(entry) >= 5 and entry[4] and str(entry[4]).startswith("OS_"):
                            referenced_os.add(str(entry[4]))
                all_os = {
                    r[0]
                    for r in conn.execute("SELECT signal_id FROM signals WHERE signal_id LIKE 'OS_%'")
                }
                orphan_os = sorted(all_os - referenced_os)
                if orphan_os:
                    conn.executemany("DELETE FROM signals WHERE signal_id = ?", [(sid,) for sid in orphan_os])

                # Prune orphan brands with zero references in remotes
                deleted_orphan_brands = conn.execute(
                    "DELETE FROM brands WHERE NOT EXISTS (SELECT 1 FROM remotes r WHERE r.brand_idx = brands.brand_idx)"
                ).rowcount

                # Synchronize supported_types_mask cleanly for every remaining brand
                brand_masks = conn.execute("SELECT brand_idx, supported_types_mask FROM brands").fetchall()
                brand_cats: dict[int, int] = defaultdict(int)
                for bidx, cid in conn.execute("SELECT DISTINCT brand_idx, category_id FROM remotes"):
                    brand_cats[bidx] |= 1 << int(cid)
                mask_updates: list[tuple[int, int]] = []
                for bidx, old_mask in brand_masks:
                    new_mask = brand_cats.get(bidx, 0) | ((old_mask or 0) & 1)
                    if new_mask != (old_mask or 0):
                        mask_updates.append((new_mask, bidx))
                if mask_updates:
                    conn.executemany(
                        "UPDATE brands SET supported_types_mask = ? WHERE brand_idx = ?",
                        mask_updates,
                    )

            conn.execute("VACUUM")
        finally:
            conn.close()

        report = check_database(work_db)
        if report["status"] != "PASS":
            raise RuntimeError(f"Sanitized database failed integrity check: {report['errors']}")

        shutil.copy2(work_db, db_path)

    size_after = db_path.stat().st_size
    return {
        "mode": "sanitize",
        "status": "PASS",
        "removed_remotes": to_delete,
        "reclassified_remotes": reclassified_ids,
        "removed_os_signals": len(orphan_os),
        "pruned_orphan_brands": deleted_orphan_brands,
        "size_before_bytes": size_before,
        "size_after_bytes": size_after,
        "check": report,
    }


def main(argv: list[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    parser = argparse.ArgumentParser(
        description="Deterministically merge GPL-3.0-compatible open-source IR remotes or verify catalog_v1.db offline."
    )
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="Target catalog_v1.db path.")
    parser.add_argument("--baseline-db", type=Path, default=None, help="Optional clean baseline catalog_v1.db path.")
    parser.add_argument("--irdb-dir", type=Path, default=None, help="Local clone of Lucaslhm/Flipper-IRDB (CC0-1.0).")
    parser.add_argument("--lirc-dir", type=Path, default=None, help="Local clone of official lirc-remotes (GPL-2.0-or-later).")
    parser.add_argument("--smartir-dir", type=Path, default=None, help="Local clone of smartHomeHub/SmartIR (MIT).")
    parser.add_argument("--smartir-extra-dir", type=Path, default=None, help="Optional MIT SmartIR fork directory.")
    parser.add_argument("--girr-dir", type=Path, default=None, help="Local clone of bengtmartensson/GirrLib (CC0-1.0).")
    parser.add_argument("--flipper-official-dir", type=Path, default=None, help="Local clone of flipperdevices/IRDB (MIT).")
    parser.add_argument("--shelly-dir", type=Path, default=None, help="Local clone of allterco/shelly-ir-database (Apache-2.0 + NOTICE filter).")
    parser.add_argument("--irext-dir", type=Path, default=None, help="Local clone of irext/database (MIT, gated by --enable-irext).")
    parser.add_argument("--enable-irext", action="store_true", help="Explicitly enable irext/database ingestion after upstream audit.")
    parser.add_argument("--backfill-only", action="store_true", help="Run strictly two-phase backfill against existing DB without resetting open layer.")
    parser.add_argument("--dry-run", action="store_true", help="Compute changes and projected DB size on an isolated temp copy without writing target DB.")
    parser.add_argument("--report-json", type=Path, default=None, help="Optional path to write full JSON report.")
    parser.add_argument("--catalog-version", type=str, default=None, help="Optional override for catalog_metadata.version (default keeps TARGET_CATALOG_VERSION).")
    parser.add_argument("--check", action="store_true", help="Run read-only offline verification.")
    parser.add_argument(
        "--sanitize",
        action="store_true",
        help="Deterministically remove misclassified open-IRDB entries, reclassify AV receivers, and prune orphan brands.",
    )
    args = parser.parse_args(argv)

    def emit(rep: dict) -> int:
        payload = json.dumps(rep, ensure_ascii=False, indent=2)
        if args.report_json is not None:
            args.report_json.parent.mkdir(parents=True, exist_ok=True)
            args.report_json.write_text(payload + "\n", encoding="utf-8")
        print(payload)
        return 0 if rep.get("status") == "PASS" else 1

    if args.sanitize:
        return emit(sanitize_catalog_database(args.db.resolve()))

    if args.backfill_only:
        return emit(
            run_backfill_command(
                target_db=args.db.resolve(),
                baseline_db=args.baseline_db.resolve() if args.baseline_db else None,
                irext_dir=args.irext_dir.resolve() if args.irext_dir else None,
                enable_irext=args.enable_irext,
                dry_run=args.dry_run,
                catalog_version=args.catalog_version,
            )
        )

    if args.check or args.irdb_dir is None:
        return emit(check_database(args.db, expected_version=args.catalog_version or TARGET_CATALOG_VERSION))

    return emit(
        merge_database(
            irdb_dir=args.irdb_dir.resolve(),
            target_db=args.db.resolve(),
            baseline_db=args.baseline_db.resolve() if args.baseline_db else None,
            lirc_dir=args.lirc_dir.resolve() if args.lirc_dir else None,
            smartir_dir=args.smartir_dir.resolve() if args.smartir_dir else None,
            smartir_extra_dir=args.smartir_extra_dir.resolve() if args.smartir_extra_dir else None,
            girr_dir=args.girr_dir.resolve() if args.girr_dir else None,
            flipper_official_dir=args.flipper_official_dir.resolve() if args.flipper_official_dir else None,
            shelly_dir=args.shelly_dir.resolve() if args.shelly_dir else None,
            irext_dir=args.irext_dir.resolve() if args.irext_dir else None,
            enable_irext=args.enable_irext,
            dry_run=args.dry_run,
            catalog_version=args.catalog_version or TARGET_CATALOG_VERSION,
        )
    )


if __name__ == "__main__":
    raise SystemExit(main())
