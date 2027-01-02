<?php
declare(strict_types=1);

/**
 * Authentication, session management, and rate limiting.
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
    $cleanDeviceId = substr(trim($deviceId), 0, 120);
    if ($cleanDeviceId === '') {
        $cleanDeviceId = bin2hex(random_bytes(8));
    }
    $cleanDeviceName = substr(trim($deviceName), 0, 120);
    if ($cleanDeviceName === '') {
        $cleanDeviceName = $platform === 'web' ? '网页浏览器' : 'Android 设备';
    }
    $cleanPlatform = in_array($platform, ['android', 'web', 'desktop'], true) ? $platform : 'android';
    $ip = clash_client_ip();

    // Reuse slot for the same user + device_id to avoid accumulating duplicate sessions
    $pdo->prepare('DELETE FROM sessions WHERE user_id = :uid AND device_id = :did AND platform = :pf')
        ->execute([':uid' => $userId, ':did' => $cleanDeviceId, ':pf' => $cleanPlatform]);
    // Purge expired sessions
    $pdo->prepare('DELETE FROM sessions WHERE expires_at < :now')
        ->execute([':now' => $now]);

    $stmt = $pdo->prepare(<<<'SQL'
INSERT INTO sessions (user_id, token_hash, device_id, device_name, platform, last_ip, last_seen_at, expires_at, created_at)
VALUES (:uid, :th, :did, :dname, :pf, :ip, :seen, :exp, :created)
SQL);
    $stmt->execute([
        ':uid' => $userId,
        ':th' => $hash,
        ':did' => $cleanDeviceId,
        ':dname' => $cleanDeviceName,
        ':pf' => $cleanPlatform,
        ':ip' => $ip,
        ':seen' => $now,
        ':exp' => $expiresAt,
        ':created' => $now,
    ]);

    return [
        'token' => $token,
        'expiresAt' => $expiresAt,
        'deviceId' => $cleanDeviceId,
        'deviceName' => $cleanDeviceName,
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
SELECT s.id AS session_id, s.device_id, s.device_name, s.platform, s.expires_at,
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
        $pdo->prepare('DELETE FROM sessions WHERE id = :sid')->execute([':sid' => (int) $row['session_id']]);
        clash_json_error(401, '登录已过期，请重新登录');
    }
    if ((int) $row['enabled'] !== 1) {
        clash_json_error(403, '该账号已被管理员禁用');
    }
    if ($requireAdmin && $row['role'] !== 'admin') {
        clash_json_error(403, '需要管理员权限');
    }

    // Refresh last_seen_at asynchronously/lightweight
    $pdo->prepare('UPDATE sessions SET last_seen_at = :seen, last_ip = :ip WHERE id = :sid')
        ->execute([
            ':seen' => $now,
            ':ip' => clash_client_ip(),
            ':sid' => (int) $row['session_id'],
        ]);

    return [
        'sessionId' => (int) $row['session_id'],
        'deviceId' => (string) $row['device_id'],
        'deviceName' => (string) $row['device_name'],
        'platform' => (string) $row['platform'],
        'userId' => (int) $row['user_id'],
        'username' => (string) $row['username'],
        'role' => (string) $row['role'],
    ];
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
