<?php
declare(strict_types=1);

/**
 * SQLite database helper for FhClash Cloud Sync (diwx.cn/clash).
 * Uses PRAGMA busy_timeout + user_version schema gating so normal requests
 * never contend on DDL / WAL-switch locks under concurrent requests.
 */

const CLASH_SYNC_VERSION = '1.2.1';
const CLASH_SCHEMA_VERSION = 2;
const CLASH_DATA_DIR = __DIR__ . '/../data';
const CLASH_DB_PATH = CLASH_DATA_DIR . '/clash.sqlite';

function clash_now_ms(): int {
    return (int) floor(microtime(true) * 1000);
}

function clash_is_busy_exception(Throwable $e): bool {
    $msg = strtolower($e->getMessage());
    return strpos($msg, 'database is locked') !== false
        || strpos($msg, 'database table is locked') !== false
        || strpos($msg, 'database is busy') !== false;
}

/**
 * Runs a DB callback with short exponential backoff if SQLite transiently reports SQLITE_BUSY.
 */
function clash_db_retry(callable $fn, int $maxAttempts = 5) {
    $delayUs = 60_000; // 60ms
    for ($i = 1; $i <= $maxAttempts; $i++) {
        try {
            return $fn();
        } catch (Throwable $e) {
            if ($i >= $maxAttempts || !clash_is_busy_exception($e)) {
                throw $e;
            }
            usleep($delayUs);
            $delayUs = min($delayUs * 2, 400_000);
        }
    }
    return null;
}

function clash_db(): PDO {
    static $pdo = null;
    if ($pdo instanceof PDO) {
        return $pdo;
    }

    if (!is_dir(CLASH_DATA_DIR)) {
        if (!mkdir(CLASH_DATA_DIR, 0750, true) && !is_dir(CLASH_DATA_DIR)) {
            throw new RuntimeException('无法创建数据目录');
        }
    }

    $pdo = new PDO('sqlite:' . CLASH_DB_PATH, null, null, [
        PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
        PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
        PDO::ATTR_TIMEOUT => 15,
    ]);

    // Always set busy_timeout FIRST before any read or write!
    $pdo->exec('PRAGMA busy_timeout = 10000;');
    $pdo->exec('PRAGMA foreign_keys = ON;');

    // Only touch WAL / DDL schema migration when user_version is behind.
    $curVer = (int) $pdo->query('PRAGMA user_version')->fetchColumn();
    if ($curVer < CLASH_SCHEMA_VERSION) {
        clash_db_retry(function () use ($pdo): void {
            $pdo->exec('PRAGMA journal_mode = WAL;');
            $pdo->exec('PRAGMA synchronous = NORMAL;');
            clash_migrate($pdo);
            $pdo->exec('PRAGMA user_version = ' . CLASH_SCHEMA_VERSION . ';');
        });
    }

    return $pdo;
}

function clash_table_columns(PDO $pdo, string $table): array {
    $stmt = $pdo->query("PRAGMA table_info({$table})");
    $cols = [];
    foreach ($stmt->fetchAll() as $row) {
        $cols[$row['name']] = true;
    }
    return $cols;
}

function clash_migrate(PDO $pdo): void {
    $pdo->exec(<<<'SQL'
CREATE TABLE IF NOT EXISTS users (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    username TEXT NOT NULL UNIQUE COLLATE NOCASE,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL DEFAULT 'user',
    enabled INTEGER NOT NULL DEFAULT 1,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS sessions (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    device_id TEXT NOT NULL DEFAULT '',
    device_name TEXT NOT NULL DEFAULT '',
    device_key TEXT NOT NULL DEFAULT '',
    device_alias TEXT NOT NULL DEFAULT '',
    mode_tag TEXT NOT NULL DEFAULT '',
    platform TEXT NOT NULL DEFAULT 'android',
    last_ip TEXT NOT NULL DEFAULT '',
    ip_history_json TEXT NOT NULL DEFAULT '[]',
    last_seen_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);
CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions(expires_at);

CREATE TABLE IF NOT EXISTS device_aliases (
    user_id INTEGER NOT NULL,
    device_key TEXT NOT NULL,
    alias TEXT NOT NULL DEFAULT '',
    updated_at INTEGER NOT NULL,
    PRIMARY KEY (user_id, device_key),
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS sync_states (
    user_id INTEGER PRIMARY KEY,
    revision INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL DEFAULT 0,
    updated_by_device TEXT NOT NULL DEFAULT '',
    profiles_json TEXT NOT NULL DEFAULT '[]',
    deleted_profiles_json TEXT NOT NULL DEFAULT '{}',
    active_id TEXT NOT NULL DEFAULT '',
    active_updated_at INTEGER NOT NULL DEFAULT 0,
    selected_nodes_json TEXT NOT NULL DEFAULT '{}',
    selections_updated_at INTEGER NOT NULL DEFAULT 0,
    settings_json TEXT NOT NULL DEFAULT '{}',
    settings_updated_at INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS sync_logs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL,
    action TEXT NOT NULL,
    device_name TEXT NOT NULL DEFAULT '',
    ip TEXT NOT NULL DEFAULT '',
    detail TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_sync_logs_user ON sync_logs(user_id, id DESC);

CREATE TABLE IF NOT EXISTS login_attempts (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    key_hash TEXT NOT NULL,
    attempted_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_login_attempts_key ON login_attempts(key_hash, attempted_at);
SQL);

    $sessCols = clash_table_columns($pdo, 'sessions');
    if (!isset($sessCols['device_key'])) {
        $pdo->exec("ALTER TABLE sessions ADD COLUMN device_key TEXT NOT NULL DEFAULT ''");
    }
    if (!isset($sessCols['device_alias'])) {
        $pdo->exec("ALTER TABLE sessions ADD COLUMN device_alias TEXT NOT NULL DEFAULT ''");
    }
    if (!isset($sessCols['mode_tag'])) {
        $pdo->exec("ALTER TABLE sessions ADD COLUMN mode_tag TEXT NOT NULL DEFAULT ''");
    }
    if (!isset($sessCols['ip_history_json'])) {
        $pdo->exec("ALTER TABLE sessions ADD COLUMN ip_history_json TEXT NOT NULL DEFAULT '[]'");
    }
    $pdo->exec('CREATE INDEX IF NOT EXISTS idx_sessions_device_key ON sessions(user_id, device_key);');
}

function clash_ensure_sync_row(PDO $pdo, int $userId): void {
    $check = $pdo->prepare('SELECT 1 FROM sync_states WHERE user_id = :uid LIMIT 1');
    $check->execute([':uid' => $userId]);
    if ($check->fetchColumn()) {
        return;
    }
    clash_db_retry(function () use ($pdo, $userId): void {
        $stmt = $pdo->prepare('INSERT OR IGNORE INTO sync_states (user_id) VALUES (:uid)');
        $stmt->execute([':uid' => $userId]);
    });
}

function clash_log_event(PDO $pdo, int $userId, string $action, string $deviceName, string $ip, string $detail): void {
    try {
        clash_db_retry(function () use ($pdo, $userId, $action, $deviceName, $ip, $detail): void {
            $stmt = $pdo->prepare(<<<'SQL'
INSERT INTO sync_logs (user_id, action, device_name, ip, detail, created_at)
VALUES (:uid, :act, :dev, :ip, :detail, :t)
SQL);
            $stmt->execute([
                ':uid' => $userId,
                ':act' => substr($action, 0, 32),
                ':dev' => substr($deviceName, 0, 120),
                ':ip' => substr($ip, 0, 64),
                ':detail' => substr($detail, 0, 300),
                ':t' => clash_now_ms(),
            ]);
            $pdo->prepare(<<<'SQL'
DELETE FROM sync_logs
WHERE user_id = :uid
  AND id NOT IN (
      SELECT id FROM sync_logs WHERE user_id = :uid2 ORDER BY id DESC LIMIT 40
  )
SQL)->execute([':uid' => $userId, ':uid2' => $userId]);
        }, 3);
    } catch (Throwable $e) {
        // Logging must never break primary API flow.
    }
}
