#!/usr/bin/env python3
"""Summarize the synthetic benchmark's metadata-only TSV. No training or user-data access."""
import csv
import json
import math
import sys
from collections import Counter
from pathlib import Path

CLASSES = ('plain', 'newsletter', 'receipt', 'shipping', 'otp', 'people', 'travel', 'promo')


def percentile(values, fraction):
    values = sorted(values)
    return values[math.ceil(len(values) * fraction) - 1] if values else None


def score(path, budget_ms=3000):
    with Path(path).open() as stream:
        first = stream.readline().strip().split('\t')
        assert first[0] == 'cold_load_ms' and first[2] == 'peak_rss_kib'
        rows = list(csv.DictReader(stream, delimiter='\t'))
    ids, gold, predicted, elapsed, prompt_rates, decode_rates = set(), Counter(), Counter(), [], [], []
    true_positive = Counter()
    abstained = 0
    max_rss = int(first[3])
    for row in rows:
        assert row['id'] not in ids and row['label'] in CLASSES and row['prediction'] in (*CLASSES, 'null')
        ids.add(row['id'])
        label, prediction = row['label'], row['prediction']
        dt = float(row['elapsed_ms'])
        assert dt > 0
        elapsed.append(dt)
        gold[label] += 1
        max_rss = max(max_rss, int(row['peak_rss_kib']))
        if dt > budget_ms or prediction == 'null':
            abstained += 1
            continue
        predicted[prediction] += 1
        if prediction == label:
            true_positive[label] += 1
        prefill_ms = float(row['prefill_ms'])
        generated_ms = float(row['generation_ms'])
        if prefill_ms > 0:
            prompt_rates.append(1000 * (int(row['prompt_tokens']) - int(row['reused_tokens'])) / prefill_ms)
        if generated_ms > 0:
            decode_rates.append(1000 * int(row['generated_tokens']) / generated_ms)
    return {
        'cold_process_load_ms': float(first[1]), 'prewarm_ms': float(first[5]) if len(first) > 5 else None,
        'prewarm_tokens': int(first[7]) if len(first) > 7 else 0, 'peak_rss_mib': max_rss / 1024, 'count': len(rows),
        'abstained': abstained, 'plain_row_coverage': (abstained + predicted['plain']) / len(rows) if rows else None,
        'p50_ms': percentile(elapsed, .50), 'p95_ms': percentile(elapsed, .95),
        'prefill_tokens_per_second_p50_completed': percentile(prompt_rates, .50),
        'generated_tokens_per_second_p50_completed': percentile(decode_rates, .50),
        'classes': {k: {
            'support': gold[k], 'predicted': predicted[k], 'true_positive': true_positive[k],
            'precision': true_positive[k] / predicted[k] if predicted[k] else None,
            'recall_with_abstentions': true_positive[k] / gold[k] if gold[k] else None,
        } for k in CLASSES},
    }


if __name__ == '__main__':
    args = sys.argv[1:]
    print(json.dumps(score(args[0], int(args[1]) if len(args) > 1 else 3000), indent=2))
