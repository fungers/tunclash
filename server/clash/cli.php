<?php
declare(strict_types=1);

/**
 * CLI admin utility for FhClash Cloud Sync.
 * Usage:
 *   php cli.php init-admin <username> <password>
 *   php cli.php create-user <username> <password> [admin|user]
 *   php cli.php reset-password <username> <new_password>
 *   php cli.php list-users
 */

if (PHP_SAPI !== 'cli') {
    http_response_code(403);
    exit('CLI only');
}

require_once __DIR__ . '/lib/db.php';
require_once __DIR__ . '/lib/auth.php';

$pdo = clash_db();
$cmd = $argv[1] ?? '';

switch ($cmd) {
    case 'init-admin': {
        $username = trim((string) ($argv[2] ?? 'admin'));
        $password = (string) ($argv[3] ?? '');
        if ($password === '') {
            $password = bin2hex(random_bytes(8));
        }
        $stmt = $pdo->prepare('SELECT id FROM users WHERE username = :u LIMIT 1');
        $stmt->execute([':u' => $username]);
        $existing = $stmt->fetch();
        $now = clash_now_ms();
        $hash = password_hash($password, PASSWORD_DEFAULT);
        if ($existing) {
            echo "ADMIN_EXISTS username={$username}\n";
            exit(0);
        }
        $pdo->prepare('INSERT INTO users (username, password_hash, role, enabled, created_at, updated_at) VALUES (:u, :ph, "admin", 1, :c, :m)')
            ->execute([':u' => $username, ':ph' => $hash, ':c' => $now, ':m' => $now]);
        $uid = (int) $pdo->lastInsertId();
        clash_ensure_sync_row($pdo, $uid);
        echo "ADMIN_CREATED username={$username} password={$password}\n";
        break;
    }

    case 'create-user': {
        $username = trim((string) ($argv[2] ?? ''));
        $password = (string) ($argv[3] ?? '');
        $role = (($argv[4] ?? 'user') === 'admin') ? 'admin' : 'user';
        if ($username === '' || strlen($password) < 6) {
            fwrite(STDERR, "Usage: php cli.php create-user <username> <password(>=6)> [admin|user]\n");
            exit(1);
        }
        $now = clash_now_ms();
        $hash = password_hash($password, PASSWORD_DEFAULT);
        $pdo->prepare('INSERT INTO users (username, password_hash, role, enabled, created_at, updated_at) VALUES (:u, :ph, :r, 1, :c, :m)')
            ->execute([':u' => $username, ':ph' => $hash, ':r' => $role, ':c' => $now, ':m' => $now]);
        $uid = (int) $pdo->lastInsertId();
        clash_ensure_sync_row($pdo, $uid);
        echo "USER_CREATED id={$uid} username={$username} role={$role}\n";
        break;
    }

    case 'reset-password': {
        $username = trim((string) ($argv[2] ?? ''));
        $password = (string) ($argv[3] ?? '');
        if ($username === '' || strlen($password) < 6) {
            fwrite(STDERR, "Usage: php cli.php reset-password <username> <new_password(>=6)>\n");
            exit(1);
        }
        $stmt = $pdo->prepare('SELECT id FROM users WHERE username = :u LIMIT 1');
        $stmt->execute([':u' => $username]);
        $row = $stmt->fetch();
        if (!$row) {
            fwrite(STDERR, "User not found: {$username}\n");
            exit(1);
        }
        $uid = (int) $row['id'];
        $pdo->prepare('UPDATE users SET password_hash = :ph, updated_at = :t WHERE id = :id')
            ->execute([':ph' => password_hash($password, PASSWORD_DEFAULT), ':t' => clash_now_ms(), ':id' => $uid]);
        $pdo->prepare('DELETE FROM sessions WHERE user_id = :id')->execute([':id' => $uid]);
        echo "PASSWORD_UPDATED username={$username}\n";
        break;
    }

    case 'list-users': {
        $rows = $pdo->query('SELECT id, username, role, enabled, created_at FROM users ORDER BY id ASC')->fetchAll();
        foreach ($rows as $r) {
            echo sprintf("#%d %s role=%s enabled=%d\n", $r['id'], $r['username'], $r['role'], $r['enabled']);
        }
        break;
    }

    case 'dedupe-sessions': {
        $removed = clash_dedupe_sessions($pdo);
        echo "DEDUPED removed={$removed}\n";
        break;
    }

    default:
        echo "Usage:\n";
        echo "  php cli.php init-admin <username> [password]\n";
        echo "  php cli.php create-user <username> <password> [admin|user]\n";
        echo "  php cli.php reset-password <username> <new_password>\n";
        echo "  php cli.php list-users\n";
        exit(1);
}
