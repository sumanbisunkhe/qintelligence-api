"""Read-only checks for physical button -> folder -> agent -> backend."""
import os
from pathlib import Path
import requests
from dotenv import load_dotenv
load_dotenv(Path(__file__).resolve().parent / '.env', override=False)

def main():
    folder = os.getenv('SCANNER_WATCH_DIR') or os.getenv('CC4_WATCH_DIR')
    print('Scan folder:', 'configured and exists' if folder and Path(folder).expanduser().is_dir() else 'MISSING: set SCANNER_WATCH_DIR to your scanner app output folder')
    token = os.getenv('SCANNER_TOKEN', '')
    agent = os.getenv('SCANNER_AGENT_URL', 'http://127.0.0.1:8000').rstrip('/')
    try:
        health = requests.get(agent + '/health', timeout=5)
        health.raise_for_status()
        print('Agent driver:', health.json().get('provider'))
        result = requests.get(agent + '/button/status', headers={'X-Scanner-Token': token}, timeout=10)
        if result.status_code == 404:
            print('Agent is running an older version: restart it'); return 1
        if result.status_code == 401:
            print('Pairing token does not match the running agent'); return 1
        result.raise_for_status()
        data = result.json()
        print('Automatic upload:', 'enabled' if data['automaticUpload'] else 'DISABLED: set SCANNER_BUTTON_AUTO_UPLOAD=true and restart the agent')
        print('Backend uploads do not require authentication')
        print('Backend upload connection:', data['backend'])
        print('Pending automatic uploads:', data['queued'])
        print('Keep cc4_watcher.py running; press the button and verify a file appears in the configured folder.')
        return 0 if data['automaticUpload'] and data['backend'] == 'ready' and folder and Path(folder).expanduser().is_dir() else 1
    except requests.RequestException:
        print('Agent unavailable or request failed: start/restart main.py'); return 1

if __name__ == '__main__':
    raise SystemExit(main())
