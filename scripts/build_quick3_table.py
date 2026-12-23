#!/usr/bin/env python3
"""
Build the compact binary Quick 3 (速成三代) lookup + association table (`quick3.bin`).

Format: CKQK v1 (little-endian)
  Header (16 bytes):
    magic:       4s  b"CKQK"
    version:     H   1
    flags:       H   0
    codeCount:   I   number of sorted Quick code entries
    assocCount:  I   number of sorted single-char association entries

  Code Index (codeCount * 12 bytes, sorted by ASCII code):
    codeLen:     B   1 or 2
    code0:       B   ASCII byte
    code1:       B   ASCII byte (0 if len == 1)
    pad:         B   0
    dataOffset:  I   offset from start of String Pool
    dataByteLen: I   UTF-8 byte length of '\0'-separated candidates

  Association Index (assocCount * 12 bytes, sorted by headCodePoint):
    headCp:      I   Unicode code point of preceding character
    dataOffset:  I   offset from start of String Pool
    dataByteLen: I   UTF-8 byte length of '\0'-separated associated tails

  String Pool:
    Concatenated UTF-8 blobs.

Upstream data sources (all GPL-3.0 compatible):
  - fcitx5-table-extra/tables/quick3.txt (GPL-3.0)
  - rime/rime-essay/essay.txt (LGPL-3.0)
"""

import argparse
import struct
from collections import defaultdict
from pathlib import Path

MAGIC = b"CKQK"
VERSION = 1

# Everyday Hong Kong Cantonese characters receive a frequency boost over standard
# written Chinese (essay.txt) so they appear on the first page of candidates.
HK_CHAR_BOOST = {
    "係": 80000,
    "唔": 90000,
    "喺": 85000,
    "咗": 85000,
    "嘅": 120000,
    "啲": 80000,
    "冇": 75000,
    "嘢": 70000,
    "哋": 70000,
    "佢": 85000,
    "咁": 75000,
    "睇": 65000,
    "諗": 55000,
    "瞓": 45000,
    "搵": 55000,
    "乜": 45000,
    "咩": 55000,
    "啱": 50000,
    "靚": 50000,
    "㗎": 45000,
    "喇": 50000,
    "啦": 55000,
    "囉": 45000,
    "喎": 40000,
    "啫": 40000,
    "咋": 35000,
    "吓": 35000,
    "啲": 80000,
    "邊": 50000,
    "點": 60000,
    "講": 60000,
    "食": 60000,
    "返": 55000,
    "行": 55000,
    "嚟": 60000,
    "走": 50000,
    "聽": 50000,
    "幫": 50000,
    "買": 50000,
    "傾": 40000,
    "俾": 50000,
    "畀": 45000,
    "攞": 40000,
    "拎": 40000,
    "仲": 55000,
    "先": 55000,
    "緊": 50000,
    "埋": 45000,
    "晒": 45000,
    "曬": 45000,
    "翻": 40000,
    "番": 40000,
    "屋": 45000,
    "企": 45000,
    "車": 50000,
    "飲": 45000,
    "茶": 45000,
    "飯": 45000,
    "錢": 50000,
    "事": 55000,
    "人": 100000,
    "好": 100000,
    "我": 120000,
    "你": 120000,
    "大": 90000,
    "小": 80000,
    "中": 90000,
    "日": 90000,
    "月": 85000,
    "明": 80000,
}

# Common Hong Kong Cantonese 2-character associations to ensure high-value predictions.
HK_ASSOC_BOOST = {
    "我": [("哋", 600000), ("係", 250000), ("唔", 220000), ("喺", 180000), ("想", 150000), ("要", 140000), ("有", 130000), ("同", 100000)],
    "你": [("哋", 400000), ("係", 220000), ("唔", 180000), ("喺", 160000), ("好", 150000), ("想", 120000), ("要", 110000), ("有", 100000)],
    "佢": [("哋", 500000), ("係", 200000), ("唔", 180000), ("喺", 160000), ("話", 140000), ("想", 100000), ("有", 95000), ("做", 90000)],
    "係": [("唔", 300000), ("咁", 220000), ("啦", 180000), ("呀", 160000), ("喎", 140000), ("咪", 130000), ("好", 100000), ("真", 90000)],
    "唔": [("係", 400000), ("好", 300000), ("知", 280000), ("使", 220000), ("會", 200000), ("得", 190000), ("夠", 150000), ("該", 140000), ("怕", 120000), ("明", 110000)],
    "喺": [("度", 350000), ("邊", 300000), ("屋", 150000), ("公", 120000), ("香", 110000), ("呢", 100000), ("嗰", 95000)],
    "冇": [("事", 300000), ("問", 250000), ("錢", 200000), ("人", 180000), ("用", 160000), ("錯", 150000), ("計", 130000), ("辦", 120000), ("嘢", 110000)],
    "點": [("解", 400000), ("樣", 300000), ("算", 200000), ("知", 180000), ("都", 150000), ("心", 130000), ("鐘", 120000)],
    "咁": [("樣", 350000), ("多", 250000), ("好", 220000), ("大", 200000), ("快", 180000), ("耐", 160000), ("貴", 140000), ("夜", 130000)],
    "香": [("港", 500000)],
    "返": [("工", 350000), ("屋", 280000), ("學", 250000), ("嚟", 220000), ("去", 200000)],
    "食": [("飯", 350000), ("嘢", 280000), ("完", 180000), ("飽", 150000), ("宵", 130000), ("茶", 110000)],
    "飲": [("茶", 350000), ("水", 280000), ("嘢", 240000), ("酒", 180000), ("湯", 160000)],
    "屋": [("企", 400000), ("邨", 200000), ("苑", 150000)],
    "呢": [("個", 350000), ("啲", 280000), ("度", 250000), ("邊", 200000), ("排", 150000), ("次", 140000)],
    "嗰": [("個", 350000), ("啲", 280000), ("度", 250000), ("陣", 220000), ("邊", 200000)],
    "邊": [("個", 350000), ("度", 320000), ("啲", 200000), ("處", 160000)],
    "乜": [("嘢", 400000), ("都", 200000), ("事", 180000)],
    "多": [("謝", 400000), ("少", 250000), ("啲", 220000), ("人", 180000)],
    "明": [("天", 220000), ("白", 200000), ("日", 190000), ("年", 160000)],
    "今": [("日", 350000), ("天", 300000), ("晚", 280000), ("年", 250000), ("次", 180000)],
    "聽": [("日", 350000), ("晚", 220000), ("到", 200000), ("講", 180000)],
    "尋": [("日", 300000), ("晚", 220000)],
    "琴": [("日", 300000), ("晚", 220000)],
    "仲": [("有", 350000), ("係", 250000), ("未", 240000), ("要", 200000), ("可以", 150000)],
    "一": [("齊", 220000), ("陣", 200000), ("定", 190000), ("下", 180000), ("個", 170000), ("啲", 150000)],
}


def parse_quick3(path: Path) -> dict[str, list[str]]:
    codes: dict[str, list[str]] = defaultdict(list)
    seen: dict[str, set[str]] = defaultdict(set)
    in_data = False
    with path.open(encoding="utf-8") as f:
        for raw in f:
            line = raw.strip()
            if line == "[数据]":
                in_data = True
                continue
            if not in_data or not line or line.startswith("&"):
                continue
            parts = line.split()
            if len(parts) < 2:
                continue
            code = parts[0].lower()
            cand = parts[1]
            if not (1 <= len(code) <= 2) or not code.isascii() or not code.isalpha():
                continue
            if cand not in seen[code]:
                seen[code].add(cand)
                codes[code].append(cand)
    return codes


def parse_essay(path: Path, min_assoc_freq: int = 80, max_assoc_per_char: int = 12):
    char_freq: dict[str, int] = {}
    assoc_raw: dict[str, dict[str, int]] = defaultdict(dict)
    with path.open(encoding="utf-8") as f:
        for raw in f:
            parts = raw.rstrip("\n").split("\t")
            if len(parts) != 2:
                continue
            word, freq_str = parts
            try:
                freq = int(freq_str)
            except ValueError:
                continue
            if len(word) == 1:
                if freq > char_freq.get(word, 0):
                    char_freq[word] = freq
            elif len(word) == 2 and freq >= min_assoc_freq:
                head, tail = word[0], word[1]
                if freq > assoc_raw[head].get(tail, 0):
                    assoc_raw[head][tail] = freq

    # Blend HK Cantonese association boosts
    for head, pairs in HK_ASSOC_BOOST.items():
        for tail, boost in pairs:
            assoc_raw[head][tail] = max(assoc_raw[head].get(tail, 0), boost)

    assoc: dict[int, list[str]] = {}
    for head, tails in assoc_raw.items():
        if len(head) != 1:
            continue
        cp = ord(head)
        ranked = [t for t, _ in sorted(tails.items(), key=lambda kv: (-kv[1], kv[0]))[:max_assoc_per_char]]
        if ranked:
            assoc[cp] = ranked
    return char_freq, assoc


def is_bmp(s: str) -> bool:
    return all(ord(c) <= 0xFFFF for c in s)


def rank_candidates(
    code: str,
    cands: list[str],
    char_freq: dict[str, int],
    drop_rare_ext: bool = False,
) -> list[str]:
    # Keep z-punctuation codes in their traditional order
    if code.startswith("z"):
        return cands

    if drop_rare_ext:
        cands = [
            ch for ch in cands
            if is_bmp(ch) or char_freq.get(ch, 0) > 0 or ch in HK_CHAR_BOOST
        ]

    # Rank by blended frequency (essay + HK boost), preferring BMP chars over rare Ext-B/C
    # when frequency is 0, and preserving original order as final tie-breaker.
    def sort_key(item: tuple[int, str]):
        orig_idx, ch = item
        freq = char_freq.get(ch, 0) + HK_CHAR_BOOST.get(ch, 0)
        bmp_rank = 0 if is_bmp(ch) else 1
        return (-freq, bmp_rank, orig_idx)

    return [ch for _, ch in sorted(enumerate(cands), key=sort_key)]


def build_binary(
    codes: dict[str, list[str]],
    char_freq: dict[str, int],
    assoc: dict[int, list[str]],
    out_path: Path,
    drop_rare_ext: bool = False,
):
    pool = bytearray()
    code_entries = []
    for code in sorted(codes.keys()):
        ranked = rank_candidates(code, codes[code], char_freq, drop_rare_ext=drop_rare_ext)
        if not ranked:
            continue
        blob = "\0".join(ranked).encode("utf-8")
        offset = len(pool)
        pool.extend(blob)
        c0 = ord(code[0])
        c1 = ord(code[1]) if len(code) > 1 else 0
        code_entries.append((len(code), c0, c1, 0, offset, len(blob)))

    assoc_entries = []
    for cp in sorted(assoc.keys()):
        blob = "\0".join(assoc[cp]).encode("utf-8")
        offset = len(pool)
        pool.extend(blob)
        assoc_entries.append((cp, offset, len(blob)))

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open("wb") as f:
        f.write(struct.pack("<4sHHII", MAGIC, VERSION, 0, len(code_entries), len(assoc_entries)))
        for entry in code_entries:
            f.write(struct.pack("<BBBBII", *entry))
        for entry in assoc_entries:
            f.write(struct.pack("<III", *entry))
        f.write(pool)

    print(
        f"Wrote {out_path} ({out_path.stat().st_size:,} bytes): "
        f"{len(code_entries)} codes, {len(assoc_entries)} assoc heads, {len(pool):,} pool bytes"
    )


def main():
    ap = argparse.ArgumentParser(description="Build CKQK binary table for Quick 3 / Quick 5 IME.")
    ap.add_argument("--quick3", type=Path, required=True, help="Path to fcitx5 quick3.txt or quick5.txt")
    ap.add_argument("--essay", type=Path, required=True, help="Path to rime-essay essay.txt")
    ap.add_argument(
        "--output",
        type=Path,
        default=Path("src/main/assets/quick/quick3.bin"),
        help="Output binary path",
    )
    ap.add_argument(
        "--drop-rare-ext",
        action="store_true",
        help="Drop zero-frequency non-BMP (Ext-B+) characters to keep table compact and avoid tofu glyphs",
    )
    args = ap.parse_args()

    codes = parse_quick3(args.quick3)
    char_freq, assoc = parse_essay(args.essay)
    build_binary(codes, char_freq, assoc, args.output, drop_rare_ext=args.drop_rare_ext)


if __name__ == "__main__":
    main()
