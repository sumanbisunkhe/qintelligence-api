import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch, Mock
import cc4_watcher
class WatcherTests(unittest.TestCase):
    def test_notifications_persist_and_retry_without_rescanning(self):
        with tempfile.TemporaryDirectory() as root:
            file = Path(root) / 'scan.pdf'; file.write_bytes(b'%PDF-1.4 saved scan')
            queue = Path(root) / 'watcher.sqlite'
            watcher = cc4_watcher.ScanFolderHandler(queue)
            watcher.on_moved(Mock(is_directory=False, dest_path=str(file)))
            with patch.object(cc4_watcher.time, 'sleep'), patch.object(cc4_watcher.requests, 'post', side_effect=ConnectionError):
                watcher.process_pending()
            restored = cc4_watcher.ScanFolderHandler(queue)
            with patch.object(cc4_watcher.time, 'sleep'), patch.object(cc4_watcher.requests, 'post') as post:
                restored.process_pending()
                self.assertEqual(post.call_args.args[0], cc4_watcher.AGENT_URL + '/ingest')
                self.assertEqual(post.call_count, 1)
                restored.process_pending()
                self.assertEqual(post.call_count, 1)
    def test_partial_and_unsupported_files_are_not_enqueued(self):
        with tempfile.TemporaryDirectory() as root:
            watcher = cc4_watcher.ScanFolderHandler(Path(root) / 'queue.sqlite')
            watcher.enqueue(str(Path(root) / 'scan.pdf.tmp'))
            watcher.enqueue(str(Path(root) / 'scan.exe'))
            with patch.object(cc4_watcher.requests, 'post') as post:
                watcher.process_pending(); post.assert_not_called()
