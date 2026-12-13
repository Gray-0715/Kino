# Kino Cross-Device Sync Server (cPanel PHP + MySQL)

Lightweight, zero-dependency PHP 8+ & MySQL REST API for syncing watch progress, watched state, last-played timestamps, and series overrides (such as custom cover choices) across your Kino phone, tablet, and Windows PC.

- **No long-running processes** — runs on standard cPanel shared hosting.
- **Zero video uploads** — syncs only small JSON metadata records.
- **Secure by default** — requires HTTPS, per-device random secret tokens (`hash_equals`), MySQL prepared statements, payload size caps, `.htaccess` config protection, and per-device/IP rate limiting.
- **Server-timestamp conflict resolution** — uses authoritative server UTC timestamps so device clock skew never breaks resume positions, and an older position never overwrites a newer one.

---

## Step-by-Step cPanel Deployment Guide

For an existing Kino sync database created with the older 128-character fingerprint column, select the Kino database in phpMyAdmin and run the following once before uploading the updated PHP files. This widens the column in place and keeps existing rows. New installs can import `schema.sql` directly.

```sql
ALTER TABLE `sync_progress` MODIFY COLUMN `fingerprint` VARCHAR(160) NOT NULL;
```

### Step 1: Create the MySQL Database in cPanel
1. Log into **cPanel** → open **MySQL Databases** (or **Manage My Databases**).
2. Create a new database, e.g. `youruser_kino_sync`.
3. Create a new MySQL user with a strong random password, e.g. `youruser_kino`.
4. Under **Add User to Database**, add `youruser_kino` to `youruser_kino_sync` and grant **ALL PRIVILEGES** (or `SELECT, INSERT, UPDATE, DELETE`).

### Step 2: Import `schema.sql` via phpMyAdmin
1. In cPanel, open **phpMyAdmin**.
2. Click your new `youruser_kino_sync` database on the left sidebar.
3. Click the **Import** tab → choose `schema.sql` → click **Import / Go**.
4. Confirm you now see 3 tables: `sync_progress`, `sync_series_overrides`, and `sync_rate_limits`.

### Step 3: Upload the PHP Files
1. In cPanel, open **File Manager**.
2. Go to `public_html/` and create a subfolder such as `kino-sync` (so the URL will be `https://yourdomain.com/kino-sync`).
3. Upload `kino-sync-server.zip` into `public_html/kino-sync/` and click **Extract** (or upload all files inside `kino-sync-server/` directly, including the hidden `.htaccess` file — make sure **Settings → Show Hidden Files (dotfiles)** is enabled in File Manager!).

### Step 4: Create `config.php` & Generate Per-Device Tokens
1. Generate **one unique 64-character random hex token per device** (phone, tablet, Windows PC). On any computer with Python or OpenSSL:
   ```bash
   python3 -c "import secrets; print(secrets.token_hex(32))"
   ```
   Run it once per device so every device has its own secret token.
2. In cPanel File Manager inside `public_html/kino-sync/`, copy `config.example.php` to **`config.php`**.
3. Edit `config.php` and fill in:
   - `db_host` (usually `localhost`)
   - `db_name`, `db_user`, `db_pass` from Step 1
   - `device_tokens` with each device's unique generated token
   - Keep `'require_https' => true`
4. Set file permissions on `config.php` to `0640` or `0600`.
5. Delete `schema.sql` and `config.example.php` from the server if desired (`.htaccess` already blocks web access to them).

### Step 5: Verify Your Server Works
Run this quick curl test (replace your domain and one device token):
```bash
curl -H "Authorization: Bearer YOUR_DEVICE_TOKEN" "https://yourdomain.com/kino-sync/health"
```
Expected response:
```json
{"ok":true,"service":"kino-sync-server","version":"1.0.0","device_id":"galaxy-s25","server_time_ms":1765630000000}
```
*(If your host disables Apache `mod_rewrite`, you can use `https://yourdomain.com/kino-sync/index.php?action=health` — Kino's client automatically falls back to `?action=...` if clean paths aren't rewritten!)*

### Step 6: Configure Kino on Phone, Tablet & Windows
1. Open **Kino → Settings → Cross-Device Sync**.
2. Turn **Enable Cross-Device Sync** ON.
3. Enter:
   - **Server URL:** `https://yourdomain.com/kino-sync`
   - **Device Name:** e.g. `Galaxy S25`, `Galaxy Tab`, or `Windows PC`
   - **Device Token:** the unique token for that specific device from `config.php`
4. Tap **Sync now**. You should see a green sync status with the server timestamp!

---

## REST API Reference
All endpoints require `Authorization: Bearer <token>` (or `X-Kino-Token: <token>`) over HTTPS.

- `GET /health` (or `index.php?action=health`) — Verify auth, HTTPS, and DB health.
- `POST /sync` (or `index.php?action=sync`) — Push queued local changes and pull remote updates since `since_server_ms`.
- `GET /pull?since_server_ms=0` (or `index.php?action=pull&since_server_ms=0`) — Pull remote changes only.
- `POST /push` (or `index.php?action=push`) — Push local changes only.
