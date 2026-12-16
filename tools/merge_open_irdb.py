"""Deterministic open-source IR catalog merger and offline integrity audit for catalog_v1.db.

Merges strictly CC0-1.0 licensed Flipper `.ir` remotes added after commit 2319685 in
`Lucaslhm/Flipper-IRDB` (hard-excluding `_Converted_/`) into `app/src/main/assets/catalog_v1.db`,
preserving all existing `categories` (1..11), `brand_idx`, and `remote_id` entries while:
  - Appending categories 12=purifier, 13=heater, 14=vacuum and updating `brands.supported_types_mask`
  - Preserving exact physical carrier frequencies (40000 Hz SIRC, 36000 Hz RC5/RC5X/RC6,
    37000 Hz Kaseikyo, and raw non-38kHz captures)
  - Storing dual-state RC5/RC5X/RC6 toggle=0 and toggle=1 waveforms via `alternate_signal_id`
  - Extracting clean hardware/remote model names into `remotes.model_name`

Usage:
  python -B tools/merge_open_irdb.py                  # Offline read-only check (same as --check)
  python -B tools/merge_open_irdb.py --check          # Offline read-only check on catalog_v1.db
  python -B tools/merge_open_irdb.py --irdb-dir PATH  # Deterministically merge upstream clone into catalog_v1.db
"""

from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import contextlib
from dataclasses import dataclass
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
import zlib


ROOT = Path(__file__).resolve().parents[1]
DEFAULT_DB = ROOT / "app/src/main/assets/catalog_v1.db"

TARGET_CATALOG_VERSION = "8"
UPSTREAM_REPO_SLUG = "Lucaslhm/Flipper-IRDB"
UPSTREAM_REPO_URL = "https://github.com/Lucaslhm/Flipper-IRDB"
CC0_INTRO_COMMIT = "2319685f2cbf0cd3f809609622cade14d24fb819"
EXPECTED_CC0_LF_SHA256 = "a2010f343487d3f7618affe54f789f5487602331c0a8d03f49e9a7c547cf0499"
BASELINE_MAX_BRAND_IDX = 22791

MIN_FREQUENCY_HZ = 1_000
MAX_FREQUENCY_HZ = 1_000_000
MAX_PULSES = 20_000
MAX_TOTAL_DURATION_US = 2_000_000

DEFAULT_NEC_FREQUENCY_HZ = 38_000
DEFAULT_SAMSUNG32_FREQUENCY_HZ = 38_000
DEFAULT_SIRC_FREQUENCY_HZ = 40_000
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
    "ACs": 2,
    "Fans": 3,
    "Projectors": 4,
    "SuperSonic": 4,
    "Cable_Boxes": 5,
    "DVB-T": 5,
    "TV_Tuner": 5,
    "Blu-Ray": 6,
    "DVD_Players": 6,
    "VCR": 6,
    "Cameras": 7,
    "Videoconferencing": 7,
    "LED_Lighting": 8,
    "Audio_and_Video_Receivers": 9,
    "SoundBars": 9,
    "Speakers": 9,
    "CD_Players": 9,
    "MiniDisc": 9,
    "Streaming_Devices": 11,
    "Multimedia": 11,
    "Air_Purifiers": 12,
    "Heaters": 13,
    "Fireplaces": 13,
    "Vacuum_Cleaners": 14,
}

CURATED_BRAND_ALIASES_TO_IDX: dict[str, int] = {
    "mi": 483,
    "mijia": 483,
    "redmi": 483,
    "xiaomi": 483,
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
    "philips": 49,
    "toshiba": 61,
    "sharp": 56,
    "hitachi": 28,
    "mitsubishi": 42,
    "mitsubishielectric": 164,
    "mitsubishiheavy": 104,
    "daikin": 18,
    "fujitsu": 24,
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
    "bowersandwilkins": 906,
    "bw": 906,
    "bangandolufsen": 12599,
    "bangolufsen": 12599,
    "bo": 12599,
    "edifier": 12492,
    "dyson": 12479,
    "honeywell": 12480,
    "delonghi": 12714,
    "rinnai": 12718,
    "aosmith": 12725,
    "vanward": 12127,
    "epson": 22,
    "benq": 8,
    "optoma": 47,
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
    "teac": 592,
    "nec": 44,
    "acer": 3,
    "asus": 163,
    "dell": 20,
    "hp": 29,
    "huawei": 30,
    "qnap": 1077,
    "directv": 693,
    "directtv": 693,
    "comcast": 690,
    "xfinity": 1575,
    "dish": 542,
    "dishnetwork": 583,
    "sky": 562,
    "skyq": 562,
    "foxtel": 1563,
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
    "shark": ("鲨客", "Shark", "鯊客", "shake"),
    "anker": ("安克", "Anker", "安克", "anke"),
    "eufy": ("悠飞", "Eufy", "悠飛", "youfei"),
    "ugreen": ("绿联", "Ugreen", "綠聯", "lvlian"),
    "roku": ("Roku", "Roku", "Roku", "roku"),
    "fujifilm": ("富士胶片", "Fujifilm", "富士軟片", "fushijiaopian"),
    "vornado": ("沃拿多", "Vornado", "沃拿多", "wonaduo"),
    "lasko": ("Lasko", "Lasko", "Lasko", "lasko"),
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
}

MODEL_TOKEN_TYPO_FIXES: dict[str, str] = {
    "Purifiy": "Purify",
    "purifiy": "purify",
}


# ---------------------------------------------------------------------------
# Protocol Encoders (bit-exact mirror of IrProtocolEncoder.kt)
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
    "vol_up": "VOLUME_UP",
    "vol_plus": "VOLUME_UP",
    "volume_up": "VOLUME_UP",
    "volume_plus": "VOLUME_UP",
    "vol_inc": "VOLUME_UP",
    "vol_dn": "VOLUME_DOWN",
    "vol_down": "VOLUME_DOWN",
    "vol_minus": "VOLUME_DOWN",
    "volume_down": "VOLUME_DOWN",
    "volume_dn": "VOLUME_DOWN",
    "volume_minus": "VOLUME_DOWN",
    "vol_dec": "VOLUME_DOWN",
    "mute": "MUTE",
    "vol_mute": "MUTE",
    "audio_mute": "MUTE",
    "ch_next": "CHANNEL_UP",
    "ch_up": "CHANNEL_UP",
    "ch_plus": "CHANNEL_UP",
    "channel_next": "CHANNEL_UP",
    "channel_up": "CHANNEL_UP",
    "channel_plus": "CHANNEL_UP",
    "prog_up": "CHANNEL_UP",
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
    "prog_down": "CHANNEL_DOWN",
    "pg_down": "CHANNEL_DOWN",
    "page_down": "CHANNEL_DOWN",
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
    "home": "HOME",
    "homepage": "HOME",
    "smart": "HOME",
    "menu": "MENU",
    "main_menu": "MENU",
    "top_menu": "TOP_MENU",
    "popup_menu": "POPUP_MENU",
    "source": "SOURCE",
    "input": "SOURCE",
    "input_source": "SOURCE",
    "av": "SOURCE",
    "av_input": "SOURCE",
    "switchvideomode": "SOURCE",
    "info": "INFO",
    "display": "OSD",
    "osd": "OSD",
    "exit": "EXIT",
    "quit": "EXIT",
    "recall": "RECALL",
    "prev_ch": "RECALL",
    "last": "RECALL",
    "last_ch": "RECALL",
    "play": "PLAY",
    "pause": "PAUSE",
    "play_pause": "PLAY_PAUSE",
    "playpause": "PLAY_PAUSE",
    "stop": "STOP",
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
    "eject": "EJECT",
    "ejectcd": "EJECT",
    "ejectclosecd": "EJECT",
    "open_close": "EJECT",
    "focus_plus": "FOCUS_PLUS",
    "focus_up": "FOCUS_PLUS",
    "focus_in": "FOCUS_PLUS",
    "focus_minus": "FOCUS_MINUS",
    "focus_down": "FOCUS_MINUS",
    "focus_dn": "FOCUS_MINUS",
    "focus_out": "FOCUS_MINUS",
    "zoom_in": "ZOOM_IN",
    "zoom_plus": "ZOOM_IN",
    "zoom_up": "ZOOM_IN",
    "zoom_out": "ZOOM_OUT",
    "zoom_minus": "ZOOM_OUT",
    "zoom_down": "ZOOM_OUT",
    "temp_up": "TEMPERATURE_UP",
    "temp_plus": "TEMPERATURE_UP",
    "temperature_up": "TEMPERATURE_UP",
    "temperature_plus": "TEMPERATURE_UP",
    "heat_up": "TEMPERATURE_UP",
    "temp_down": "TEMPERATURE_DOWN",
    "temp_dn": "TEMPERATURE_DOWN",
    "temp_minus": "TEMPERATURE_DOWN",
    "temperature_down": "TEMPERATURE_DOWN",
    "temperature_minus": "TEMPERATURE_DOWN",
    "heat_down": "TEMPERATURE_DOWN",
    "fan_speed": "FAN_SPEED",
    "speed": "FAN_SPEED",
    "wind_speed": "FAN_SPEED",
    "fan": "FAN_SPEED",
    "airflow": "AIRFLOW",
    "swing": "SWING",
    "h_swing": "HORIZONTAL_SWING",
    "horizontal_swing": "HORIZONTAL_SWING",
    "v_swing": "VERTICAL_SWING",
    "vertical_swing": "VERTICAL_SWING",
    "oscillate": "OSCILLATION",
    "oscillation": "OSCILLATION",
    "osc": "OSCILLATION",
    "rotate": "OSCILLATION",
    "wind_type": "WIND_TYPE",
    "wind_mode": "WIND_TYPE",
    "wind_direction": "WIND_DIRECTION",
    "timer": "TIMER",
    "time": "TIMER",
    "mode": "MODE",
    "light": "LIGHT",
    "lamp": "LIGHT",
    "led": "LIGHT",
    "lights_toggle": "LIGHT",
    "brightness": "BRIGHTNESS",
    "bright": "BRIGHTNESS",
    "sleep": "SLEEP",
    "night": "SLEEP",
    "night_mode": "SLEEP",
    "turbo": "TURBO",
    "boost": "TURBO",
    "max": "TURBO",
    "eco": "ECO",
    "ion": "ION",
    "ionizer": "ION",
    "anion": "ION",
    "plasma": "ION",
    "dry": "DRY",
    "humidify": "HUMIDIFY",
    "humidity": "HUMIDIFY",
    "clean": "CLEAN",
    "auto": "AUTO",
    "auto_clean": "AUTO",
    "lock": "LOCK",
    "child_lock": "LOCK",
    "shutter": "SHUTTER",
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
    "reset": "RESET",
    "pip": "PICTURE_IN_PICTURE",
    "picture_in_picture": "PICTURE_IN_PICTURE",
    "settings": "SETTINGS",
    "setup": "SETTINGS",
    "config": "SETTINGS",
    "favorite": "FAVORITE",
    "favorites": "FAVORITE",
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
    if trimmed == "+10" or trimmed.lower() == "10+":
        return "PLUS_TEN"
    norm = trimmed.lower()
    if norm.endswith("+") or norm.endswith("^"):
        norm = norm[:-1].rstrip() + "_plus"
    elif norm.endswith("-") or norm.endswith("\u2212"):
        norm = norm[:-1].rstrip() + "_minus"
    norm = norm.replace("+", "_plus_").replace("\u2212", "_minus_")
    snake = re.sub(r"[\s_\-./:]+", "_", norm).strip("_")
    for prefix in ("key_", "btn_", "ir_"):
        if snake.startswith(prefix) and len(snake) > len(prefix):
            snake = snake[len(prefix):]
            break
    if snake in SNAKE_BUTTON_ALIASES:
        return SNAKE_BUTTON_ALIASES[snake]
    compact = re.sub(r"[^a-z0-9]+", "", snake)
    return COMPACT_BUTTON_ALIASES.get(compact)


def clean_custom_button_label(raw_label: str) -> str:
    label = re.sub(r"[_\s]+", " ", raw_label.strip()).replace("\u00b7", " ").strip()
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
}

MEANINGLESS_SERIAL_RE = re.compile(
    r"(?i)^(?:config|cfg|code|model|type|ver|version|set|test|remote|unknown|generic|universal|"
    r"default|alt|alternate|new|old|main|sub|ir|device|sample|unit)[_\-\s]*\d*$"
)
PURE_SMALL_INDEX_RE = re.compile(r"^\d{1,2}$")
MODEL_COMMENT_EXPLICIT_RE = re.compile(
    r"(?i)\bmodels?\s*(?:[:#]|is|for)?\s*([A-Za-z0-9][A-Za-z0-9\-+/._\s]{1,36})"
)
ALNUM_MODEL_TOKEN_RE = re.compile(
    r"\b(?:[A-Za-z]{1,8}[\-_]?\d[A-Za-z0-9\-_+/.]{0,16}|\d{2,5}[A-Za-z]{1,8}[A-Za-z0-9\-_]{0,10})\b"
)


def norm_alnum(text: str) -> str:
    return re.sub(r"[^a-z0-9]+", "", (text or "").lower())


def split_camel_model(text: str) -> str:
    return re.sub(r"([a-z]{3,})([A-Z][a-z]{2,})", r"\1 \2", text)


def strip_brand_and_category_affixes(raw: str, brand_tokens: list[str]) -> str:
    cleaned = raw.replace("_", " ").replace("\u00b7", " ").strip(" ._-")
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
        "vacuum", "vaccum", "heater", "fan", "tv", "projector", "soundbar", "infrared", "infrd", "heat"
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
    if MEANINGLESS_SERIAL_RE.match(candidate) or PURE_SMALL_INDEX_RE.match(candidate):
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
    for raw_line in comments[:8]:
        line = re.sub(r"https?://\S+", "", raw_line).strip(" #-*")
        if not line or len(line) > 120:
            continue
        if any(skip in line.lower() for skip in ("captured ", "protocol:", "address:", "turn on/off", "unknown exact", "not created")):
            continue
        m = MODEL_COMMENT_EXPLICIT_RE.search(line)
        if m:
            cand = strip_brand_and_category_affixes(m.group(1).strip(" )]#.,"), brand_tokens)
            if is_meaningful_model_candidate(cand, brand_norms):
                return cand
    found_codes: list[str] = []
    for raw_line in comments[:6]:
        line = re.sub(r"https?://\S+", "", raw_line)
        if any(skip in line.lower() for skip in ("captured ", " by ", "protocol:", "address:", "commit")):
            continue
        for tok in ALNUM_MODEL_TOKEN_RE.findall(line):
            nt = norm_alnum(tok)
            if nt in brand_norms or nt in GENERIC_APPLIANCE_WORDS:
                continue
            if re.match(r"(?i)^(?:202\d|199\d|38khz|40khz|36khz|56khz|v\d+|gen\d+|\d+in|\d+inch|\d+w|\d+cm)$", nt):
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
# Flipper .ir Parser & Waveform Signature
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


def _parse_flipper_hex_le(raw: str) -> int:
    parts = raw.strip().split()
    if len(parts) != 4 or any(not re.fullmatch(r"[0-9a-fA-F]{2}", p) for p in parts):
        raise ValueError(f"Invalid 4-byte hex field: {raw!r}")
    return sum(int(byte_hex, 16) << (8 * idx) for idx, byte_hex in enumerate(parts))


def _validate_and_clean_pulses(freq: int, pulses: list[int]) -> tuple[int, tuple[int, ...]]:
    if not (MIN_FREQUENCY_HZ <= freq <= MAX_FREQUENCY_HZ):
        raise ValueError(f"Frequency out of range: {freq}")
    if any(p <= 0 for p in pulses):
        raise ValueError("Non-positive pulse duration")
    if len(pulses) >= 4 and len(pulses) % 2 == 0:
        pulses = pulses[:-1]
    if not (3 <= len(pulses) <= MAX_PULSES):
        raise ValueError(f"Invalid pulse length: {len(pulses)}")
    if sum(pulses) > MAX_TOTAL_DURATION_US:
        raise ValueError("Total pulse duration exceeds 2s")
    return freq, tuple(pulses)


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

    filetype = header.get("Filetype", "").strip()
    if filetype.lower() not in {"ir signals file", "ir library file"} or header.get("Version") != "1" or not entries:
        return comments, []

    buttons: list[ParsedButtonWaveform] = []
    used_semantic_ids: set[str] = set()
    used_labels: set[str] = set()

    for entry in entries:
        raw_name = entry.get("name", "").strip()
        if not raw_name or len(raw_name) > 100:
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
                    if not (0 <= addr <= 0xFF and 0 <= cmd <= 0xFF):
                        continue
                    primary = encode_nec(addr, cmd, extended=False)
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
                protocol_counter[proto] += 1
            else:
                continue
        except (KeyError, ValueError):
            continue

        if primary is None:
            continue

        bkey = resolve_button_key(raw_name)
        if bkey and bkey in BUTTON_KEY_TO_CATALOG:
            kt, cname = BUTTON_KEY_TO_CATALOG[bkey]
            sem_id = f"BK:{bkey}"
            if sem_id in used_semantic_ids or cname in used_labels:
                custom_lbl = clean_custom_button_label(raw_name)
                if custom_lbl.lower() == cname.lower() or custom_lbl in used_labels:
                    continue
                kt, cname, sem_id = 2003, custom_lbl, f"CUSTOM:{custom_lbl.lower()}"
                if sem_id in used_semantic_ids:
                    continue
        else:
            cname = clean_custom_button_label(raw_name)
            kt = 2003
            sem_id = f"CUSTOM:{cname.lower()}"
            if sem_id in used_semantic_ids or cname in used_labels:
                continue

        used_semantic_ids.add(sem_id)
        used_labels.add(cname)
        buttons.append(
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

    return comments, buttons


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
# Brand Alignment Engine (contiguous allocation without gaps)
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
        text = raw_folder.replace("_and_", " & ").replace("_", " ").replace("+", " & ").strip()
        text = re.sub(r"([a-z]{2,})([A-Z][a-z]{2,})", r"\1 \2", text)
        text = re.sub(r"\s+", " ", text).strip()
        if HAN_RE.search(text) or "\u00b7" in text or not text:
            raise ValueError(f"Invalid English brand name: {raw_folder!r}")
        return text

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
            _, ncn, nen, ntw, py, _ = self.existing_brands[bidx]
            return BrandDescriptor(bidx, f"existing:{bidx}", ncn, nen, ntw, py)

        if nb in self.norm_en_to_candidates:
            bidx = self._pick_best_existing(self.norm_en_to_candidates[nb], inferred_folder)
            _, ncn, nen, ntw, py, _ = self.existing_brands[bidx]
            return BrandDescriptor(bidx, f"existing:{bidx}", ncn, nen, ntw, py)

        if nb in CURATED_NEW_BRAND_METADATA:
            ncn, nen, ntw, py = CURATED_NEW_BRAND_METADATA[nb]
        else:
            nen = self.format_clean_english_brand(inferred_folder)
            ncn = nen
            ntw = nen
            py = re.sub(r"[^a-zA-Z0-9 ]+", " ", nen).lower().strip()
            py = re.sub(r"\s+", " ", py) or nb

        return BrandDescriptor(None, f"new:{nb}", ncn, nen, ntw, py)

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
# Upstream License Verification & Merge Execution
# ---------------------------------------------------------------------------

def verify_upstream_clone(irdb_dir: Path) -> tuple[str, set[str]]:
    lic_path = irdb_dir / "LICENSE"
    if not lic_path.is_file():
        raise RuntimeError(f"Missing LICENSE in upstream directory: {irdb_dir}")
    lf_bytes = lic_path.read_bytes().replace(b"\r\n", b"\n")
    lf_sha256 = hashlib.sha256(lf_bytes).hexdigest()
    text = lf_bytes.decode("utf-8")
    if "CC0 1.0 Universal" not in text or lf_sha256 != EXPECTED_CC0_LF_SHA256:
        raise RuntimeError(f"Unexpected upstream CC0-1.0 LICENSE digest: {lf_sha256}")

    head_sha = subprocess.check_output(
        ["git", "-C", str(irdb_dir), "rev-parse", "HEAD"],
        text=True,
        encoding="utf-8",
    ).strip()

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
        raise RuntimeError("No post-2319685 CC0-covered .ir files found in upstream repository")
    return head_sha, post_cc0_added_files


def reset_previous_open_irdb_layer(conn: sqlite3.Connection) -> None:
    """Strip any prior R_spec_%_open_% rows so re-running merge on catalog_v1.db is idempotent."""
    existing_open = conn.execute(
        "SELECT COUNT(*) FROM remotes WHERE remote_id LIKE 'R_spec_%_open_%'"
    ).fetchone()[0]
    if existing_open == 0:
        return
    with conn:
        conn.execute("DELETE FROM key_sets WHERE remote_id LIKE 'R_spec_%_open_%'")
        conn.execute("DELETE FROM remotes WHERE remote_id LIKE 'R_spec_%_open_%'")
        conn.execute("DELETE FROM signals WHERE signal_id LIKE 'OS_%'")
        conn.execute("DELETE FROM brands WHERE brand_idx > ?", (BASELINE_MAX_BRAND_IDX,))
        conn.execute("DELETE FROM categories WHERE id > 11")
        # Clear bits >= 12 from baseline brand masks; bits 1..11 remain untouched or recomputed
        conn.execute("UPDATE brands SET supported_types_mask = supported_types_mask & ((1 << 12) - 1)")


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


def merge_database(irdb_dir: Path, target_db: Path, baseline_db: Path | None = None) -> dict:
    source_db = baseline_db or target_db
    if not source_db.is_file():
        raise FileNotFoundError(f"Catalog database not found: {source_db}")

    head_sha, post_cc0_files = verify_upstream_clone(irdb_dir)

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
            before_brand_ids = {r[0] for r in conn.execute("SELECT brand_idx FROM brands")}
            before_cat_rows = conn.execute("SELECT id, name_cn, name_en, code FROM categories ORDER BY id").fetchall()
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
            dual_state_buttons = 0
            dual_state_remotes = 0
            non_38khz_buttons = 0
            non_38khz_remotes = 0

            @dataclass
            class CandidateRemote:
                rel_path: str
                category_id: int
                brand_desc: BrandDescriptor
                model_name: str
                buttons: list[ParsedButtonWaveform]
                sig: frozenset[tuple[str, str, str]]

            grouped_candidates: dict[tuple[int, str, frozenset[tuple[str, str, str]]], list[CandidateRemote]] = defaultdict(list)

            all_ir_paths: list[Path] = []
            for root, dirs, files in os.walk(irdb_dir):
                dirs[:] = sorted(d for d in dirs if d not in {".git", ".github", "_Converted_"})
                for fname in sorted(files):
                    if fname.lower().endswith(".ir"):
                        all_ir_paths.append(Path(root) / fname)

            for ir_path in all_ir_paths:
                rel = ir_path.relative_to(irdb_dir).as_posix()
                if any(rel.startswith(pref) for pref in FORBIDDEN_PATH_PREFIXES):
                    stats_rejection["forbidden_path"] += 1
                    continue

                parts = rel.split("/")
                top_folder = parts[0]
                if top_folder not in FOLDER_TO_CATEGORY_ID:
                    stats_rejection["unmapped_non_appliance_folder"] += 1
                    continue

                if rel not in post_cc0_files:
                    stats_rejection["pre_2319685_excluded"] += 1
                    continue

                stats_scanned[top_folder] += 1
                text = ir_path.read_text(encoding="utf-8", errors="replace")

                forbidden_hit = None
                for rule_name, rule_re in FORBIDDEN_CONTENT_PATTERNS:
                    if rule_re.search(text):
                        forbidden_hit = rule_name
                        break
                if forbidden_hit:
                    stats_rejection[f"forbidden_content:{forbidden_hit}"] += 1
                    continue

                category_id = FOLDER_TO_CATEGORY_ID[top_folder]
                raw_brand_folder = parts[1] if len(parts) >= 3 else "_ROOT_"
                sub_dirs = parts[2:-1] if len(parts) > 3 else []

                comments, buttons = parse_flipper_ir_file(text, protocol_counter, skipped_protocol_counter)
                if not buttons:
                    stats_rejection["no_valid_supported_buttons"] += 1
                    continue

                brand_desc = aligner.identify(top_folder, raw_brand_folder, ir_path.stem)
                if brand_desc is None:
                    stats_rejection["unknown_brand"] += 1
                    continue

                real_model = extract_real_model_name(
                    ir_path.stem,
                    sub_dirs,
                    comments,
                    brand_desc.name_en,
                    raw_brand_folder,
                )
                if not real_model:
                    stats_rejection["generic_or_serial_model_name"] += 1
                    continue

                wf_sig = remote_waveform_set_signature(buttons)
                if wf_sig in existing_waveforms[(category_id, brand_desc.norm_key)]:
                    stats_rejection["deduped_against_existing_catalog"] += 1
                    continue

                cand = CandidateRemote(
                    rel_path=rel,
                    category_id=category_id,
                    brand_desc=brand_desc,
                    model_name=real_model,
                    buttons=buttons,
                    sig=wf_sig,
                )
                grouped_candidates[(category_id, brand_desc.norm_key, wf_sig)].append(cand)

            new_signals_to_insert: list[tuple[str, int, bytes]] = []
            new_remotes_to_insert: list[tuple[str, int, str, int, str, str, int, str, int]] = []
            new_key_sets_to_insert: list[tuple[str, int, bytes]] = []

            next_os_sig_seq = 1
            reused_signal_refs = 0
            deduped_open_siblings = 0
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

            for (cid, _bkey, _sig), members in sorted(
                grouped_candidates.items(),
                key=lambda kv: (kv[0][0], kv[1][0].brand_desc.name_en.lower(), kv[1][0].model_name.lower(), kv[1][0].rel_path),
            ):
                if len(members) > 1:
                    deduped_open_siblings += len(members) - 1
                rep = max(members, key=lambda m: (len(m.buttons), -len(m.rel_path)))
                distinct_models: list[str] = []
                seen_mnorm: set[str] = set()
                for m in members:
                    mn = norm_alnum(m.model_name)
                    if mn not in seen_mnorm:
                        seen_mnorm.add(mn)
                        distinct_models.append(m.model_name)
                merged_model_name = " / ".join(distinct_models[:3])[:80]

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

            active_new_brands = [
                (bidx, *aligner.new_brands[bidx])
                for bidx in sorted(used_new_brand_set)
            ]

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
                    [
                        ("version", TARGET_CATALOG_VERSION),
                        ("open_irdb_source", UPSTREAM_REPO_SLUG),
                        ("open_irdb_commit", head_sha),
                        ("open_irdb_cc0_since", CC0_INTRO_COMMIT),
                        ("open_irdb_license", "CC0-1.0"),
                    ],
                )

            conn.execute("VACUUM")

            after_cat_1_11 = conn.execute(
                "SELECT id, name_cn, name_en, code FROM categories WHERE id <= 11 ORDER BY id"
            ).fetchall()
            after_brand_ids = {r[0] for r in conn.execute("SELECT brand_idx FROM brands")}
            if after_cat_1_11 != before_cat_rows:
                raise RuntimeError("Categories 1..11 were unexpectedly modified")
            if not before_brand_ids.issubset(after_brand_ids):
                raise RuntimeError("Existing brand_idx set drifted")

            after_remotes_count = conn.execute("SELECT COUNT(*) FROM remotes").fetchone()[0]
            after_signals_count = conn.execute("SELECT COUNT(*) FROM signals").fetchone()[0]
        finally:
            conn.close()

        check_report = check_database(work_db)
        if check_report["status"] != "PASS":
            raise RuntimeError(f"Merged database failed integrity check: {check_report['errors']}")

        shutil.copy2(work_db, target_db)

    size_after = target_db.stat().st_size
    delta_bytes = size_after - size_before
    return {
        "mode": "merge",
        "status": "PASS",
        "upstream_repository": UPSTREAM_REPO_URL,
        "upstream_commit": head_sha,
        "cc0_since_commit": CC0_INTRO_COMMIT,
        "license": "CC0-1.0",
        "size": {
            "before_bytes": size_before,
            "after_bytes": size_after,
            "delta_bytes": delta_bytes,
            "delta_kib": round(delta_bytes / 1024.0, 2),
            "growth_percent": round((delta_bytes / size_before) * 100.0, 2),
        },
        "counts": {
            "remotes_before": before_remotes_count,
            "remotes_imported": len(new_remotes_to_insert),
            "remotes_after": after_remotes_count,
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
        },
        "imported_by_category_id": {str(k): per_cat_imported[k] for k in sorted(per_cat_imported)},
        "signals": {
            "imported_button_carriers_hz": {str(k): v for k, v in carrier_freq_counter.most_common()},
            "non_38khz_buttons": non_38khz_buttons,
            "non_38khz_remotes": non_38khz_remotes,
            "dual_state_buttons": dual_state_buttons,
            "dual_state_remotes": dual_state_remotes,
            "expanded_protocols": dict(protocol_counter.most_common()),
            "skipped_unsupported_protocols": dict(skipped_protocol_counter.most_common()),
        },
        "rejections": dict(stats_rejection.most_common()),
        "scanned_by_folder": dict(stats_scanned.most_common()),
    }


# ---------------------------------------------------------------------------
# Offline Read-Only Verification (--check)
# ---------------------------------------------------------------------------

def check_database(db_path: Path) -> dict:
    if not db_path.is_file():
        return {"mode": "check", "status": "FAIL", "errors": [{"kind": "missing_db", "path": str(db_path)}]}

    errors: list[dict] = []
    with contextlib.closing(sqlite3.connect(db_path.as_uri() + "?mode=ro", uri=True)) as conn:
        user_version = conn.execute("PRAGMA user_version").fetchone()[0]
        if user_version != 1:
            errors.append({"kind": "invalid_user_version", "actual": user_version, "expected": 1})

        quick_check = conn.execute("PRAGMA quick_check").fetchone()[0]
        if quick_check != "ok":
            errors.append({"kind": "quick_check_failed", "detail": quick_check})

        meta = dict(conn.execute("SELECT key, value FROM catalog_metadata").fetchall())
        if meta.get("version") != TARGET_CATALOG_VERSION:
            errors.append({
                "kind": "catalog_version_mismatch",
                "actual": meta.get("version"),
                "expected": TARGET_CATALOG_VERSION,
            })
        if meta.get("open_irdb_license") != "CC0-1.0":
            errors.append({"kind": "missing_open_irdb_license", "actual": meta.get("open_irdb_license")})
        if meta.get("open_irdb_cc0_since") != CC0_INTRO_COMMIT:
            errors.append({"kind": "invalid_cc0_since_commit", "actual": meta.get("open_irdb_cc0_since")})

        cat_rows = conn.execute("SELECT id, name_cn, name_en, code FROM categories ORDER BY id").fetchall()
        expected_cats = list(BASELINE_CATEGORIES) + list(NEW_CATEGORIES)
        if cat_rows != expected_cats:
            errors.append({"kind": "categories_mismatch", "actual": cat_rows, "expected": expected_cats})

        for cid, _ncn, _nen, code in NEW_CATEGORIES:
            cnt = conn.execute("SELECT COUNT(*) FROM remotes WHERE category_id = ?", (cid,)).fetchone()[0]
            if cnt <= 0:
                errors.append({"kind": "empty_new_category", "category_id": cid, "code": code})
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
        if not open_remotes:
            errors.append({"kind": "no_open_irdb_remotes_found"})

        open_carriers: Counter[int] = Counter()
        dual_state_keys = 0
        invalid_models: list[tuple[str, str]] = []
        missing_key_sets: list[str] = []

        sig_cache: dict[str, tuple[int, str]] = {}

        def resolve_signal(sid: str) -> tuple[int, str] | None:
            if sid in sig_cache:
                return sig_cache[sid]
            row = conn.execute("SELECT frequency, pulses FROM signals WHERE signal_id = ?", (sid,)).fetchone()
            if row is None:
                return None
            val = (int(row[0]), zlib.decompress(row[1]).decode("utf-8"))
            sig_cache[sid] = val
            return val

        for rid, cid, bidx, _ben, mname, kcnt in open_remotes:
            m = (mname or "").strip()
            if (
                len(m) < 2
                or HAN_RE.search(m)
                or "\u00b7" in m
                or LEGACY_PLACEHOLDER_MODEL_RE.search(m)
                or any(ord(c) < 32 or ord(c) >= 127 for c in m)
            ):
                invalid_models.append((rid, mname or ""))

            mask_row = conn.execute(
                "SELECT supported_types_mask FROM brands WHERE brand_idx = ?",
                (bidx,),
            ).fetchone()
            if mask_row is None or (int(mask_row[0]) & (1 << cid)) == 0:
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
                    if psig[0] != 36_000 or asig[0] != 36_000 or psig[1] == asig[1]:
                        errors.append({
                            "kind": "invalid_dual_state_signal",
                            "remote_id": rid,
                            "primary_freq": psig[0],
                            "alt_freq": asig[0],
                        })
                    dual_state_keys += 1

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

    return {
        "mode": "check",
        "status": "PASS" if not errors else "FAIL",
        "catalog_version": meta.get("version"),
        "open_irdb_source": meta.get("open_irdb_source"),
        "open_irdb_commit": meta.get("open_irdb_commit"),
        "open_irdb_license": meta.get("open_irdb_license"),
        "total_remotes": total_remotes,
        "open_irdb_remotes": len(open_remotes),
        "total_brands": total_brands,
        "total_signals": total_signals,
        "open_irdb_button_carriers_hz": {str(k): v for k, v in open_carriers.most_common()},
        "open_irdb_dual_state_keys": dual_state_keys,
        "errors": errors,
    }


def main(argv: list[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")

    parser = argparse.ArgumentParser(
        description="Deterministically merge CC0-1.0 open-source IR remotes or verify catalog_v1.db offline."
    )
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="Target catalog_v1.db path.")
    parser.add_argument("--baseline-db", type=Path, default=None, help="Optional clean baseline catalog_v1.db path.")
    parser.add_argument("--irdb-dir", type=Path, default=None, help="Local clone of Lucaslhm/Flipper-IRDB.")
    parser.add_argument("--check", action="store_true", help="Run read-only offline verification.")
    args = parser.parse_args(argv)

    if args.check or args.irdb_dir is None:
        report = check_database(args.db)
        print(json.dumps(report, ensure_ascii=False, indent=2))
        return 0 if report["status"] == "PASS" else 1

    report = merge_database(args.irdb_dir.resolve(), args.db.resolve(), args.baseline_db)
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
