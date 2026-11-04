import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch, AsyncMock
import asyncio
from dataclasses import replace
import httpx
from PIL import Image

TEST_ROOT = tempfile.TemporaryDirectory(prefix='claims-scanner-test-')
os.environ.update(SCANNER_TOKEN='test-workstation-pairing-token-1234567890', SCANNER_DRIVER='mock', SCANNER_SPOOL_DIR=TEST_ROOT.name, SCANNER_CORS_ORIGINS='http://localhost:5173')
from fastapi.testclient import TestClient
import main
from scan_agent.imaging import encode_pages
from scan_agent.spool import CaptureSpool


class AgentSecurityTests(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(main.app)
        self.headers = {'X-Scanner-Token': main.config.token, 'Origin': 'http://localhost:5173'}

    def test_requests_require_pairing(self):
        self.assertEqual(self.client.get('/sources').status_code, 401)
        self.assertEqual(self.client.get('/sources', headers=self.headers).status_code, 200)

    def test_untrusted_origins_are_rejected_even_with_token(self):
        headers = {**self.headers, 'Origin': 'https://untrusted.example'}
        self.assertEqual(self.client.post('/scan', headers=headers, json={}).status_code, 403)

    def test_all_pages_are_preserved_and_recoverable(self):
        response = self.client.post('/scan', headers=self.headers, json={'pages': 3, 'format': 'pdf', 'upload': False})
        self.assertEqual(response.status_code, 200, response.text)
        data = response.json()
        self.assertEqual(data['pages'], 3)
        self.assertIn('captureId', data)
        recovered = self.client.get('/pending/' + data['captureId'], headers=self.headers)
        self.assertEqual(recovered.status_code, 200)
        self.assertTrue(recovered.content.startswith(b'%PDF-'))
        self.assertEqual(self.client.delete('/pending/' + data['captureId'], headers=self.headers).status_code, 204)
        self.assertEqual(self.client.get('/pending/' + data['captureId'], headers=self.headers).status_code, 404)

    def test_request_cannot_change_upload_destination(self):
        response = self.client.post('/scan', headers=self.headers, json={'upload_url': 'https://untrusted.example/upload'})
        self.assertGreaterEqual(response.status_code, 400)

    def test_macos_uses_folder_mode_instead_of_silent_mock(self):
        from scan_agent.providers import build_provider
        with patch('scan_agent.providers.sys.platform', 'darwin'):
            provider = build_provider('auto', False)
            self.assertEqual(provider.name, 'folder')
            with self.assertRaises(main.ScanError): provider.scan(main.ScanOptions())

    def test_unknown_driver_is_rejected(self):
        from scan_agent.providers import build_provider
        with self.assertRaises(main.ScanError): build_provider('misspelled-driver', False)

    def test_device_access_is_exclusive(self):
        main.scan_lock.acquire()
        try:
            with self.assertRaises(main.ScanError):
                main.locked_scan(main.ScanOptions())
        finally:
            main.scan_lock.release()

    def test_multiframe_image_output_cannot_silently_drop_pages(self):
        with self.assertRaises(ValueError):
            encode_pages([Image.new('RGB',(10,10)),Image.new('RGB',(10,10))], 'jpg')

    def test_printer_file_ingestion_never_triggers_second_scan(self):
        with patch.object(main.provider, 'scan') as scan:
            response = self.client.post('/ingest', headers=self.headers, files={'file': ('capture.pdf', b'%PDF-1.4 captured-source', 'application/pdf')})
            self.assertEqual(response.status_code, 200)
            scan.assert_not_called()

    def test_spool_survives_restart_and_encrypts_bytes(self):
        with tempfile.TemporaryDirectory() as root:
            first = CaptureSpool(root, main.config.token)
            key = first.save(b'sensitive claim data', 'application/pdf', 1)
            self.assertNotIn(b'sensitive claim data', (Path(root)/(key+'.encrypted')).read_bytes())
            second = CaptureSpool(root, main.config.token)
            self.assertEqual(second.read(key)[0], b'sensitive claim data')
            self.assertEqual(second.save(b'sensitive claim data','application/pdf',1), key)

class AutomaticButtonTests(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.TemporaryDirectory()
        self.spool = CaptureSpool(self.root.name, main.config.token)
        self.config = replace(main.config, button_auto_upload=True,
                              button_upload_token='backend-upload-token-at-least-32-characters')
        self.patches = [patch.object(main, 'spool', self.spool), patch.object(main, 'config', self.config)]
        for item in self.patches: item.start()
        self.client = TestClient(main.app)
        self.headers = {'X-Scanner-Token': self.config.token}

    def tearDown(self):
        for item in reversed(self.patches): item.stop()
        self.root.cleanup()

    def ingest(self):
        return self.client.post('/ingest', headers=self.headers,
            files={'file': ('button.pdf', b'%PDF-1.4 saved-button-file', 'application/pdf')}).json()['captureId']

    def transport(self, callback):
        real_client = httpx.AsyncClient
        return patch.object(main.httpx, 'AsyncClient', side_effect=lambda **kwargs:
            real_client(transport=httpx.MockTransport(callback), **kwargs))

    def test_button_upload_is_authenticated_and_acknowledged(self):
        key = self.ingest()
        def upload(request):
            self.assertEqual(request.url.path, '/api/v1/scanner/documents')
            self.assertEqual(request.headers['Authorization'], 'Bearer ' + self.config.button_upload_token)
            self.assertEqual(request.headers['Idempotency-Key'], key)
            self.assertIn(b'%PDF-1.4 saved-button-file', request.content)
            return httpx.Response(202, json={'data': {'documentId': 'server-document'}})
        with self.transport(upload): asyncio.run(main.upload_button_captures())
        self.assertEqual(self.spool.pending(automatic=True), [])
        self.assertFalse((Path(self.root.name) / (key + '.encrypted')).exists())
        # A repeated watcher notification must not create another document.
        self.assertEqual(self.ingest(), key)
        self.assertEqual(self.spool.pending(automatic=True), [])

    def test_upload_without_credentials_omits_authorization_header(self):
        self.ingest()
        def upload(request):
            self.assertNotIn('Authorization', request.headers)
            return httpx.Response(202, json={'data': {'documentId': 'open-backend-document'}})
        with patch.object(main, 'config', replace(self.config, button_upload_token='')), self.transport(upload):
            asyncio.run(main.upload_button_captures())
        self.assertEqual(self.spool.pending(automatic=True), [])

    def test_failure_survives_restart_and_retries_with_same_key(self):
        key = self.ingest()
        with self.transport(lambda request: httpx.Response(503)):
            asyncio.run(main.upload_button_captures())
        restored = CaptureSpool(self.root.name, self.config.token)
        self.assertEqual(restored.pending(automatic=True)[0]['id'], key)
        self.assertTrue(restored.read(key)[0].startswith(b'%PDF-'))
        def upload(request):
            self.assertEqual(request.headers['Idempotency-Key'], key)
            return httpx.Response(200, json={'data': {'documentId': 'already-uploaded'}})
        with patch.object(main, 'spool', restored), self.transport(upload):
            asyncio.run(main.upload_button_captures())
        self.assertEqual(restored.pending(automatic=True), [])

    def test_manual_browser_capture_is_not_uploaded_automatically(self):
        self.spool.save(b'manual browser capture', 'application/pdf', 1)
        self.assertEqual(len(self.spool.pending()), 1)
        with self.transport(lambda request: self.fail('Manual capture was uploaded')):
            asyncio.run(main.upload_button_captures())

    def test_no_acknowledgment_without_server_document_id(self):
        key = self.ingest()
        with self.transport(lambda request: httpx.Response(200, json={'data': {}})):
            asyncio.run(main.upload_button_captures())
        self.assertEqual(self.spool.pending(automatic=True)[0]['id'], key)

    def test_automatic_mode_works_without_backend_token(self):
        with patch.object(main, 'config', replace(self.config, button_upload_token='')):
            with patch.object(main, 'button_upload_worker', new=AsyncMock()), TestClient(main.app): pass


if __name__ == '__main__':
    unittest.main()
