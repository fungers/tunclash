<?php
declare(strict_types=1);

/**
 * SQLite database helper for FhClash Cloud Sync (diwx.cn/clash).
 * Stores all data inside ./data/clash.sqlite (blocked from public web access by Nginx).
 */

const CLASH_SYNC_VERSION = '1.0.0';
const CLASH_DATA_DIR = __DIR__ . '/../data';
const CLASH_DB_PATH = CLASH_DATA_DIR . '/clash.sqlite';

function clash_now_ms(): int {
    return (int) floor(microtime(true) * 1000);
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
        PDO::ATTR_TIMEOUT => 10,
    ]);

    $pdo->exec('PRAGMA journal_mode = WAL;');
    $pdo->exec('PRAGMA synchronous = NORMAL;');
    $pdo->exec('PRAGMA foreign_keys = ON;');

    clash_migrate($pdo);
    return $pdo;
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
    platform TEXT NOT NULL DEFAULT 'android',
    last_ip TEXT NOT NULL DEFAULT '',
    last_seen_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);
CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions(expires_at);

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

CREATE TABLE IF NOT EXISTS login_attempts (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    key_hash TEXT NOT NULL,
    attempted_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_login_attempts_key ON login_attempts(key_hash, attempted_at);
SQL);
}

function clash_ensure_sync_row(PDO $pdo, int $userId): void {
    $stmt = $pdo->prepare('INSERT OR IGNORE INTO sync_states (user_id) VALUES (:uid)');
    $stmt->execute([':uid' => $userId]);
}
