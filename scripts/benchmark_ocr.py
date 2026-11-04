#!/usr/bin/env python3
"""Compare bilingual Tesseract configurations against manually transcribed page images."""
import argparse
import json
import re
import subprocess
import time
import unicodedata
from pathlib import Path


def distance(reference, actual):
    previous = list(range(len(actual) + 1))
    for i, expected in enumerate(reference, 1):
        current = [i]
        for j, observed in enumerate(actual, 1):
            current.append(min(current[-1] + 1, previous[j] + 1,
                               previous[j - 1] + (expected != observed)))
        previous = current
    return previous[-1]


def normalize(text):
    return ' '.join(unicodedata.normalize('NFC', text).split())


def rates(reference, actual):
    reference, actual = normalize(reference), normalize(actual)
    def cer(expected, observed):
        return distance(expected, observed) / len(expected) if expected else None
    nep = lambda text: ''.join(c for c in text if '\u0900' <= c <= '\u097f')
    eng = lambda text: ''.join(c for c in text if c.isascii() and c.isalpha())
    return {'cer': cer(reference, actual),
            'wer': distance(reference.split(), actual.split()) / len(reference.split()) if reference else None,
            'nepali_cer': cer(nep(reference), nep(actual)),
            'english_cer': cer(eng(reference), eng(actual))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('--models', type=Path, default=Path(__file__).resolve().parents[1] / 'ocr-models/tessdata_best')
    parser.add_argument('--output', type=Path, default=Path('ocr-benchmark.json'))
    parser.add_argument('--psm', type=int, nargs='+', default=[1, 3, 6])
    parser.add_argument('--languages', nargs='+', default=['nep+eng', 'eng+nep'])
    args = parser.parse_args()
    samples = json.loads(args.manifest.read_text())
    base = args.manifest.resolve().parent
    report = []
    for sample in samples:
        image = (base / sample['image']).resolve()
        reference = (base / sample['truth']).read_text()
        for language in args.languages:
            for psm in args.psm:
                started = time.monotonic()
                result = subprocess.run(['tesseract', str(image), 'stdout', '--tessdata-dir', str(args.models),
                                         '-l', language, '--oem', '1', '--psm', str(psm), '--dpi', '300',
                                         '-c', 'thresholding_method=2'], capture_output=True, text=True, check=True)
                report.append({'image': sample['image'], 'language': language, 'psm': psm,
                               'seconds': round(time.monotonic() - started, 2),
                               **rates(reference, result.stdout)})
                print(json.dumps(report[-1], ensure_ascii=False))
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')


if __name__ == '__main__':
    main()
