<?php
declare(strict_types=1);

/**
 * FhClash Cloud Sync REST API (diwx.cn/clash/api/*)
 */

header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store, no-cache, must-revalidate');
header('X-Content-Type-Options: nosniff');
header('Access-Control-Allow-Origin: *');
header('Access-Control-Allow-Headers: Content-Type, Authorization, X-Auth-Token');
header('Access-Control-Allow-Methods: GET, POST, PATCH, DELETE, OPTIONS');

if (($_SERVER['REQUEST_METHOD'] ?? 'GET') === 'OPTIONS') {
    http_response_code(204);
    exit;
}

require_once __DIR__ . '/lib/db.php';
require_once __DIR__ . '/lib/auth.php';
require_once __DIR__ . '/lib/sync.php';

function clash_json_ok($data = null, int $status = 200): void {
    http_response_code($status);
    echo json_encode([
        'ok' => true,
        'data' => $data,
    ], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function clash_json_error(int $status, string $message, array $extra = []): void {
    http_response_code($status);
    echo json_encode(array_merge([
        'ok' => false,
        'error' => $message,
    ], $extra), JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function clash_read_json_body(): array {
    $raw = file_get_contents('php://input');
    if ($raw === false || trim($raw) === '') {
        return [];
    }
    if (strlen($raw) > 8 * 1024 * 1024) {
        clash_json_error(413, '请求体过大（上限 8MB）');
    }
    $data = json_decode($raw, true);
    if (!is_array($data)) {
        clash_json_error(400, '请求体不是有效的 JSON');
    }
    return $data;
}

function clash_resolve_route(): string {
    if (isset($_GET['r']) && is_string($_GET['r']) && trim($_GET['r']) !== '') {
        return '/' . trim($_GET['r'], '/');
    }
    if (!empty($_SERVER['PATH_INFO'])) {
        return '/' . trim((string) $_SERVER['PATH_INFO'], '/');
    }
    $uriPath = (string) parse_url((string) ($_SERVER['REQUEST_URI'] ?? '/'), PHP_URL_PATH);
    if (preg_match('#/clash/api(?:\.php)?(.*)$#', $uriPath, $m)) {
        return '/' . trim($m[1], '/');
    }
    return '/';
}

try {
    $method = strtoupper((string) ($_SERVER['REQUEST_METHOD'] ?? 'GET'));
    $route = clash_resolve_route();
    $pdo = clash_db();

    // ---------- Public routes ----------
    if ($method === 'GET' && ($route === '/health' || $route === '/')) {
        clash_json_ok([
            'service' => 'FhClash Cloud Sync',
            'version' => CLASH_SYNC_VERSION,
            'serverTime' => clash_now_ms(),
            'registrationEnabled' => false,
        ]);
    }

    if ($method === 'POST' && $route === '/auth/login') {
        $body = clash_read_json_body();
        $username = trim((string) ($body['username'] ?? ''));
        $password = (string) ($body['password'] ?? '');
        $deviceId = (string) ($body['deviceId'] ?? '');
        $deviceName = (string) ($body['deviceName'] ?? '');
        $platform = (string) ($body['platform'] ?? 'android');

        if ($username === '' || $password === '') {
            clash_json_error(400, '请输入用户名和密码');
        }
        if (!clash_check_rate_limit($pdo, $username)) {
            clash_json_error(429, '尝试次数过多，请 15 分钟后再试');
        }

        $stmt = $pdo->prepare('SELECT id, username, password_hash, role, enabled FROM users WHERE username = :u LIMIT 1');
        $stmt->execute([':u' => $username]);
        $user = $stmt->fetch();

        if (!$user || !password_verify($password, (string) $user['password_hash'])) {
            clash_record_login_failure($pdo, $username);
            clash_json_error(401, '用户名或密码错误');
        }
        if ((int) $user['enabled'] !== 1) {
            clash_json_error(403, '该账号已被管理员禁用');
        }

        clash_clear_login_failures($pdo, $username);
        clash_ensure_sync_row($pdo, (int) $user['id']);
        $session = clash_create_session($pdo, (int) $user['id'], $deviceId, $deviceName, $platform);

        clash_json_ok([
            'token' => $session['token'],
            'expiresAt' => $session['expiresAt'],
            'deviceId' => $session['deviceId'],
            'deviceName' => $session['deviceName'],
            'user' => [
                'id' => (int) $user['id'],
                'username' => (string) $user['username'],
                'role' => (string) $user['role'],
            ],
        ]);
    }

    // ---------- Authenticated routes ----------
    if ($method === 'POST' && $route === '/auth/logout') {
        $auth = clash_require_auth($pdo);
        $pdo->prepare('DELETE FROM sessions WHERE id = :sid')->execute([':sid' => $auth['sessionId']]);
        clash_log_event($pdo, $auth['userId'], 'logout', $auth['deviceName'], $auth['ip'], '主动退出登录');
        clash_json_ok(['loggedOut' => true]);
    }

    if ($method === 'GET' && $route === '/auth/me') {
        $auth = clash_require_auth($pdo);
        clash_json_ok([
            'user' => [
                'id' => $auth['userId'],
                'username' => $auth['username'],
                'role' => $auth['role'],
            ],
            'deviceId' => $auth['deviceId'],
            'deviceName' => $auth['deviceName'],
            'platform' => $auth['platform'],
        ]);
    }

    if ($method === 'POST' && $route === '/auth/password') {
        $auth = clash_require_auth($pdo);
        $body = clash_read_json_body();
        $oldPassword = (string) ($body['oldPassword'] ?? '');
        $newPassword = clash_validate_password((string) ($body['newPassword'] ?? ''));
        $revokeOthers = !empty($body['revokeOtherSessions']);

        $stmt = $pdo->prepare('SELECT password_hash FROM users WHERE id = :uid');
        $stmt->execute([':uid' => $auth['userId']]);
        $row = $stmt->fetch();
        if (!$row || !password_verify($oldPassword, (string) $row['password_hash'])) {
            clash_json_error(400, '当前密码不正确');
        }

        $newHash = password_hash($newPassword, PASSWORD_DEFAULT);
        $pdo->prepare('UPDATE users SET password_hash = :ph, updated_at = :t WHERE id = :uid')
            ->execute([':ph' => $newHash, ':t' => clash_now_ms(), ':uid' => $auth['userId']]);

        if ($revokeOthers) {
            $pdo->prepare('DELETE FROM sessions WHERE user_id = :uid AND id != :sid')
                ->execute([':uid' => $auth['userId'], ':sid' => $auth['sessionId']]);
        }
        clash_log_event(
            $pdo,
            $auth['userId'],
            'password',
            $auth['deviceName'],
            $auth['ip'],
            $revokeOthers ? '修改密码并强制其他设备下线' : '修改账号密码'
        );
        clash_json_ok(['changed' => true]);
    }

    if ($method === 'GET' && $route === '/auth/sessions') {
        $auth = clash_require_auth($pdo);
        $stmt = $pdo->prepare(<<<'SQL'
SELECT id, device_id, device_name, device_key, device_alias, mode_tag,
       platform, last_ip, ip_history_json, last_seen_at, created_at
FROM sessions
WHERE user_id = :uid AND expires_at >= :now
ORDER BY last_seen_at DESC
SQL);
        $stmt->execute([':uid' => $auth['userId'], ':now' => clash_now_ms()]);
        $rows = $stmt->fetchAll();
        $items = [];
        foreach ($rows as $r) {
            $ips = json_decode((string) ($r['ip_history_json'] ?? '[]'), true);
            if (!is_array($ips) || empty($ips)) {
                $ips = !empty($r['last_ip']) ? [(string) $r['last_ip']] : [];
            }
            $alias = trim((string) ($r['device_alias'] ?? ''));
            $rawName = (string) $r['device_name'];
            $items[] = [
                'id' => (int) $r['id'],
                'deviceId' => (string) $r['device_id'],
                'deviceName' => $alias !== '' ? $alias : $rawName,
                'rawDeviceName' => $rawName,
                'deviceAlias' => $alias,
                'deviceKey' => (string) ($r['device_key'] ?? ''),
                'modeTag' => (string) ($r['mode_tag'] ?? ''),
                'platform' => (string) $r['platform'],
                'lastIp' => (string) $r['last_ip'],
                'ipHistory' => $ips,
                'lastSeenAt' => (int) $r['last_seen_at'],
                'createdAt' => (int) $r['created_at'],
                'isCurrent' => ((int) $r['id'] === $auth['sessionId']),
            ];
        }
        clash_json_ok(['sessions' => $items]);
    }

    if ($method === 'PATCH' && preg_match('#^/auth/sessions/(\d+)$#', $route, $m)) {
        $auth = clash_require_auth($pdo);
        $sid = (int) $m[1];
        $body = clash_read_json_body();
        $alias = trim((string) ($body['alias'] ?? ''));

        $stmt = $pdo->prepare('SELECT id, device_key, device_name FROM sessions WHERE id = :sid AND user_id = :uid LIMIT 1');
        $stmt->execute([':sid' => $sid, ':uid' => $auth['userId']]);
        $row = $stmt->fetch();
        if (!$row) {
            clash_json_error(404, '设备会话不存在');
        }
        $dk = (string) ($row['device_key'] ?? '');
        if ($dk === '') {
            $norm = clash_normalize_device((string) $row['device_name'], 'android');
            $dk = $norm['deviceKey'];
        }
        clash_save_device_alias($pdo, $auth['userId'], $dk, $alias);
        clash_json_ok(['updated' => true, 'alias' => $alias]);
    }

    if ($method === 'POST' && $route === '/auth/sessions/dedupe') {
        $auth = clash_require_auth($pdo);
        $removed = clash_dedupe_sessions($pdo, $auth['userId']);
        clash_json_ok(['removed' => $removed]);
    }

    if ($method === 'POST' && $route === '/auth/sessions/revoke-others') {
        $auth = clash_require_auth($pdo);
        $stmt = $pdo->prepare('DELETE FROM sessions WHERE user_id = :uid AND id != :sid');
        $stmt->execute([':uid' => $auth['userId'], ':sid' => $auth['sessionId']]);
        $count = $stmt->rowCount();
        clash_log_event($pdo, $auth['userId'], 'revoke', $auth['deviceName'], $auth['ip'], "踢下线其余 {$count} 台设备");
        clash_json_ok(['revokedCount' => $count]);
    }

    if ($method === 'DELETE' && preg_match('#^/auth/sessions/(\d+)$#', $route, $m)) {
        $auth = clash_require_auth($pdo);
        $sid = (int) $m[1];
        $stmt = $pdo->prepare('SELECT device_name, device_alias FROM sessions WHERE id = :sid AND user_id = :uid LIMIT 1');
        $stmt->execute([':sid' => $sid, ':uid' => $auth['userId']]);
        $target = $stmt->fetch();
        $pdo->prepare('DELETE FROM sessions WHERE id = :sid AND user_id = :uid')
            ->execute([':sid' => $sid, ':uid' => $auth['userId']]);
        if ($target) {
            $label = trim((string) ($target['device_alias'] ?: $target['device_name']));
            clash_log_event($pdo, $auth['userId'], 'revoke', $auth['deviceName'], $auth['ip'], "将设备「{$label}」踢下线");
        }
        clash_json_ok(['revoked' => true]);
    }

    // ---------- Sync routes ----------
    if ($method === 'GET' && $route === '/sync/meta') {
        $auth = clash_require_auth($pdo);
        clash_ensure_sync_row($pdo, $auth['userId']);
        $stmt = $pdo->prepare('SELECT revision, updated_at, updated_by_device, profiles_json FROM sync_states WHERE user_id = :uid');
        $stmt->execute([':uid' => $auth['userId']]);
        $row = $stmt->fetch();
        $profiles = json_decode((string) ($row['profiles_json'] ?? '[]'), true);
        clash_json_ok([
            'revision' => (int) ($row['revision'] ?? 0),
            'updatedAt' => (int) ($row['updated_at'] ?? 0),
            'updatedByDevice' => (string) ($row['updated_by_device'] ?? ''),
            'profileCount' => is_array($profiles) ? count($profiles) : 0,
            'serverTime' => clash_now_ms(),
        ]);
    }

    if ($method === 'GET' && $route === '/sync/pull') {
        $auth = clash_require_auth($pdo);
        $snapshot = clash_read_sync_snapshot($pdo, $auth['userId']);
        clash_json_ok($snapshot);
    }

    if ($method === 'GET' && $route === '/sync/logs') {
        $auth = clash_require_auth($pdo);
        $stmt = $pdo->prepare(<<<'SQL'
SELECT id, action, device_name, ip, detail, created_at
FROM sync_logs
WHERE user_id = :uid
ORDER BY id DESC
LIMIT 30
SQL);
        $stmt->execute([':uid' => $auth['userId']]);
        $logs = [];
        foreach ($stmt->fetchAll() as $r) {
            $logs[] = [
                'id' => (int) $r['id'],
                'action' => (string) $r['action'],
                'deviceName' => (string) $r['device_name'],
                'ip' => (string) $r['ip'],
                'detail' => (string) $r['detail'],
                'createdAt' => (int) $r['created_at'],
            ];
        }
        clash_json_ok(['logs' => $logs]);
    }

    if ($method === 'POST' && $route === '/sync/push') {
        $auth = clash_require_auth($pdo);
        $body = clash_read_json_body();
        $baseRevision = isset($body['baseRevision']) ? (int) $body['baseRevision'] : -1;
        $force = !empty($body['force']);

        $profiles = clash_sanitize_profiles($body['profiles'] ?? []);
        $deletedProfiles = clash_sanitize_deleted_profiles($body['deletedProfiles'] ?? []);
        $activeId = substr(trim((string) ($body['activeId'] ?? '')), 0, 64);
        $activeUpdatedAt = max(0, (int) ($body['activeUpdatedAt'] ?? 0));
        $selectedNodes = clash_sanitize_selected_nodes($body['selectedNodes'] ?? []);
        $selectionsUpdatedAt = max(0, (int) ($body['selectionsUpdatedAt'] ?? 0));
        $settings = clash_sanitize_settings($body['settings'] ?? []);
        $settingsUpdatedAt = max(0, (int) ($body['settingsUpdatedAt'] ?? 0));

        if ($activeId !== '') {
            $exists = false;
            foreach ($profiles as $p) {
                if ($p['id'] === $activeId) {
                    $exists = true;
                    break;
                }
            }
            if (!$exists) {
                $activeId = count($profiles) > 0 ? $profiles[0]['id'] : '';
            }
        }

        $now = clash_now_ms();
        $result = clash_db_retry(function () use (
            $pdo, $auth, $force, $baseRevision, $now, $profiles, $deletedProfiles,
            $activeId, $activeUpdatedAt, $selectedNodes, $selectionsUpdatedAt, $settings, $settingsUpdatedAt
        ) {
            $pdo->exec('BEGIN IMMEDIATE');
            try {
                clash_ensure_sync_row($pdo, $auth['userId']);
                $stmt = $pdo->prepare('SELECT revision FROM sync_states WHERE user_id = :uid LIMIT 1');
                $stmt->execute([':uid' => $auth['userId']]);
                $currentRev = (int) $stmt->fetchColumn();

                if (!$force && $baseRevision >= 0 && $currentRev > $baseRevision) {
                    $pdo->exec('ROLLBACK');
                    $latest = clash_read_sync_snapshot($pdo, $auth['userId']);
                    return ['conflict' => true, 'latest' => $latest];
                }

                $nextRev = $currentRev + 1;
                $upd = $pdo->prepare(<<<'SQL'
UPDATE sync_states
SET revision = :rev,
    updated_at = :now,
    updated_by_device = :dev,
    profiles_json = :profiles,
    deleted_profiles_json = :deleted,
    active_id = :active_id,
    active_updated_at = :active_at,
    selected_nodes_json = :selected,
    selections_updated_at = :sel_at,
    settings_json = :settings,
    settings_updated_at = :set_at
WHERE user_id = :uid
SQL);
                $upd->execute([
                    ':rev' => $nextRev,
                    ':now' => $now,
                    ':dev' => $auth['deviceName'],
                    ':profiles' => json_encode($profiles, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':deleted' => json_encode((object) $deletedProfiles, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':active_id' => $activeId,
                    ':active_at' => $activeUpdatedAt > 0 ? $activeUpdatedAt : $now,
                    ':selected' => json_encode((object) $selectedNodes, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':sel_at' => $selectionsUpdatedAt > 0 ? $selectionsUpdatedAt : $now,
                    ':settings' => json_encode((object) $settings, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':set_at' => $settingsUpdatedAt > 0 ? $settingsUpdatedAt : $now,
                    ':uid' => $auth['userId'],
                ]);
                $pdo->exec('COMMIT');
                return ['conflict' => false, 'revision' => $nextRev];
            } catch (Throwable $e) {
                if ($pdo->inTransaction()) {
                    $pdo->exec('ROLLBACK');
                }
                throw $e;
            }
        });

        if (!empty($result['conflict'])) {
            clash_json_error(409, '云端配置已有更新版本，请先合并同步', [
                'code' => 'REVISION_CONFLICT',
                'serverSnapshot' => $result['latest'],
            ]);
        }
        $nextRev = (int) $result['revision'];

        $totalNodes = 0;
        foreach ($profiles as $p) {
            $totalNodes += (int) ($p['nodeCount'] ?? 0);
        }
        $summary = '同步上传 ' . count($profiles) . " 个配置（共 {$totalNodes} 个节点）";
        clash_log_event($pdo, $auth['userId'], 'sync_push', $auth['deviceName'], $auth['ip'], $summary);

        clash_json_ok([
            'revision' => $nextRev,
            'updatedAt' => $now,
            'updatedByDevice' => $auth['deviceName'],
            'profileCount' => count($profiles),
        ]);
    }

    if ($method === 'POST' && $route === '/web/fetch-sub') {
        clash_require_auth($pdo);
        $body = clash_read_json_body();
        $url = trim((string) ($body['url'] ?? ''));
        if ($url === '') {
            clash_json_error(400, '请输入订阅链接');
        }
        $fetched = clash_fetch_subscription_url($url);
        clash_json_ok($fetched);
    }

    // ---------- Admin routes ----------
    if ($method === 'GET' && $route === '/admin/overview') {
        clash_require_auth($pdo, true);
        $now = clash_now_ms();
        $totalUsers = (int) $pdo->query('SELECT COUNT(*) FROM users')->fetchColumn();
        $enabledUsers = (int) $pdo->query('SELECT COUNT(*) FROM users WHERE enabled = 1')->fetchColumn();
        $sessStmt = $pdo->prepare('SELECT COUNT(*) FROM sessions WHERE expires_at >= :now');
        $sessStmt->execute([':now' => $now]);
        $activeSessions = (int) $sessStmt->fetchColumn();
        $dbBytes = is_file(CLASH_DB_PATH) ? (int) filesize(CLASH_DB_PATH) : 0;

        clash_json_ok([
            'totalUsers' => $totalUsers,
            'enabledUsers' => $enabledUsers,
            'activeSessions' => $activeSessions,
            'dbBytes' => $dbBytes,
            'phpVersion' => PHP_VERSION,
            'serviceVersion' => CLASH_SYNC_VERSION,
            'serverTime' => $now,
        ]);
    }

    if ($method === 'GET' && $route === '/admin/users') {
        clash_require_auth($pdo, true);
        $now = clash_now_ms();
        $stmt = $pdo->prepare(<<<'SQL'
SELECT u.id, u.username, u.role, u.enabled, u.created_at, u.updated_at,
       COALESCE(s.revision, 0) AS revision,
       COALESCE(s.updated_at, 0) AS sync_updated_at,
       COALESCE(s.profiles_json, '[]') AS profiles_json,
       (SELECT COUNT(*) FROM sessions sess WHERE sess.user_id = u.id AND sess.expires_at >= :now) AS active_sessions
FROM users u
LEFT JOIN sync_states s ON s.user_id = u.id
ORDER BY u.id ASC
SQL);
        $stmt->execute([':now' => $now]);
        $rows = $stmt->fetchAll();
        $users = [];
        foreach ($rows as $r) {
            $plist = json_decode((string) $r['profiles_json'], true);
            $nodeSum = 0;
            if (is_array($plist)) {
                foreach ($plist as $p) {
                    $nodeSum += (int) ($p['nodeCount'] ?? 0);
                }
            }
            $users[] = [
                'id' => (int) $r['id'],
                'username' => (string) $r['username'],
                'role' => (string) $r['role'],
                'enabled' => ((int) $r['enabled'] === 1),
                'createdAt' => (int) $r['created_at'],
                'updatedAt' => (int) $r['updated_at'],
                'revision' => (int) $r['revision'],
                'syncUpdatedAt' => (int) $r['sync_updated_at'],
                'profileCount' => is_array($plist) ? count($plist) : 0,
                'nodeCount' => $nodeSum,
                'activeSessions' => (int) $r['active_sessions'],
            ];
        }
        clash_json_ok(['users' => $users]);
    }

    if ($method === 'POST' && $route === '/admin/users') {
        clash_require_auth($pdo, true);
        $body = clash_read_json_body();
        $username = clash_validate_username((string) ($body['username'] ?? ''));
        $password = clash_validate_password((string) ($body['password'] ?? ''));
        $role = (($body['role'] ?? 'user') === 'admin') ? 'admin' : 'user';
        $now = clash_now_ms();

        $exists = $pdo->prepare('SELECT id FROM users WHERE username = :u LIMIT 1');
        $exists->execute([':u' => $username]);
        if ($exists->fetch()) {
            clash_json_error(409, '该用户名已存在');
        }

        $hash = password_hash($password, PASSWORD_DEFAULT);
        $stmt = $pdo->prepare(<<<'SQL'
INSERT INTO users (username, password_hash, role, enabled, created_at, updated_at)
VALUES (:u, :ph, :role, 1, :c, :m)
SQL);
        $stmt->execute([
            ':u' => $username,
            ':ph' => $hash,
            ':role' => $role,
            ':c' => $now,
            ':m' => $now,
        ]);
        $uid = (int) $pdo->lastInsertId();
        clash_ensure_sync_row($pdo, $uid);

        clash_json_ok([
            'id' => $uid,
            'username' => $username,
            'role' => $role,
            'enabled' => true,
        ], 201);
    }

    if ($method === 'POST' && preg_match('#^/admin/users/(\d+)/revoke-sessions$#', $route, $m)) {
        $auth = clash_require_auth($pdo, true);
        $targetId = (int) $m[1];
        if ($targetId === $auth['userId']) {
            $stmt = $pdo->prepare('DELETE FROM sessions WHERE user_id = :id AND id != :sid');
            $stmt->execute([':id' => $targetId, ':sid' => $auth['sessionId']]);
        } else {
            $stmt = $pdo->prepare('DELETE FROM sessions WHERE user_id = :id');
            $stmt->execute([':id' => $targetId]);
        }
        clash_json_ok(['revokedCount' => $stmt->rowCount()]);
    }

    if ($method === 'GET' && preg_match('#^/admin/users/(\d+)/profiles$#', $route, $m)) {
        clash_require_auth($pdo, true);
        $targetId = (int) $m[1];
        $uStmt = $pdo->prepare('SELECT id, username FROM users WHERE id = :id LIMIT 1');
        $uStmt->execute([':id' => $targetId]);
        $targetUser = $uStmt->fetch();
        if (!$targetUser) {
            clash_json_error(404, '目标用户不存在');
        }
        $snap = clash_read_sync_snapshot($pdo, $targetId);
        $list = [];
        foreach ($snap['profiles'] as $p) {
            $list[] = [
                'id' => (string) ($p['id'] ?? ''),
                'name' => (string) ($p['name'] ?? '未命名配置'),
                'kind' => (string) ($p['kind'] ?? 'yaml'),
                'url' => (string) ($p['url'] ?? ''),
                'nodeCount' => (int) ($p['nodeCount'] ?? 0),
                'updatedAt' => (int) ($p['updatedAt'] ?? 0),
                'upload' => (int) ($p['upload'] ?? 0),
                'download' => (int) ($p['download'] ?? 0),
                'total' => (int) ($p['total'] ?? 0),
                'expire' => (int) ($p['expire'] ?? 0),
                'isActive' => ((string) ($p['id'] ?? '') === $snap['activeId']),
            ];
        }
        clash_json_ok([
            'user' => [
                'id' => (int) $targetUser['id'],
                'username' => (string) $targetUser['username'],
            ],
            'activeId' => $snap['activeId'],
            'profiles' => $list,
        ]);
    }

    if ($method === 'POST' && preg_match('#^/admin/users/(\d+)/assign-profile$#', $route, $m)) {
        $auth = clash_require_auth($pdo, true);
        $targetId = (int) $m[1];
        $body = clash_read_json_body();

        $uStmt = $pdo->prepare('SELECT id, username FROM users WHERE id = :id LIMIT 1');
        $uStmt->execute([':id' => $targetId]);
        $targetUser = $uStmt->fetch();
        if (!$targetUser) {
            clash_json_error(404, '目标用户不存在');
        }

        $name = trim((string) ($body['name'] ?? ''));
        $kind = (string) ($body['kind'] ?? 'yaml');
        if (!in_array($kind, ['url', 'links', 'yaml'], true)) {
            $kind = 'yaml';
        }
        $url = trim((string) ($body['url'] ?? ''));
        $content = trim((string) ($body['content'] ?? ''));
        $setActive = !array_key_exists('setActive', $body) || !empty($body['setActive']);
        $replaceSameName = !empty($body['replaceSameName']);
        $upload = max(0, (int) ($body['upload'] ?? 0));
        $download = max(0, (int) ($body['download'] ?? 0));
        $total = max(0, (int) ($body['total'] ?? 0));
        $expire = max(0, (int) ($body['expire'] ?? 0));

        // If admin supplied a subscription URL without pre-fetched content, fetch it on the server.
        if ($kind === 'url' && $url !== '' && $content === '') {
            $fetched = clash_fetch_subscription_url($url);
            $content = trim((string) ($fetched['content'] ?? ''));
            if ($name === '' && !empty($fetched['title'])) {
                $name = (string) $fetched['title'];
            }
            $upload = (int) ($fetched['upload'] ?? 0);
            $download = (int) ($fetched['download'] ?? 0);
            $total = (int) ($fetched['total'] ?? 0);
            $expire = (int) ($fetched['expire'] ?? 0);
        }

        if ($content === '') {
            clash_json_error(400, '分配的节点内容不能为空');
        }
        if ($name === '') {
            $name = '管理员分配节点';
        }
        $nodeCount = clash_estimate_node_count($content);
        $now = clash_now_ms();

        $assigned = clash_db_retry(function () use (
            $pdo, $auth, $targetId, $name, $kind, $url, $content,
            $upload, $download, $total, $expire, $nodeCount, $setActive, $replaceSameName, $now
        ) {
            $pdo->exec('BEGIN IMMEDIATE');
            try {
                clash_ensure_sync_row($pdo, $targetId);
                $snap = clash_read_sync_snapshot($pdo, $targetId);
                $profiles = is_array($snap['profiles']) ? $snap['profiles'] : [];
                $deleted = is_object($snap['deletedProfiles'])
                    ? (array) $snap['deletedProfiles']
                    : (is_array($snap['deletedProfiles']) ? $snap['deletedProfiles'] : []);

                $profileId = '';
                $replacedIdx = -1;
                if ($replaceSameName) {
                    foreach ($profiles as $idx => $existing) {
                        if (trim((string) ($existing['name'] ?? '')) === $name) {
                            $replacedIdx = $idx;
                            $profileId = (string) ($existing['id'] ?? '');
                            break;
                        }
                    }
                }
                if ($profileId === '') {
                    $profileId = substr(bin2hex(random_bytes(4)), 0, 8);
                }

                $newItem = [
                    'id' => $profileId,
                    'name' => substr($name, 0, 120),
                    'kind' => $kind,
                    'url' => $kind === 'url' ? substr($url, 0, 2048) : '',
                    'content' => $content,
                    'updatedAt' => $now,
                    'upload' => $upload,
                    'download' => $download,
                    'total' => $total,
                    'expire' => $expire,
                    'nodeCount' => $nodeCount,
                ];

                if ($replacedIdx >= 0) {
                    $profiles[$replacedIdx] = $newItem;
                } else {
                    $profiles[] = $newItem;
                }
                unset($deleted[$profileId]);

                $activeId = (string) ($snap['activeId'] ?? '');
                $activeAt = (int) ($snap['activeUpdatedAt'] ?? 0);
                if ($setActive || $activeId === '') {
                    $activeId = $profileId;
                    $activeAt = $now;
                }

                $nextRev = ((int) $snap['revision']) + 1;
                $upd = $pdo->prepare(<<<'SQL'
UPDATE sync_states
SET revision = :rev,
    updated_at = :now,
    updated_by_device = :dev,
    profiles_json = :profiles,
    deleted_profiles_json = :deleted,
    active_id = :active_id,
    active_updated_at = :active_at
WHERE user_id = :uid
SQL);
                $upd->execute([
                    ':rev' => $nextRev,
                    ':now' => $now,
                    ':dev' => '管理员 ' . $auth['username'],
                    ':profiles' => json_encode(array_values($profiles), JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':deleted' => json_encode((object) $deleted, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':active_id' => $activeId,
                    ':active_at' => $activeAt,
                    ':uid' => $targetId,
                ]);
                $pdo->exec('COMMIT');
                return ['profile' => $newItem, 'revision' => $nextRev, 'replaced' => $replacedIdx >= 0];
            } catch (Throwable $e) {
                if ($pdo->inTransaction()) {
                    $pdo->exec('ROLLBACK');
                }
                throw $e;
            }
        });

        $verb = $assigned['replaced'] ? '更新分配了' : '分配了';
        clash_log_event(
            $pdo,
            $targetId,
            'assign',
            '管理员 ' . $auth['username'],
            $auth['ip'],
            "管理员{$verb}配置「{$name}」（{$nodeCount} 节点）"
        );
        if ($targetId !== $auth['userId']) {
            clash_log_event(
                $pdo,
                $auth['userId'],
                'assign',
                $auth['deviceName'],
                $auth['ip'],
                "向用户「{$targetUser['username']}」{$verb}配置「{$name}」（{$nodeCount} 节点）"
            );
        }

        clash_json_ok([
            'profile' => [
                'id' => $assigned['profile']['id'],
                'name' => $assigned['profile']['name'],
                'kind' => $assigned['profile']['kind'],
                'nodeCount' => $assigned['profile']['nodeCount'],
                'updatedAt' => $assigned['profile']['updatedAt'],
            ],
            'revision' => $assigned['revision'],
            'replaced' => $assigned['replaced'],
        ], 201);
    }

    if ($method === 'DELETE' && preg_match('#^/admin/users/(\d+)/profiles/([A-Za-z0-9_\-]+)$#', $route, $m)) {
        $auth = clash_require_auth($pdo, true);
        $targetId = (int) $m[1];
        $profileId = $m[2];

        $uStmt = $pdo->prepare('SELECT id, username FROM users WHERE id = :id LIMIT 1');
        $uStmt->execute([':id' => $targetId]);
        $targetUser = $uStmt->fetch();
        if (!$targetUser) {
            clash_json_error(404, '目标用户不存在');
        }

        $now = clash_now_ms();
        $removedName = clash_db_retry(function () use ($pdo, $auth, $targetId, $profileId, $now) {
            $pdo->exec('BEGIN IMMEDIATE');
            try {
                clash_ensure_sync_row($pdo, $targetId);
                $snap = clash_read_sync_snapshot($pdo, $targetId);
                $profiles = is_array($snap['profiles']) ? $snap['profiles'] : [];
                $deleted = is_object($snap['deletedProfiles'])
                    ? (array) $snap['deletedProfiles']
                    : (is_array($snap['deletedProfiles']) ? $snap['deletedProfiles'] : []);
                $selected = is_object($snap['selectedNodes'])
                    ? (array) $snap['selectedNodes']
                    : (is_array($snap['selectedNodes']) ? $snap['selectedNodes'] : []);

                $foundName = '';
                $nextProfiles = [];
                foreach ($profiles as $p) {
                    if ((string) ($p['id'] ?? '') === $profileId) {
                        $foundName = (string) ($p['name'] ?? $profileId);
                        continue;
                    }
                    $nextProfiles[] = $p;
                }
                if ($foundName === '') {
                    $pdo->exec('ROLLBACK');
                    return null;
                }
                $deleted[$profileId] = $now;
                unset($selected[$profileId]);

                $activeId = (string) ($snap['activeId'] ?? '');
                $activeAt = (int) ($snap['activeUpdatedAt'] ?? 0);
                if ($activeId === $profileId) {
                    $activeId = count($nextProfiles) > 0 ? (string) $nextProfiles[0]['id'] : '';
                    $activeAt = $now;
                }

                $nextRev = ((int) $snap['revision']) + 1;
                $upd = $pdo->prepare(<<<'SQL'
UPDATE sync_states
SET revision = :rev,
    updated_at = :now,
    updated_by_device = :dev,
    profiles_json = :profiles,
    deleted_profiles_json = :deleted,
    active_id = :active_id,
    active_updated_at = :active_at,
    selected_nodes_json = :selected,
    selections_updated_at = :sel_at
WHERE user_id = :uid
SQL);
                $upd->execute([
                    ':rev' => $nextRev,
                    ':now' => $now,
                    ':dev' => '管理员 ' . $auth['username'],
                    ':profiles' => json_encode($nextProfiles, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':deleted' => json_encode((object) $deleted, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':active_id' => $activeId,
                    ':active_at' => $activeAt,
                    ':selected' => json_encode((object) $selected, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                    ':sel_at' => $now,
                    ':uid' => $targetId,
                ]);
                $pdo->exec('COMMIT');
                return $foundName;
            } catch (Throwable $e) {
                if ($pdo->inTransaction()) {
                    $pdo->exec('ROLLBACK');
                }
                throw $e;
            }
        });

        if ($removedName === null) {
            clash_json_error(404, '目标用户下未找到该配置');
        }

        clash_log_event(
            $pdo,
            $targetId,
            'revoke_profile',
            '管理员 ' . $auth['username'],
            $auth['ip'],
            "管理员收回了配置「{$removedName}」"
        );
        if ($targetId !== $auth['userId']) {
            clash_log_event(
                $pdo,
                $auth['userId'],
                'revoke_profile',
                $auth['deviceName'],
                $auth['ip'],
                "从用户「{$targetUser['username']}」收回了配置「{$removedName}」"
            );
        }

        clash_json_ok(['removed' => true, 'name' => $removedName]);
    }

    if ($method === 'PATCH' && preg_match('#^/admin/users/(\d+)$#', $route, $m)) {
        $auth = clash_require_auth($pdo, true);
        $targetId = (int) $m[1];
        $body = clash_read_json_body();

        $stmt = $pdo->prepare('SELECT id, username, role, enabled FROM users WHERE id = :id LIMIT 1');
        $stmt->execute([':id' => $targetId]);
        $target = $stmt->fetch();
        if (!$target) {
            clash_json_error(404, '用户不存在');
        }

        $newRole = isset($body['role'])
            ? (($body['role'] === 'admin') ? 'admin' : 'user')
            : (string) $target['role'];
        $newEnabled = array_key_exists('enabled', $body)
            ? (!empty($body['enabled']) ? 1 : 0)
            : (int) $target['enabled'];

        if ($targetId === $auth['userId'] && ($newEnabled === 0 || $newRole !== 'admin')) {
            clash_json_error(400, '不能禁用自己或取消自己的管理员权限');
        }

        $now = clash_now_ms();
        if (isset($body['password']) && (string) $body['password'] !== '') {
            $pwd = clash_validate_password((string) $body['password']);
            $hash = password_hash($pwd, PASSWORD_DEFAULT);
            $pdo->prepare('UPDATE users SET password_hash = :ph, role = :r, enabled = :e, updated_at = :t WHERE id = :id')
                ->execute([':ph' => $hash, ':r' => $newRole, ':e' => $newEnabled, ':t' => $now, ':id' => $targetId]);
            $pdo->prepare('DELETE FROM sessions WHERE user_id = :id')->execute([':id' => $targetId]);
        } else {
            $pdo->prepare('UPDATE users SET role = :r, enabled = :e, updated_at = :t WHERE id = :id')
                ->execute([':r' => $newRole, ':e' => $newEnabled, ':t' => $now, ':id' => $targetId]);
            if ($newEnabled === 0) {
                $pdo->prepare('DELETE FROM sessions WHERE user_id = :id')->execute([':id' => $targetId]);
            }
        }

        clash_json_ok(['updated' => true]);
    }

    if ($method === 'DELETE' && preg_match('#^/admin/users/(\d+)$#', $route, $m)) {
        $auth = clash_require_auth($pdo, true);
        $targetId = (int) $m[1];
        if ($targetId === $auth['userId']) {
            clash_json_error(400, '不能删除当前登录的管理员账号');
        }
        $pdo->prepare('DELETE FROM users WHERE id = :id')->execute([':id' => $targetId]);
        clash_json_ok(['deleted' => true]);
    }

    clash_json_error(404, '接口不存在: ' . $method . ' ' . $route);
} catch (Throwable $e) {
    error_log('[FhClashSync] ' . $e->getMessage());
    clash_json_error(500, '服务器内部错误: ' . $e->getMessage());
}
