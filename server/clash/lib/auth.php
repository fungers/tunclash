<?php
declare(strict_types=1);

/**
 * Authentication, device fingerprint deduplication, friendly naming, session management,
 * and rate limiting.
 */

const SESSION_TTL_MS = 90 * 24 * 3600 * 1000; // 90 days
const RATE_LIMIT_WINDOW_MS = 15 * 60 * 1000;  // 15 minutes
const RATE_LIMIT_MAX_ATTEMPTS = 12;

function clash_client_ip(): string {
    $candidates = [
        $_SERVER['HTTP_X_FORWARDED_FOR'] ?? '',
        $_SERVER['HTTP_X_REAL_IP'] ?? '',
        $_SERVER['REMOTE_ADDR'] ?? '',
    ];
    foreach ($candidates as $raw) {
        if (!is_string($raw) || trim($raw) === '') {
            continue;
        }
        $first = trim(explode(',', $raw)[0]);
        if ($first !== '') {
            return substr($first, 0, 64);
        }
    }
    return '0.0.0.0';
}

function clash_extract_token(): string {
    $auth = $_SERVER['HTTP_AUTHORIZATION']
        ?? $_SERVER['REDIRECT_HTTP_AUTHORIZATION']
        ?? '';
    if ($auth === '' && function_exists('getallheaders')) {
        $headers = getallheaders();
        if (is_array($headers)) {
            foreach ($headers as $k => $v) {
                $lk = strtolower((string) $k);
                if ($lk === 'authorization' && is_string($v)) {
                    $auth = $v;
                    break;
                }
                if ($lk === 'x-auth-token' && is_string($v) && trim($v) !== '') {
                    return trim($v);
                }
            }
        }
    }
    if (preg_match('/^\s*Bearer\s+([A-Za-z0-9_\-\.]+)\s*$/i', $auth, $m)) {
        return $m[1];
    }
    $xToken = $_SERVER['HTTP_X_AUTH_TOKEN'] ?? '';
    if (is_string($xToken) && trim($xToken) !== '') {
        return trim($xToken);
    }
    return '';
}

function clash_token_hash(string $token): string {
    return hash('sha256', $token);
}

/**
 * Parses a raw deviceName + platform into:
 * - baseName: human-readable device name without "(VPN)"/"(Root)" suffix
 * - modeTag: 'vpn' | 'root' | 'web' | ''
 * - deviceKey: canonical fingerprint so reinstalls, IP switches, or Root<->VPN updates
 *              for the same physical device cleanly replace the old session instead of duplicating.
 */
function clash_normalize_device(string $rawName, string $platform): array {
    $pf = in_array($platform, ['android', 'web', 'desktop'], true) ? $platform : 'android';
    $name = trim(preg_replace('/\s+/', ' ', $rawName) ?? '');
    $modeTag = '';

    if ($pf === 'web') {
        $modeTag = 'web';
        // Convert raw navigator.platform strings like "网页端 (Win32)" or "网页端 (Linux aarch64)" into friendly names
        if (preg_match('/Win32|Win64|Windows/i', $name)) {
            $base = 'Windows 电脑浏览器';
        } elseif (preg_match('/Linux\s*(?:aarch64|armv|arm)|Android/i', $name)) {
            $base = 'Android 手机浏览器';
        } elseif (preg_match('/iPhone|iPad|iOS/i', $name)) {
            $base = 'iOS 浏览器';
        } elseif (preg_match('/MacIntel|MacPPC|macOS|Mac/i', $name)) {
            $base = 'macOS 电脑浏览器';
        } elseif (preg_match('/Linux/i', $name)) {
            $base = 'Linux 浏览器';
        } elseif ($name === '') {
            $base = '网页浏览器';
        } else {
            $base = $name;
        }
        $key = 'web:' . strtolower($base);
        return [
            'baseName' => substr($base, 0, 120),
            'modeTag' => $modeTag,
            'deviceKey' => substr($key, 0, 120),
        ];
    }

    if (preg_match('/\s*\((VPN|Root)\)\s*$/i', $name, $m)) {
        $modeTag = strtolower($m[1]);
        $name = trim(substr($name, 0, -strlen($m[0])));
    }
    if ($name === '') {
        $name = $pf === 'desktop' ? '桌面设备' : 'Android 设备';
    }
    $canonical = strtolower(preg_replace('/\s+/', ' ', $name) ?? $name);
    return [
        'baseName' => substr($name, 0, 120),
        'modeTag' => $modeTag,
        'deviceKey' => substr($pf . ':' . $canonical, 0, 120),
    ];
}

function clash_merge_ip_history(array $existing, string $newIp): array {
    $ips = [];
    if ($newIp !== '' && $newIp !== '0.0.0.0') {
        $ips[] = $newIp;
    }
    foreach ($existing as $ip) {
        if (!is_string($ip)) continue;
        $clean = trim($ip);
        if ($clean !== '' && $clean !== '0.0.0.0' && !in_array($clean, $ips, true)) {
            $ips[] = $clean;
        }
        if (count($ips) >= 6) break;
    }
    return $ips;
}

function clash_load_device_alias(PDO $pdo, int $userId, string $deviceKey): string {
    if ($deviceKey === '') return '';
    $stmt = $pdo->prepare('SELECT alias FROM device_aliases WHERE user_id = :uid AND device_key = :dk LIMIT 1');
    $stmt->execute([':uid' => $userId, ':dk' => $deviceKey]);
    $val = $stmt->fetchColumn();
    return is_string($val) ? trim($val) : '';
}

function clash_save_device_alias(PDO $pdo, int $userId, string $deviceKey, string $alias): void {
    if ($deviceKey === '') return;
    $clean = substr(trim($alias), 0, 60);
    if ($clean === '') {
        $pdo->prepare('DELETE FROM device_aliases WHERE user_id = :uid AND device_key = :dk')
            ->execute([':uid' => $userId, ':dk' => $deviceKey]);
    } else {
        $pdo->prepare(<<<'SQL'
INSERT INTO device_aliases (user_id, device_key, alias, updated_at)
VALUES (:uid, :dk, :alias, :t)
ON CONFLICT(user_id, device_key) DO UPDATE SET alias = excluded.alias, updated_at = excluded.updated_at
SQL)->execute([
            ':uid' => $userId,
            ':dk' => $deviceKey,
            ':alias' => $clean,
            ':t' => clash_now_ms(),
        ]);
    }
    $pdo->prepare('UPDATE sessions SET device_alias = :alias WHERE user_id = :uid AND device_key = :dk')
        ->execute([':alias' => $clean, ':uid' => $userId, ':dk' => $deviceKey]);
}

/**
 * Backfills normalized device_key/mode_tag/friendly names and merges duplicate sessions
 * for the same (user_id, device_key), keeping the newest active session intact.
 * Returns number of duplicate rows removed.
 */
function clash_dedupe_sessions(PDO $pdo, ?int $onlyUserId = null): int {
    $sql = 'SELECT id, user_id, device_id, device_name, device_key, device_alias, mode_tag, platform, last_ip, ip_history_json, last_seen_at FROM sessions';
    $params = [];
    if ($onlyUserId !== null) {
        $sql .= ' WHERE user_id = :uid';
        $params[':uid'] = $onlyUserId;
    }
    $sql .= ' ORDER BY last_seen_at DESC, id DESC';

    $stmt = $pdo->prepare($sql);
    $stmt->execute($params);
    $rows = $stmt->fetchAll();

    $kept = []; // "uid|deviceKey" => row summary
    $removed = 0;

    foreach ($rows as $r) {
        $id = (int) $r['id'];
        $uid = (int) $r['user_id'];
        $norm = clash_normalize_device((string) $r['device_name'], (string) $r['platform']);
        $dk = $norm['deviceKey'];
        $groupKey = $uid . '|' . $dk;

        $hist = json_decode((string) ($r['ip_history_json'] ?? '[]'), true);
        if (!is_array($hist)) $hist = [];
        $hist = clash_merge_ip_history($hist, (string) ($r['last_ip'] ?? ''));

        if (!isset($kept[$groupKey])) {
            $alias = trim((string) ($r['device_alias'] ?? ''));
            if ($alias === '') {
                $alias = clash_load_device_alias($pdo, $uid, $dk);
            }
            $kept[$groupKey] = [
                'id' => $id,
                'baseName' => $norm['baseName'],
                'modeTag' => $norm['modeTag'] !== '' ? $norm['modeTag'] : (string) ($r['mode_tag'] ?? ''),
                'deviceKey' => $dk,
                'alias' => $alias,
                'ips' => $hist,
            ];
        } else {
            // Merge older duplicate's IPs and alias into the newest kept session, then remove duplicate.
            $kept[$groupKey]['ips'] = clash_merge_ip_history(
                array_merge($kept[$groupKey]['ips'], $hist),
                $kept[$groupKey]['ips'][0] ?? ''
            );
            if ($kept[$groupKey]['alias'] === '' && trim((string) ($r['device_alias'] ?? '')) !== '') {
                $kept[$groupKey]['alias'] = trim((string) $r['device_alias']);
            }
            $pdo->prepare('DELETE FROM sessions WHERE id = :id')->execute([':id' => $id]);
            $removed++;
        }
    }

    $upd = $pdo->prepare(<<<'SQL'
UPDATE sessions
SET device_name = :dname,
    device_key = :dk,
    device_alias = :alias,
    mode_tag = :mtag,
    ip_history_json = :ips
WHERE id = :id
SQL);
    foreach ($kept as $item) {
        $upd->execute([
            ':dname' => $item['baseName'],
            ':dk' => $item['deviceKey'],
            ':alias' => $item['alias'],
            ':mtag' => $item['modeTag'],
            ':ips' => json_encode($item['ips'], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
            ':id' => $item['id'],
        ]);
    }

    return $removed;
}

function clash_check_rate_limit(PDO $pdo, string $username): bool {
    $now = clash_now_ms();
    $cutoff = $now - RATE_LIMIT_WINDOW_MS;
    $pdo->prepare('DELETE FROM login_attempts WHERE attempted_at < :cutoff')
        ->execute([':cutoff' => $cutoff]);

    $key = hash('sha256', clash_client_ip() . '|' . strtolower(trim($username)));
    $stmt = $pdo->prepare('SELECT COUNT(*) FROM login_attempts WHERE key_hash = :k AND attempted_at >= :cutoff');
    $stmt->execute([':k' => $key, ':cutoff' => $cutoff]);
    $count = (int) $stmt->fetchColumn();
    return $count < RATE_LIMIT_MAX_ATTEMPTS;
}

function clash_record_login_failure(PDO $pdo, string $username): void {
    $key = hash('sha256', clash_client_ip() . '|' . strtolower(trim($username)));
    $stmt = $pdo->prepare('INSERT INTO login_attempts (key_hash, attempted_at) VALUES (:k, :t)');
    $stmt->execute([':k' => $key, ':t' => clash_now_ms()]);
}

function clash_clear_login_failures(PDO $pdo, string $username): void {
    $key = hash('sha256', clash_client_ip() . '|' . strtolower(trim($username)));
    $stmt = $pdo->prepare('DELETE FROM login_attempts WHERE key_hash = :k');
    $stmt->execute([':k' => $key]);
}

function clash_create_session(
    PDO $pdo,
    int $userId,
    string $deviceId,
    string $deviceName,
    string $platform
): array {
    $now = clash_now_ms();
    $expiresAt = $now + SESSION_TTL_MS;
    $token = bin2hex(random_bytes(32));
    $hash = clash_token_hash($token);

    $cleanPlatform = in_array($platform, ['android', 'web', 'desktop'], true) ? $platform : 'android';
    $cleanDeviceId = substr(trim($deviceId), 0, 120);
    if ($cleanDeviceId === '') {
        $cleanDeviceId = bin2hex(random_bytes(8));
    }

    $norm = clash_normalize_device($deviceName, $cleanPlatform);
    $baseName = $norm['baseName'];
    $modeTag = $norm['modeTag'];
    $deviceKey = $norm['deviceKey'];
    $ip = clash_client_ip();

    // Collect IP history & alias from any existing session of this same physical device before replacing it
    $prevStmt = $pdo->prepare(<<<'SQL'
SELECT id, last_ip, ip_history_json, device_alias
FROM sessions
WHERE user_id = :uid
  AND ((device_id = :did AND platform = :pf) OR device_key = :dk)
SQL);
    $prevStmt->execute([
        ':uid' => $userId,
        ':did' => $cleanDeviceId,
        ':pf' => $cleanPlatform,
        ':dk' => $deviceKey,
    ]);
    $mergedIps = [$ip];
    $savedAlias = clash_load_device_alias($pdo, $userId, $deviceKey);
    foreach ($prevStmt->fetchAll() as $prev) {
        $pHist = json_decode((string) ($prev['ip_history_json'] ?? '[]'), true);
        if (is_array($pHist)) {
            $mergedIps = array_merge($mergedIps, $pHist);
        }
        if (!empty($prev['last_ip'])) {
            $mergedIps[] = (string) $prev['last_ip'];
        }
        if ($savedAlias === '' && trim((string) ($prev['device_alias'] ?? '')) !== '') {
            $savedAlias = trim((string) $prev['device_alias']);
        }
    }
    $mergedIps = clash_merge_ip_history($mergedIps, $ip);

    // Replace previous sessions of the same device (whether by device_id or canonical device_key)
    $pdo->prepare(<<<'SQL'
DELETE FROM sessions
WHERE user_id = :uid
  AND ((device_id = :did AND platform = :pf) OR device_key = :dk)
SQL)->execute([
        ':uid' => $userId,
        ':did' => $cleanDeviceId,
        ':pf' => $cleanPlatform,
        ':dk' => $deviceKey,
    ]);

    // Purge expired sessions
    $pdo->prepare('DELETE FROM sessions WHERE expires_at < :now')
        ->execute([':now' => $now]);

    $stmt = $pdo->prepare(<<<'SQL'
INSERT INTO sessions (
    user_id, token_hash, device_id, device_name, device_key, device_alias, mode_tag,
    platform, last_ip, ip_history_json, last_seen_at, expires_at, created_at
)
VALUES (:uid, :th, :did, :dname, :dk, :alias, :mtag, :pf, :ip, :ips, :seen, :exp, :created)
SQL);
    $stmt->execute([
        ':uid' => $userId,
        ':th' => $hash,
        ':did' => $cleanDeviceId,
        ':dname' => $baseName,
        ':dk' => $deviceKey,
        ':alias' => $savedAlias,
        ':mtag' => $modeTag,
        ':pf' => $cleanPlatform,
        ':ip' => $ip,
        ':ips' => json_encode($mergedIps, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
        ':seen' => $now,
        ':exp' => $expiresAt,
        ':created' => $now,
    ]);

    $displayLabel = $savedAlias !== '' ? $savedAlias : $baseName;
    clash_log_event($pdo, $userId, 'login', $displayLabel, $ip, '设备登录成功');

    return [
        'token' => $token,
        'expiresAt' => $expiresAt,
        'deviceId' => $cleanDeviceId,
        'deviceName' => $displayLabel,
        'deviceKey' => $deviceKey,
    ];
}

function clash_require_auth(PDO $pdo, bool $requireAdmin = false): array {
    $token = clash_extract_token();
    if ($token === '') {
        clash_json_error(401, '未登录或登录已失效，请重新登录');
    }
    $now = clash_now_ms();
    $hash = clash_token_hash($token);
    $stmt = $pdo->prepare(<<<'SQL'
SELECT s.id AS session_id, s.device_id, s.device_name, s.device_key, s.device_alias, s.mode_tag,
       s.platform, s.last_ip, s.ip_history_json, s.last_seen_at, s.expires_at,
       u.id AS user_id, u.username, u.role, u.enabled, u.created_at
FROM sessions s
JOIN users u ON u.id = s.user_id
WHERE s.token_hash = :th
LIMIT 1
SQL);
    $stmt->execute([':th' => $hash]);
    $row = $stmt->fetch();
    if (!$row) {
        clash_json_error(401, '登录凭证无效或已在其他设备退出，请重新登录');
    }
    if ((int) $row['expires_at'] < $now) {
        run_ignore_busy(function () use ($pdo, $row): void {
            $pdo->prepare('DELETE FROM sessions WHERE id = :sid')->execute([':sid' => (int) $row['session_id']]);
        });
        clash_json_error(401, '登录已过期，请重新登录');
    }
    if ((int) $row['enabled'] !== 1) {
        clash_json_error(403, '该账号已被管理员禁用');
    }
    if ($requireAdmin && $row['role'] !== 'admin') {
        clash_json_error(403, '需要管理员权限');
    }

    $curIp = clash_client_ip();
    $prevIp = (string) ($row['last_ip'] ?? '');
    $prevSeen = (int) ($row['last_seen_at'] ?? 0);
    // Throttle heartbeat writes: skip UPDATE when IP hasn't changed and last_seen_at is < 60s old.
    // Eliminates SQLite write lock contention when the web UI loads several read endpoints concurrently.
    if ($curIp !== $prevIp || ($now - $prevSeen) >= 60_000) {
        $hist = json_decode((string) ($row['ip_history_json'] ?? '[]'), true);
        if (!is_array($hist)) $hist = [];
        $nextHist = clash_merge_ip_history($hist, $curIp);
        run_ignore_busy(function () use ($pdo, $now, $curIp, $nextHist, $row): void {
            $pdo->prepare('UPDATE sessions SET last_seen_at = :seen, last_ip = :ip, ip_history_json = :ips WHERE id = :sid')
                ->execute([
                    ':seen' => $now,
                    ':ip' => $curIp,
                    ':ips' => json_encode($nextHist, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':sid' => (int) $row['session_id'],
                ]);
        });
    }

    $alias = trim((string) ($row['device_alias'] ?? ''));
    $baseName = (string) $row['device_name'];
    $displayName = $alias !== '' ? $alias : $baseName;

    return [
        'sessionId' => (int) $row['session_id'],
        'deviceId' => (string) $row['device_id'],
        'deviceName' => $displayName,
        'rawDeviceName' => $baseName,
        'deviceKey' => (string) ($row['device_key'] ?? ''),
        'deviceAlias' => $alias,
        'modeTag' => (string) ($row['mode_tag'] ?? ''),
        'platform' => (string) $row['platform'],
        'userId' => (int) $row['user_id'],
        'username' => (string) $row['username'],
        'role' => (string) $row['role'],
        'ip' => $curIp,
    ];
}

function run_ignore_busy(callable $fn): void {
    try {
        clash_db_retry($fn, 3);
    } catch (Throwable $e) {
        if (!clash_is_busy_exception($e)) {
            error_log('[FhClashSync] ' . $e->getMessage());
        }
    }
}

function clash_validate_username(string $username): string {
    $u = trim($username);
    if (!preg_match('/^[A-Za-z0-9_.\-]{2,32}$/', $u)) {
        clash_json_error(400, '用户名需为 2-32 位字母、数字、下划线、点或短横线');
    }
    return $u;
}

function clash_validate_password(string $password): string {
    if (strlen($password) < 6 || strlen($password) > 128) {
        clash_json_error(400, '密码长度需在 6-128 位之间');
    }
    return $password;
}
