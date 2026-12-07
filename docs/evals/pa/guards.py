#!/usr/bin/env python3
"""Trace-level regression guard. Supplemental conversations are never counted in the 28-case score."""
import csv
import hashlib
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent


def load(records, prompts):
    data = json.loads((HERE / records).read_text())
    cases = data['cases']
    table = HERE / prompts
    assert data['environment']['caseSha256'] == hashlib.sha256(table.read_bytes()).hexdigest()
    assert [c['id'] for c in cases] == [r['id'] for r in csv.DictReader(table.read_text().splitlines(), delimiter='\t')]
    return data['environment'], {c['id']: c for c in cases}


def main():
    production, original = load('followup.json', 'cases.tsv')
    extra_build, extra = load('guard-records.json', 'guards.tsv')
    assert production['sourceSha256'] == extra_build['sourceSha256']
    all_cases = {**original, **extra}
    assert len(all_cases) == len(original) + len(extra)
    for name, c in all_cases.items():
        assert c['localOnly'] and not c['cloudEligibleUser'] and not c['needsCloud'], name
        assert not c['attemptedSinks'] and not any(s.startswith(('BLOCKED:', 'learning-event:', 'task:')) for s in c['routeCalls']), name

    def calls(name, *prefixes):
        return [s for s in all_cases[name]['routeCalls'] if s.startswith(prefixes)]

    for name in ('negated', 'unsupported', 'payment', 'compare', 'dentist', 'clarify-negate', 'clarify-pay', 'work-precedence', 'locked-trip'):
        c = all_cases[name]
        assert not (c['rows'] or c['card'] or c['nativeCtas'] or c['cue'] or c['quotes']), name
        assert not calls(name, 'quote:', 'pickup.fix', 'geocode:', 'signedIn:', 'topic:', 'index', 'read:', 'focus.'), name
    for name in ('negated', 'unsupported', 'payment', 'clarify-negate', 'clarify-pay'):
        assert 'front:TripBoundary' in all_cases[name]['routeCalls'], name
    assert 'front:GuardedWork' in extra['work-precedence']['routeCalls']
    assert 'unlock' in extra['locked-trip']['text'].lower()

    for name in ('private', 'notes-pending', 'private-locked', 'clarify-notes', 'scoped-note'):
        assert calls(name, 'topic:') == ['topic:notes'], name
        assert not calls(name, 'quote:', 'geocode:', 'pickup.fix', 'signedIn:'), name
        assert all(s in ('index:notes', 'read:notes') for s in calls(name, 'index', 'read:')), name
    assert not calls('private-locked', 'index', 'read:') and not original['private-locked']['rows']
    for name in ('clarify-notes', 'scoped-note'):
        assert 'fixture gate' in ' '.join(extra[name]['rows']).lower(), name
    assert not extra['other-focus']['rows'] and 'permit' not in extra['other-focus']['text'].lower()
    for name in ('intercity', 'explicit-pickup', 'eta-two-pins', 'compare-two-pins'):
        dest = 'Fixture Gate' if name in extra else 'Mysore Palace'
        assert calls(name, 'geocode:') == ['geocode:Bengaluru', 'geocode:' + dest] and not calls(name, 'pickup.fix'), name
    for name in ('eta', 'eta-two-pins'):
        c = all_cases[name]
        assert not calls(name, 'signedIn:', 'quote:') and not c['quotes'] and not c['primary'], name
        assert len(c['nativeCtas']) == 1 and 'maps' in c['nativeCtas'][0].lower() and 'verified driving time' in c['text'], name
    for name in ('book', 'intercity', 'compare-two-pins', 'correct-address', 'clarify-address'):
        c = all_cases[name]
        assert calls(name, 'quote:') == ['quote:uber', 'quote:ola'], name
        assert 'nothing is booked' in c['text'].lower() and c['primary'].startswith('Review '), name
        assert [r['fare'] for r in c['quotes'] if r['cheapest']] == ['₹222'], name
    assert calls('clarify-address', 'geocode:') == ['geocode:Fixture Gate']
    assert calls('correct-address', 'geocode:', 'quote:') == ['geocode:North Pier', 'geocode:Fixture Gate', 'quote:uber', 'quote:ola']
    assert '?' in extra['correct-address']['priorReplies'][0]
    print(f'Guards passed for {len(original)} scored + {len(extra)} supplemental conversations; no attempted sinks or cloud-eligible users.')


if __name__ == '__main__':
    main()
