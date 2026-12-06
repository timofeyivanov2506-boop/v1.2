#!/usr/bin/env python3
"""Compare paired ASR measurements from an Android device. No dependencies."""
import argparse
import json
import math
import re
import statistics
import unicodedata
from pathlib import Path


def tokens(text):
    return re.findall(r'[^\W_]+', unicodedata.normalize('NFC', text).casefold().replace('ё', 'е'))


def distance(a, b):
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        row = [i]
        for j, y in enumerate(b, 1):
            row.append(min(prev[j] + 1, row[-1] + 1, prev[j - 1] + (x != y)))
        prev = row
    return prev[-1]


def positive(record, key, allow_zero=False):
    value = record[key]
    if type(value) not in (int, float) or not math.isfinite(value) or value < 0 or (not allow_zero and value == 0):
        raise ValueError(f'Invalid {key}: {value!r}')
    return value


def score(data):
    variants, clips = data['variants'], data['clips']
    if not isinstance(variants, list) or len(variants) < 2 or any(not isinstance(x, str) or not x.strip() for x in variants) or len(set(variants)) != len(variants):
        raise ValueError('List two or more distinct ASR variants')
    device = data['device']
    if not isinstance(device, str) or not device.strip():
        raise ValueError('Identify the Android device')
    if not 5 <= len(clips) <= 10:
        raise ValueError('Use 5 to 10 real clips with reference transcripts')
    seen = set()
    totals = {v: [] for v in variants}
    results = []
    for clip in clips:
        clip_id = clip['id']
        if not isinstance(clip_id, str) or not clip_id.strip() or clip_id in seen:
            raise ValueError(f'Missing or repeated clip ID: {clip_id!r}')
        seen.add(clip_id)
        ref = tokens(clip['reference'])
        duration = positive(clip, 'duration_sec')
        runs = clip['runs']
        if not ref or set(runs) != set(variants):
            raise ValueError(f'{clip_id}: missing reference words or paired variants')
        rows = {}
        for variant in variants:
            run = runs[variant]
            errors = distance(ref, tokens(run['transcript']))
            elapsed = positive(run, 'wall_sec')
            row = dict(errors=errors, wer_percent=round(100 * errors / len(ref), 2), wall_sec=elapsed,
                       realtime_factor=round(elapsed / duration, 3), peak_pss_mib=positive(run, 'peak_pss_mib'),
                       cpu_sec=positive(run, 'cpu_sec', allow_zero=True))
            totals[variant].append(row)
            rows[variant] = row
        results.append(dict(id=clip_id, reference_words=len(ref), runs=rows))
    words = sum(c['reference_words'] for c in results)
    return dict(device=device, clips=results, summary={v: dict(
        corpus_wer_percent=round(100 * sum(r['errors'] for r in rr) / words, 2),
        median_realtime_factor=round(statistics.median(r['realtime_factor'] for r in rr), 3),
        total_wall_sec=round(sum(r['wall_sec'] for r in rr), 3),
        total_cpu_sec=round(sum(r['cpu_sec'] for r in rr), 3),
        peak_pss_mib=max(r['peak_pss_mib'] for r in rr)) for v, rr in totals.items()})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('measurements', type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(score(json.loads(args.measurements.read_text(encoding='utf-8'))), ensure_ascii=False, indent=2, allow_nan=False))
    except (OSError, ValueError, KeyError, TypeError) as exc:
        parser.error(str(exc))


if __name__ == '__main__':
    main()
