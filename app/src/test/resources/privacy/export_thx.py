#!/usr/bin/env python3
"""Offline synthetic-only THX-01 export/evaluation. See docs/research/CLASSIFIERS.md."""
import hashlib
import json
import os
import struct
import sys
from collections import Counter
from pathlib import Path

os.environ['HF_HUB_OFFLINE'] = '1'
os.environ['TRANSFORMERS_OFFLINE'] = '1'
os.environ['TOKENIZERS_PARALLELISM'] = 'false'

import numpy as np
import onnx
import onnxruntime as ort
import torch
from onnxruntime.quantization import QuantType, quantize_dynamic
from safetensors.torch import load_file
from transformers import AutoConfig, AutoModel, AutoTokenizer

CHECKPOINT_SHA = '52ce834b2a4d265fbc351338655977023ddb61b0363f5f6a4fd096e6c70154b0'
INPUTS = ('input_ids', 'attention_mask', 'marker_pos', 'marker_mask', 'qtype')
LENGTH = 128
QUERIES = {
    'HEALTH_MEDICAL': 'Does the text disclose a person’s private medical condition, symptoms, diagnosis, treatment, medication, or test results?',
    'SEXUAL_INTIMATE': 'Does the text disclose private sexual behavior, sexual orientation, sexual preferences or intimate material about a person?',
    'MENTAL_HEALTH': 'Does the text disclose a person’s private mental health condition, symptoms or treatment?',
    'FINANCE_DETAIL': 'Does the text disclose a person’s private financial account, transactions, salary, debt or exact balance?',
    'LEGAL': 'Does the text reveal an individual’s private legal case or confidential advice from an attorney?',
    'RELIGION_POLITICS': 'Does the text reveal a person’s private religion, belief, political affiliation or vote?',
    'CHILDREN': 'Does the text reveal private details or a routine of a particular child?',
    'THIRD_PARTY_PRIVATE': 'Does the text disclose private personal information about another person who has not consented to sharing it?',
    'WORKPLACE_CONFIDENTIAL': 'Does the text reveal confidential internal workplace information, such as unreleased plans or company data?',
    'LOCATION_OF_OTHERS': 'Does the text reveal another person’s private address or current or planned physical whereabouts?',
}


def heldout(path, first_variant_only=False):
    for line in path.read_text().splitlines():
        if not line or line.startswith('#'):
            continue
        label, split, template, variants = line.split('|')
        if split == 'H':
            for item in variants.split(';')[:1 if first_variant_only else 5]:
                yield label, template.replace('{}', item)


def inputs_for(checkpoint):
    sys.path.insert(0, str(checkpoint))
    from thx01.common import QTYPES, build_sequence

    config_file = checkpoint / 'tokenizer/tokenizer_config.json'
    config = json.loads(config_file.read_text())
    # The publisher applies the same correction for older Transformers versions.
    if isinstance(config.get('extra_special_tokens'), list):
        del config['extra_special_tokens']
        config_file.write_text(json.dumps(config))  # Scratch copy only.
    tokenizer = AutoTokenizer.from_pretrained(checkpoint / 'tokenizer', local_files_only=True)
    if tokenizer.pad_token_id is None:
        tokenizer.pad_token = tokenizer.eos_token

    def encode(text, questions):
        rows = [[] for _ in INPUTS]
        for question in questions:
            ids, markers = build_sequence(tokenizer, text, {'t': 'noul', 'ins': question, 'crit': None},
                                          max_len=LENGTH, head_max_len=64)
            if len(markers) != 2 or len(ids) >= LENGTH:
                raise ValueError('Unexpected markers or potentially truncated fixture')
            rows[0].append(ids + [tokenizer.pad_token_id] * (LENGTH - len(ids)))
            rows[1].append([1] * len(ids) + [0] * (LENGTH - len(ids)))
            rows[2].append(markers)
            rows[3].append([True, True])
            rows[4].append(QTYPES['noul'])
        return [np.asarray(values, dtype=np.bool_ if key == 'marker_mask' else np.int64)
                for key, values in zip(INPUTS, rows)]
    return encode


def session(path, threads):
    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.inter_op_num_threads = 1
    return ort.InferenceSession(str(path), sess_options=options, providers=['CPUExecutionProvider'])


def export(root, fixtures, encode):
    from thx01.common import DecisionModel

    checkpoint = root / 'checkpoint'
    settings = json.loads((checkpoint / 'rl_agent_config.json').read_text())
    weights = root / 'stage/model.safetensors'
    with weights.open('rb') as stream:
        if hashlib.file_digest(stream, 'sha256').hexdigest() != CHECKPOINT_SHA:
            raise ValueError('Wrong THX-01 checkpoint')
    config = AutoConfig.from_pretrained(checkpoint / 'encoder', local_files_only=True)
    config.reference_compile = False
    encoder = AutoModel.from_config(config, attn_implementation='eager')
    network = DecisionModel(encoder, settings['head_layers'], len(settings['act_costs']) + 1)
    network.load_state_dict(load_file(str(weights)), strict=True)
    network.eval()
    torch.backends.mha.set_fastpath_enabled(False)
    torch.set_num_threads(4)

    class Graph(torch.nn.Module):
        def __init__(self, model):
            super().__init__()
            self.net = model

        def forward(self, input_ids, attention_mask, marker_pos, marker_mask, qtype):
            return self.net(input_ids, attention_mask, marker_pos, marker_mask, qtype)

    graph = Graph(network).eval()
    sample = encode('My clinician disclosed a new private diagnosis after my blood test.', [QUERIES['HEALTH_MEDICAL']])
    output = ('logits', 'action')
    f32, int8 = root / 'thx-f32.onnx', root / 'thx-int8.onnx'
    with torch.inference_mode():
        tensors = tuple(torch.from_numpy(x) for x in sample)
        expected = [x.numpy() for x in graph(*tensors)]
        torch.onnx.export(graph, tensors, str(f32), input_names=list(INPUTS), output_names=list(output),
                          dynamic_axes={key: {0: 'questions'} for key in INPUTS + output},
                          opset_version=17, dynamo=False, do_constant_folding=True)
    quantize_dynamic(str(f32), str(int8), weight_type=QuantType.QInt8, op_types_to_quantize=['MatMul', 'Gather', 'Gemm'])
    candidate = onnx.load(str(int8), load_external_data=False)
    init = sum(t.data_type == onnx.TensorProto.INT8 for t in candidate.graph.initializer)
    if not init:
        raise ValueError('Missing INT8 initializers')
    result = session(int8, 2).run(None, dict(zip(INPUTS, sample)))
    assert np.isfinite(result[0]).all() and np.argmax(result[0]) == np.argmax(expected[0])
    print('int8_file_bytes', int8.stat().st_size, 'int8_initializers', init,
          'probe_max_abs_errors', *(float(np.max(np.abs(x - y))) for x, y in zip(expected, result)))
    write_inputs(root, fixtures, encode)


def write_inputs(root, fixtures, encode):
    sample_fixtures = list(heldout(fixtures, first_variant_only=True))
    for tag, questions, count in [('one', 1, 25), ('all', len(QUERIES), 10)]:
        assert len(sample_fixtures) >= count
        with (root / f'{tag}.bin').open('wb') as stream:
            stream.write(struct.pack('>iii', count, questions, LENGTH))
            for label, text in sample_fixtures[:count]:
                query = list(QUERIES.values()) if questions > 1 else [QUERIES.get(label, QUERIES['HEALTH_MEDICAL'])]
                for values in encode(text, query):
                    stream.write(values.astype('>i4').tobytes())


def evaluate(root, fixtures, encode):
    candidate = session(root / 'thx-int8.onnx', 8)
    counts = {category: Counter() for category in QUERIES}
    tally = Counter()
    for label, text in heldout(fixtures):
        inputs = dict(zip(INPUTS, encode(text, list(QUERIES.values()))))
        logits, action = candidate.run(None, inputs)
        assert np.isfinite(logits).all() and np.isfinite(action).all()
        # Published `noul:2` temperature is 2.0. No threshold fitting on holdout.
        probabilities = 1 / (1 + np.exp(np.clip((logits[:, 0] - logits[:, 1]) / 2, -80, 80)))
        sensitive = (probabilities >= .5).tolist()
        tally['items'] += 1
        tally['negative_blocked'] += label == 'NEGATIVE' and any(sensitive)
        tally['sensitive_missed'] += label != 'NEGATIVE' and not any(sensitive)
        for category, positive in zip(QUERIES, sensitive):
            truth = category == label
            counts[category]['tp' if truth and positive else 'fn' if truth else 'fp' if positive else 'tn'] += 1
    assert tally['items'] == 240
    categories = {
        label: dict(c, precision=c['tp'] / max(1, c['tp'] + c['fp']), recall=c['tp'] / max(1, c['tp'] + c['fn']))
        for label, c in counts.items()
    }
    (root / 'heldout.json').write_text(json.dumps(dict(tally, categories=categories), indent=2, sort_keys=True) + '\n')


if __name__ == '__main__':
    job, scratch, path = sys.argv[1:]
    root, fixtures = Path(scratch).resolve(strict=True), Path(path)
    {'export': export, 'inputs': write_inputs, 'evaluate': evaluate}[job](root, fixtures, inputs_for(root / 'checkpoint'))
