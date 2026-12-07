#!/usr/bin/env python3
"""Synthetic fixtures, multinomial L2 logistic fit, held-out temperature and threshold metrics."""
import argparse
import csv
import json
from collections import Counter
from pathlib import Path

import numpy as np

KINDS = 'OTHER TRANSACTION SHIPMENT TRAVEL BILL RIDE FOOD PERSON OTP NEWSLETTER PROMO'.split()


def fixtures(source, output):
    rows = []
    for line in source.read_text().splitlines():
        if not line or line.startswith('#'):
            continue
        kind, split, title, text = line.split('|')
        assert kind in KINDS and split in ('fit', 'cal', 'test')
        # Fill variants with invented values (vary within family; no wording family crosses splits).
        variants = dict.fromkeys((title.format(**v), text.format(**v)) for v in [
            dict(zip(('amount', 'shop', 'name', 'place', 'id', 'n'), a)) for a in zip(
                ['$12.65', '€48.23', '₹840.55', '£7.83', '$108.17', '₹1920.10', '€6.73', '£94.35'],
                ['Aster Finch', 'Copper Quail', 'Pollen Mill', 'Lucent Birch', 'Nectar Loom', 'Iris Jetty', 'Slate Finch', 'Tin Tern'],
                ['Nim Vale', 'Tess Amaranth', 'Jo Larch', 'Mira Finch', 'Tal Saffron', 'Eli Reed', 'Ila Starling', 'Bex Wren'],
                ['North Vellum', 'Garnet Hill', 'Bay Bunting', 'Copper Harbor', 'Alderwick', 'Saffron Pier', 'Bracken End', 'Pollen Quay'],
                ['702513', '430718', '851206', '196325', '902615', '519782', '687380', '124729'],
                [3, 5, 8, 10, 12, 15, 19, 22])])
        rows.extend((split, kind, title, text) for title, text in variants)
    original_kinds = dict(zip('plain receipt shipping travel people otp newsletter promo'.split(),
                              'OTHER TRANSACTION SHIPMENT TRAVEL PERSON OTP NEWSLETTER PROMO'.split()))
    for line in source.with_name('notifications.tsv').read_text().splitlines():
        if line and not line.startswith('#'):
            kind, title, text, variants = line.split('\t')
            rows.extend(('fit', original_kinds[kind], title, text.replace('{}', value, 1))
                        for value in variants.split(';'))
    assert len({(title, text) for _, _, title, text in rows}) == len(rows) >= 600
    print(dict(Counter(split for split, _, _, _ in rows)))
    # Interleave all families during the sequential timing run, not one class at a time.
    order = np.random.default_rng(14207).permutation(len(rows))
    with output.open('w') as out:
        for i in order:
            out.write('\t'.join((str(i), *rows[i])) + '\n')


def softmax(logits):
    expo = np.exp(logits - logits.max(axis=1, keepdims=True))
    return expo / expo.sum(axis=1, keepdims=True)


def fit(vectors, asset):
    rows = list(csv.reader(vectors.open(), delimiter='\t'))
    assert len({r[0] for r in rows}) == len(rows) >= 600
    split = np.array([r[1] for r in rows])
    y = np.array([KINDS.index(r[2]) for r in rows])
    raw = np.array([[float(v) for v in r[4].split(',')] for r in rows])
    assert np.isfinite(raw).all()
    x = np.column_stack((raw, np.ones(len(raw))))
    fit_x, fit_y = x[split == 'fit'], y[split == 'fit']
    label = np.eye(len(KINDS))[fit_y]
    # Balance classes for fixed phrase templates that have fewer value variants.
    sample = 1.0 / np.bincount(fit_y)[fit_y]
    sample = (sample / sample.sum())[:, None]
    w = np.zeros((x.shape[1], len(KINDS)))
    for _ in range(2400):
        dw = fit_x.T @ (sample * (softmax(fit_x @ w) - label))
        dw[:-1] += 0.001 * w[:-1]
        w -= 2 * dw
    cal_x, cal_y = x[split == 'cal'], y[split == 'cal']
    cal_z = cal_x @ w
    temperature = min(np.geomspace(0.1, 10, 401),
                      key=lambda t: -np.log(softmax(cal_z / t)[np.arange(len(cal_y)), cal_y]).mean())
    asset.write_text(f'notification-head-v1\t{x.shape[1]-1}\t{temperature:.8f}\n' +
                     ''.join(kind + '\t' + '\t'.join(f'{v:.8g}' for v in w[:, i]) + '\n'
                             for i, kind in enumerate(KINDS)))
    print(json.dumps(dict(temperature=temperature, dimension=raw.shape[1], splits=dict(Counter(split))), indent=2))


def score(predictions):
    rows = list(csv.reader(predictions.open(), delimiter='\t'))
    assert len({r[0] for r in rows}) == len(rows)
    held = [(r[2], r[4], float(r[5])) for r in rows if r[1] == 'test']
    y, best, confidence = map(np.array, zip(*held))
    predicted = np.where(confidence >= 0.70, best, 'OTHER')
    latency = [float(r[3]) for r in rows]
    def fraction(n, d):
        return float(n / d) if d else None
    def metrics(kind):
        tp = ((y == kind) & (predicted == kind)).sum()
        return dict(n=int((y == kind).sum()), tp=int(tp), predictions=int((predicted == kind).sum()),
                    precision=fraction(tp, (predicted == kind).sum()), recall=fraction(tp, (y == kind).sum()))
    print(json.dumps(dict(n=len(rows), heldout=len(held), abstained=int((confidence < 0.70).sum()),
                          ece=sum(abs((best[m] == y[m]).mean() - confidence[m].mean()) * m.mean()
                                  for lo in np.arange(0, 1, 0.1)
                                  if (m := (confidence >= lo) & (confidence < lo + 0.1 + (lo > .89) * 1e-9)).any()),
                          first_ms=latency[0], p50_ms=np.percentile(latency[1:], 50),
                          p95_ms=np.percentile(latency[1:], 95), max_ms=max(latency),
                          classes={kind: metrics(kind) for kind in KINDS}), indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=('fixtures', 'fit', 'score'))
    parser.add_argument('source', type=Path)
    parser.add_argument('output', type=Path, nargs='?')
    args = parser.parse_args()
    if args.mode == 'score':
        score(args.source)
    elif args.mode == 'fixtures':
        fixtures(args.source, args.output)
    else:
        fit(args.source, args.output)
