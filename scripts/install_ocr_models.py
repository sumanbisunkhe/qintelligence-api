#!/usr/bin/env python3
"""Install pinned official tessdata_best models without altering system Tesseract."""
import hashlib
import json
from pathlib import Path
import subprocess

REVISION = 'e12c65a915945e4c28e237a9b52bc4a8f39a0cec'
DESTINATION = Path(__file__).resolve().parents[1] / 'ocr-models' / 'tessdata_best'

def main():
    DESTINATION.mkdir(parents=True, exist_ok=True)
    manifest = {'repository': 'https://github.com/tesseract-ocr/tessdata_best', 'revision': REVISION, 'sha256': {}}
    for language in ('nep', 'eng', 'hin', 'osd'):
        target = DESTINATION / f'{language}.traineddata'
        url = f'https://raw.githubusercontent.com/tesseract-ocr/tessdata_best/{REVISION}/{target.name}'
        temporary = target.with_suffix('.download')
        try:
            subprocess.run(['curl', '--fail', '--location', '--retry', '3', '--max-time', '180',
                            '--silent', '--show-error', url, '--output', str(temporary)], check=True)
            if temporary.stat().st_size < 100000:
                raise RuntimeError(f'Invalid model response for {language}')
            temporary.replace(target)
        finally:
            temporary.unlink(missing_ok=True)
        manifest['sha256'][target.name] = hashlib.sha256(target.read_bytes()).hexdigest()
        print(f'Installed {target.name}')
    (DESTINATION / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print(f'Model directory: {DESTINATION}')

if __name__ == '__main__':
    main()
