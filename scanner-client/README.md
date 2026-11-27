# EDI Scan Agent (local Python bridge)

A tiny, self-contained desktop agent that runs on the user's machine and turns
any TWAIN/SANE scanner into an HTTP service for the EDI web application.

**Why:** zero commercial SDK licensing. The agent calls the scanner's vendor
driver directly, so you keep full control over DPI, color mode and output
format, and your React frontend just does one `POST http://localhost:8000/scan`.

```
┌────────────┐   POST /scan    ┌───────────────────┐   TWAIN/SANE   ┌──────────────┐
│  React app │ ───────────────►│  scan agent       │ ─────────────► │ paper        │
│ (browser)  │ ◄───────────────│  (localhost:8000) │  ◄────────────  │ scanner      │
└────────────┘   base64/PDF    └─────────┬─────────┘                 └──────────────┘
                                        │ POST /api/v1/documents (multipart)
                                        ▼
                              ┌─────────────────────┐
                              │ EDI Spring Boot app │  OCR + extraction
                              └─────────────────────┘
```

## Requirements

- **Python 3.10+** on the client machine.
- **Windows:** a scanner with a Windows TWAIN driver. Install `pytwain`
  with a Python build **matching the driver's bitness** (most installers are
  32-bit; if `ImportError: DLL load failed` occurs, install 32-bit Python and
  re-`pip install twain numpy`).
- **macOS:** install `sane-backends` with Homebrew and verify the scanner appears in `scanimage -L`. Direct capture requires a SANE-compatible scanner.
- **Linux:** `sane-utils` / `sane-backends` installed and the scanner visible
  to `scanimage -L`.

## Install & run

```bash
cd scanner-client
python -m venv .venv
.venv\Scripts\activate        # Windows Command Prompt
# .venv\Scripts\Activate.ps1  # Windows PowerShell
# source .venv/bin/activate     # Linux / macOS

pip install -r requirements.txt
cp .env.example .env          # adjust defaults (optional)
python main.py
```

You should see `Uvicorn running on http://127.0.0.1:8000`.

No scanner available? Run the agent in mock mode to test the full pipeline:

```bash
# Windows PowerShell
$env:SCANNER_DRIVER="mock"; python main.py

# Linux / macOS
SCANNER_DRIVER=mock python main.py
```

## Scan using only the physical button

After this one-time setup, the browser can remain closed. Each file saved by
printer software becomes one document, is uploaded automatically, and enters
recognition. Verification remains a separate review action; scanning does not
approve a record.

1. Start the backend with `SCANNER_UPLOAD_TOKEN` set. In the admin sidebar, open **Settings** and select **Automatic document scanning**.
2. Ensure the scanner computer can reach the backend.
3. In `scanner-client/.env`, configure:

   ```env
   SCANNER_BUTTON_AUTO_UPLOAD=true
   SCANNER_BUTTON_UPLOAD_URL=http://localhost:8080/api/v1/scanner/documents
   SCANNER_TOKEN=<your existing local pairing token>
   SCANNER_UPLOAD_TOKEN=<same value as the backend>
   CC4_WATCH_DIR=C:\Users\YourUser\Pictures\ControlCenter4\Scan
   EDI_UPLOAD_DOCUMENT_TYPE=MISCELLANEOUS
   ```

   For a remote backend, use its HTTPS address for `SCANNER_BUTTON_UPLOAD_URL`.
4. Configure ControlCenter4 (or equivalent printer software) to save PDF, PNG,
   or JPEG output to that folder. For several pages in one document, configure
   a single multipage PDF per button press.
5. Keep both `python main.py` and `python cc4_watcher.py` running on the scanner
   computer. On Windows, `pythonw.exe` can run them without console windows;
   configure them to launch at sign-in if required.
6. Put the pages in the scanner and press its scan button. No browser action is
   needed. Uploaded documents appear in the Documents list on the next refresh.

The watcher ingests the file already saved by printer software; it does not
trigger a second scan. File notifications and encrypted originals persist
locally until delivery succeeds. The agent retries uploads every 15 seconds
and resumes the queue after restart. Stable capture keys prevent duplicate
server documents after a lost response. Automatic captures use a separate
queue from manual browser captures. Repeat notifications of identical file
content are deduplicated. Backend outages or invalid credentials leave the
capture queued rather than deleting it.

This automation applies to files delivered through the watched folder. It does
not install vendor drivers or configure the physical button itself.

### Folder-based scans and diagnosing a disconnected button

For folder-based scans, set `SCANNER_DRIVER=folder` and `SCANNER_WATCH_DIR` to the **actual**
output folder used by the scanner software. This mode receives existing files;
it does not emulate a scanner or trigger a hardware scan from the browser.
The physical button must already cause the vendor software to save a file.
If pressing the button does not produce a file, configure the vendor application
first; the folder watcher cannot observe a button event by itself.

Run `python check_button.py` on the scanner computer. It checks the configured
folder, running agent version, pairing credential, automatic upload setting,
and backend upload authentication without acquiring or uploading any document.
Restart `main.py`, `cc4_watcher.py`, and the backend after changing configuration.
Backend automatic uploads use `SCANNER_UPLOAD_TOKEN`. Local scanner pairing uses `SCANNER_TOKEN`.

## Prompted scanning from a claim case

- **macOS:** run `brew install sane-backends`, then `scanimage -L` on the scanner computer. Set `SCANNER_DRIVER=scanimage` in the agent's `.env` (or use `auto` on macOS) and restart the agent. If SANE cannot detect your model, use the vendor software with folder mode.
- **Windows:** set `SCANNER_DRIVER=twain` or `SCANNER_DRIVER=wia` to match the installed vendor driver, then restart the agent.

An administrator can select **Prompted document scanning** in **Settings**.
Run the scanner agent with the workstation's hardware driver and the web app
origin configured in `SCANNER_CORS_ORIGINS`. In **Settings → Scanner pairing**,
save the same `SCANNER_TOKEN` used by the local agents that will run prompted
scans. Use the updated agent on each workstation. Operators select **Scan
documents** in their claim case to open the scan dialog. Choose a document type
and scan settings, then select **Start scan** to capture the document and save
it to the claim case.

QScan uses one pairing configuration for the workspace. The backend encrypts
the saved token with a key derived from `JWT_SECRET` and supplies the browser
with short-lived scan credentials. Save the scanner token again after changing
`JWT_SECRET`.
Use **Single document** for one capture or **Batch** to load and scan each
document in turn. With an automatic document feeder, one capture can contain
multiple pages. In Batch mode, select **Scan next document** after loading the
next document. **Finish batch** saves all captured pages in scan order as one
PDF in the current case and queues it for OCR. For supporting scans, choose
the main document from the case before scanning. The captured pages are
appended to that document and it is queued for OCR.

### Assign physical-button scans to a claim case

1. Configure the scanner's software to save to `SCANNER_WATCH_DIR`.
2. Set `SCANNER_BUTTON_ASSIGN_CASE=true` in the scanner agent's `.env`.
   This is the default on macOS with `SCANNER_DRIVER=folder`.
3. Start the updated agent with `./gradlew runWithScanner` or `python main.py`.
   It starts the folder watcher for the inbox when the watch folder exists.
4. In QScan, enable **Prompted document scanning** and save the pairing token.
5. Press **Scan** on the printer. Under **Claim Cases → Scan inbox**, choose
   **Assign scans**, select a case and document type, then save.

Inbox scans stay on the workstation until assigned. A multipage PDF stays
together. When assigning supporting scans, select a main document to append
the pages to it and queue it for OCR. Inbox scans bypass
automatic uploads even when the workstation has automatic upload enabled.
Windows direct scanning remains available through **Scan documents**.

Both scanning modes can be enabled together. Turning off Automatic
pauses automatic scanner uploads. The workstation retains queued files and retries
delivery. The physical scanner's own software can still save files locally.

## API

### `GET /health`

```json
{"status": "ok", "agent": "edi-scan-agent", "version": "1.0.0", "provider": "mock", "time": "..."}
```

### `GET /sources`

```json
{"provider": "twain", "sources": ["EPSON Stylus CX5200"]}
```

### `POST /scan`

JSON body (all fields optional, fallbacks come from `.env`):

| Field          | Meaning                                        | Default from env          |
|----------------|------------------------------------------------|---------------------------|
| `source`       | scanner device name (`/sources` to list)       | default device            |
| `resolution`   | DPI (50–1200)                                  | `SCANNER_DEFAULT_DPI`     |
| `color_mode`   | `color` \| `grayscale` \| `bw`                 | `SCANNER_DEFAULT_COLOR_MODE` |
| `format`       | `jpg` \| `png` \| `pdf`                        | `SCANNER_DEFAULT_FORMAT`  |
| `pages`        | number of pages (1–100)                        | `SCANNER_DEFAULT_PAGES`   |
| `show_ui`      | show the vendor scan dialog                    | `false`                   |
| `auto_feed`    | enable ADF auto-feed                           | `false`                   |
| `document_type`| sent with the EDI upload                       | `MISCELLANEOUS`         |
| `upload_url`   | override EDI backend URL for this scan         | `EDI_UPLOAD_URL`          |
| `upload`       | force push to EDI for this scan (bool)         | `EDI_UPLOAD_ENABLED`      |

Example:

```bash
curl -X POST http://localhost:8000/scan \
  -H "Content-Type: application/json" \
  -d '{"resolution": 300, "color_mode": "grayscale", "format": "pdf", "pages": 1, "upload": true}'
```

Response:

```json
{
  "status": "success",
  "provider": "mock",
  "format": "pdf",
  "mime": "application/pdf",
  "pages": 1,
  "file_name": "scan-20260902-120000.pdf",
  "file_base64": "<base64...>",
  "page_base64": ["<base64 jpeg page 1>"],
  "uploaded": {
    "to": "http://localhost:8080/api/v1/documents",
    "documentId": "5f8c...",
    "status": "QUEUED",
    "statusUrl": "http://localhost:8080/api/v1/documents/5f8c.../status",
    "extractedUrl": "http://localhost:8080/api/v1/documents/5f8c.../extracted"
  }
}
```

### `POST /scan/queue`

Scans `count` **documents one after another**, uploading each one separately to
the EDI backend. This is the "continuous" mode for digitising a stack of paper:
between each capture the operator swaps the document on the flatbed. The scanner
hardware is inherently serial, so the documents are captured sequentially.

Accepts everything `POST /scan` does, plus:

| Field   | Meaning                          | Default |
|---------|----------------------------------|---------|
| `count` | number of documents to scan (1–100) | `1`   |

Example:

```bash
curl -X POST http://localhost:8000/scan/queue \
  -H "Content-Type: application/json" \
  -d '{"count": 5, "resolution": 300, "color_mode": "grayscale", "upload": true}'
```

Response:

```json
{
  "status": "success",
  "provider": "mock",
  "count": 5,
  "uploaded_count": 4,
  "failed_count": 1,
  "documents": [
    {
      "status": "success",
      "format": "jpg",
      "mime": "image/jpeg",
      "pages": 1,
      "file_name": "scan-01-20260902-120100.jpg",
      "file_base64": "<base64...>",
      "page_base64": ["<base64 jpeg page 1>"],
      "uploaded": {
        "to": "http://localhost:8080/api/v1/documents",
        "documentId": "5f8c...",
        "status": "QUEUED"
      }
    }
  ]
}
```

A single document failing (e.g. a blank capture or a temporary EDI outage) does
not abort the rest of the queue: each result carries its own `uploaded` object a
`documentId` (on success) or an `error` message (on failure), and the summary
tallies `uploaded_count` / `failed_count`.

### Continuous batch: `POST /scan/batch` (session-based)

When the operator does **not** know how many documents they will scan, use a
session. Start a session, then call `add` once per document until done, then
discard the session.

| Endpoint                          | Purpose                                  |
|-----------------------------------|------------------------------------------|
| `POST /scan/batch`                | create a session → `{"sessionId": "…"}`  |
| `POST /scan/batch/{id}/add`       | scan + upload one document, return totals + `last` |
| `GET  /scan/batch/{id}`           | running summary + all documents          |
| `DELETE /scan/batch/{id}`         | discard the session                      |

Example:

```bash
curl -X POST http://localhost:8000/scan/batch \
  -H "Content-Type: application/json" \
  -d '{"resolution": 300, "color_mode": "grayscale", "upload": true}'

curl -X POST http://localhost:8000/scan/batch/<sessionId>/add \
  -H "Content-Type: application/json" -d '{}'   # repeat as needed
```

Each `add` returns the running summary plus a `last` field describing the most
recent capture (structure identical to each item in `/scan/queue`'s `documents`,
including its `uploaded` / `documentId`). A blank or failed capture reports an
error but does not end the session, so the operator can simply scan again.

### Physical Scan button: `POST /scan/button`

Instead of clicking in the UI, the operator can press the scanner's own physical
**Scan** button. If the UI has a batch session open (`POST /scan/batch`), the
capture is appended to that session so it appears in the running batch; otherwise
it falls back to a single scan. The result is also broadcast to WebSocket clients.

```bash
curl -X POST http://localhost:8000/scan/button -H "Content-Type: application/json" -d '{}'
```

#### How the button triggers the capture (ControlCenter4 + folder watcher)

The Brother DCP-1510 driver handles the physical Start button **internally** via
Brother ControlCenter4 (CC4) and does **not** dispatch Windows Still Image (STI)
events, so the old STI registry binding (`register_button_handler.*` /
`trigger_button.pyw`) is **deprecated** and never fires. The replacement pipeline is:

```
[Start button on Brother DCP-1510]
        │  CC4 driver scans silently and saves the output
        ▼
[C:\Users\PROLOGIC\Pictures\ControlCenter4\Scan]   (CC4 output folder)
        │  cc4_watcher.py (watchdog) detects the new file
        ▼
POST http://127.0.0.1:8000/scan/button
        │  agent captures + uploads to EDI
        ▼
WebSocket broadcast  ->  React UI updates in real time
```

Run the watcher as a background process (console-free so no window flashes):

```bat
# from scanner-client (run with the venv that has watchdog installed)
.venv\Scripts\pythonw.exe cc4_watcher.py
```

Configuration (env overrides, see `.env`):

| Env var                | Default                                          |
|------------------------|--------------------------------------------------|
| `CC4_WATCH_DIR`        | `C:\Users\PROLOGIC\Pictures\ControlCenter4\Scan` |
| `SCANNER_AGENT_URL`    | `http://127.0.0.1:8000`                          |

> Note: verify the CC4 scan profile actually outputs to `CC4_WATCH_DIR`. If your
> installation uses a different path, set `CC4_WATCH_DIR` to match. The agent
> still performs the live capture/upload for the file the watcher notices, so the
> scanner must be connected when the button is pressed.

### Real-time updates: WebSocket `WS /ws`

The agent pushes live events to any connected browser client over
`ws://localhost:8000/ws`, so physical-button and batch captures appear without
polling.

```json
{"event": "PHYSICAL_BUTTON_SCAN", "data": {"file_name": "...", "documentId": "..."}}
```

Event types broadcast:
- `SCAN_COMPLETE` — a single `/scan` completion.
- `PHYSICAL_BUTTON_SCAN` — a `/scan/button` capture with no batch session.
- `PHYSICAL_BUTTON_BATCH_SCAN` — a `/scan/button` capture appended to an open batch.
- `BATCH_ITEM_ADDED` — a document added via `POST /scan/batch/{id}/add`.

The `data` payload always includes `file_name`, `format`, `mime`, `pages` and
`documentId` (when the upload succeeded). The React `ScanDialog` subscribes to
this socket and refreshes the active batch for any of the button/batch events.

```js
const ws = new WebSocket('ws://localhost:8000/ws');
ws.onmessage = (e) => {
  const { event, data } = JSON.parse(e.data);
  if (event === 'PHYSICAL_BUTTON_SCAN' || event === 'PHYSICAL_BUTTON_BATCH_SCAN') {
    // refresh batch / append document to UI state
  }
};
```


### React frontend call

```js
const res = await fetch("http://localhost:8000/scan", {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ resolution: 300, format: "pdf", upload: true }),
});
const { file_base64, uploaded } = await res.json();
// Poll uploaded.statusUrl until status transitions to COMPLETED, then read
// uploaded.extractedUrl for the extracted claim fields.
```

## Notes & troubleshooting

- **Performance:** the blocking TWAIN/SANE call runs in a worker thread so the
  agent stays responsive during a scan.
- **CORS:** the agent starts on `127.0.0.1` and allows origins listed in
  `SCANNER_CORS_ORIGINS` must match the exact local frontend origin; wildcard origins are rejected.
- **Publishing:** ship the agent to end-users as a bundled executable
  (`pyinstaller --onefile main.py`), an MSI/installer, or a sidecar process
  started by your desktop installer. The React app's browser cannot launch a
  local process on its own — the agent must already be running.
- **DIB conversion errors** (`DibFromHandle`/`DibToPilImage`): usually a
  bitness mismatch between Python and the TWAIN driver, or missing `numpy`.
- Compare both integration paths (this local agent vs Dynamic Web TWAIN):
  this approach costs nothing and gives full control, but you own packaging,
  delivery and driver troubleshooting for every workstation.
