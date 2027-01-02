<?php
declare(strict_types=1);

/**
 * Sync snapshot normalization, validation, and subscription fetcher helper.
 *
 * Synced scope (by user choice):
 * - profiles (URL subscriptions, local links, local YAML)
 * - deletedProfiles tombstones (30-day retention)
 * - activeId & activeUpdatedAt
 * - selectedNodes & selectionsUpdatedAt
 * - synced settings (customRules, adBlock/adSources, mode, rulePreset, dns, ipv6, tunStack, mtu, etc.)
 *   Explicitly EXCLUDES per-app proxy settings (perAppEnabled, perAppWhitelist, perAppPackages, perAppUids)
 *   and device-local controller secret.
 */

const TOMBSTONE_RETENTION_MS = 30 * 24 * 3600 * 1000;

const ALLOWED_SYNC_SETTINGS_KEYS = [
    'themeMode',
    'mode',
    'rulePreset',
    'dnsPreset',
    'customDns',
    'ipv6',
    'tunStack',
    'mtu',
    'logLevel',
    'adBlock',
    'adSources',
    'adUpdateHours',
    'skipTlsVerify',
    'notifyNetworkSwitch',
    'overlayNetworkSwitch',
    'wifiPolicyEnabled',
    'wifiPolicyMode',
    'wifiBlacklist',
    'wifiWhitelist',
    'proxyOnNonWifi',
    'nonWifiMode',
    'customRulesTop',
    'customRulesBottom',
    'bootStart',
];

function clash_sanitize_profiles($raw): array {
    if (!is_array($raw)) {
        return [];
    }
    $out = [];
    $seen = [];
    foreach ($raw as $item) {
        if (!is_array($item)) {
            continue;
        }
        $id = trim((string) ($item['id'] ?? ''));
        if ($id === '' || isset($seen[$id])) {
            continue;
        }
        $seen[$id] = true;
        $kind = (string) ($item['kind'] ?? 'yaml');
        if (!in_array($kind, ['url', 'links', 'yaml'], true)) {
            $kind = 'yaml';
        }
        $content = (string) ($item['content'] ?? '');
        $nodeCount = isset($item['nodeCount']) ? (int) $item['nodeCount'] : 0;
        if ($nodeCount <= 0 && $content !== '') {
            $nodeCount = clash_estimate_node_count($content);
        }
        $out[] = [
            'id' => substr($id, 0, 64),
            'name' => substr(trim((string) ($item['name'] ?? '未命名配置')), 0, 120) ?: '未命名配置',
            'kind' => $kind,
            'url' => substr(trim((string) ($item['url'] ?? '')), 0, 2048),
            'content' => $content,
            'updatedAt' => max(0, (int) ($item['updatedAt'] ?? 0)),
            'upload' => max(0, (int) ($item['upload'] ?? 0)),
            'download' => max(0, (int) ($item['download'] ?? 0)),
            'total' => max(0, (int) ($item['total'] ?? 0)),
            'expire' => max(0, (int) ($item['expire'] ?? 0)),
            'nodeCount' => max(0, $nodeCount),
        ];
    }
    return $out;
}

function clash_sanitize_deleted_profiles($raw): array {
    if (!is_array($raw)) {
        return [];
    }
    $cutoff = clash_now_ms() - TOMBSTONE_RETENTION_MS;
    $out = [];
    foreach ($raw as $id => $ts) {
        $cleanId = trim((string) $id);
        $tsInt = (int) $ts;
        if ($cleanId !== '' && $tsInt >= $cutoff) {
            $out[substr($cleanId, 0, 64)] = $tsInt;
        }
    }
    return $out;
}

function clash_sanitize_selected_nodes($raw): array {
    if (!is_array($raw)) {
        return [];
    }
    $out = [];
    foreach ($raw as $profileId => $groups) {
        $pid = trim((string) $profileId);
        if ($pid === '' || !is_array($groups)) {
            continue;
        }
        $cleanGroups = [];
        foreach ($groups as $gName => $nName) {
            $g = trim((string) $gName);
            $n = trim((string) $nName);
            if ($g !== '' && $n !== '') {
                $cleanGroups[$g] = $n;
            }
        }
        if (!empty($cleanGroups)) {
            $out[$pid] = $cleanGroups;
        }
    }
    return $out;
}

function clash_sanitize_settings($raw): array {
    if (!is_array($raw)) {
        return [];
    }
    $allowed = array_flip(ALLOWED_SYNC_SETTINGS_KEYS);
    $out = [];
    foreach ($raw as $k => $v) {
        if (!isset($allowed[$k])) {
            continue;
        }
        if ($k === 'adSources' && is_array($v)) {
            $sources = [];
            foreach ($v as $src) {
                if (!is_array($src)) {
                    continue;
                }
                $url = trim((string) ($src['url'] ?? ''));
                if ($url === '') {
                    continue;
                }
                $sources[] = [
                    'name' => trim((string) ($src['name'] ?? '')),
                    'url' => $url,
                    'behavior' => (string) ($src['behavior'] ?? 'domain'),
                    'format' => (string) ($src['format'] ?? 'yaml'),
                    'count' => (int) ($src['count'] ?? -1),
                    'updatedAt' => max(0, (int) ($src['updatedAt'] ?? 0)),
                ];
            }
            $out[$k] = $sources;
        } else {
            $out[$k] = $v;
        }
    }
    return $out;
}

function clash_estimate_node_count(string $content): int {
    $trimmed = ltrim($content);
    if ($trimmed === '') {
        return 0;
    }
    // Check base64 share links
    $decoded = $trimmed;
    if (strpos($trimmed, 'proxies:') === false && strpos($trimmed, '://') === false) {
        $b64 = base64_decode(preg_replace('/\s+/', '', $trimmed), true);
        if (is_string($b64) && strpos($b64, '://') !== false) {
            $decoded = $b64;
        }
    }
    if (preg_match_all('/^(?:vmess|vless|trojan|ss|ssr|hysteria2?|hy2|tuic|anytls|wireguard):\/\//mi', $decoded, $m)) {
        if (count($m[0]) > 0) {
            return count($m[0]);
        }
    }
    // YAML proxies block count
    if (preg_match('/^proxies:\s*$/m', $trimmed, $pm, PREG_OFFSET_CAPTURE)) {
        $after = substr($trimmed, $pm[0][1] + strlen($pm[0][0]));
        $lines = preg_split('/\r?\n/', $after);
        $count = 0;
        foreach ($lines as $line) {
            if (preg_match('/^[A-Za-z0-9_-]+:/', $line)) {
                break; // next top-level key
            }
            if (preg_match('/^\s*-\s*(?:\{|\S+\s*:)/', $line)) {
                $count++;
            }
        }
        return $count;
    }
    return 0;
}

function clash_read_sync_snapshot(PDO $pdo, int $userId): array {
    clash_ensure_sync_row($pdo, $userId);
    $stmt = $pdo->prepare('SELECT * FROM sync_states WHERE user_id = :uid LIMIT 1');
    $stmt->execute([':uid' => $userId]);
    $row = $stmt->fetch();

    $profiles = json_decode((string) ($row['profiles_json'] ?? '[]'), true);
    $deleted = json_decode((string) ($row['deleted_profiles_json'] ?? '{}'), true);
    $selected = json_decode((string) ($row['selected_nodes_json'] ?? '{}'), true);
    $settings = json_decode((string) ($row['settings_json'] ?? '{}'), true);

    return [
        'revision' => (int) ($row['revision'] ?? 0),
        'updatedAt' => (int) ($row['updated_at'] ?? 0),
        'updatedByDevice' => (string) ($row['updated_by_device'] ?? ''),
        'profiles' => is_array($profiles) ? $profiles : [],
        'deletedProfiles' => is_array($deleted) ? (object) $deleted : (object) [],
        'activeId' => (string) ($row['active_id'] ?? ''),
        'activeUpdatedAt' => (int) ($row['active_updated_at'] ?? 0),
        'selectedNodes' => is_array($selected) ? (object) $selected : (object) [],
        'selectionsUpdatedAt' => (int) ($row['selections_updated_at'] ?? 0),
        'settings' => is_array($settings) ? (object) $settings : (object) [],
        'settingsUpdatedAt' => (int) ($row['settings_updated_at'] ?? 0),
    ];
}

function clash_is_private_ip(string $ip): bool {
    return filter_var(
        $ip,
        FILTER_VALIDATE_IP,
        FILTER_FLAG_NO_PRIV_RANGE | FILTER_FLAG_NO_RES_RANGE
    ) === false;
}

/**
 * Safely fetches a subscription URL from the server for the web UI.
 * Protects against SSRF by blocking private/loopback IP ranges.
 */
function clash_fetch_subscription_url(string $url): array {
    $clean = trim($url);
    $parts = parse_url($clean);
    if (!is_array($parts) || empty($parts['scheme']) || empty($parts['host'])) {
        clash_json_error(400, '请输入有效的 http:// 或 https:// 订阅链接');
    }
    $scheme = strtolower($parts['scheme']);
    if (!in_array($scheme, ['http', 'https'], true)) {
        clash_json_error(400, '仅支持 http 或 https 订阅链接');
    }
    $host = $parts['host'];
    $ips = @gethostbynamel($host);
    if (!$ips || count($ips) === 0) {
        clash_json_error(400, '无法解析订阅域名: ' . $host);
    }
    foreach ($ips as $ip) {
        if (clash_is_private_ip($ip)) {
            clash_json_error(400, '出于安全限制，不允许拉取内网或本机地址');
        }
    }

    $respHeaders = [];
    $ch = curl_init($clean);
    curl_setopt_array($ch, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_FOLLOWLOCATION => true,
        CURLOPT_MAXREDIRS => 4,
        CURLOPT_TIMEOUT => 20,
        CURLOPT_CONNECTTIMEOUT => 10,
        CURLOPT_USERAGENT => 'clash-verge/v2.0.0 mihomo',
        CURLOPT_HTTPHEADER => ['Accept: */*'],
        CURLOPT_HEADERFUNCTION => function ($ch, $headerLine) use (&$respHeaders) {
            $len = strlen($headerLine);
            $colon = strpos($headerLine, ':');
            if ($colon !== false) {
                $name = strtolower(trim(substr($headerLine, 0, $colon)));
                $val = trim(substr($headerLine, $colon + 1));
                $respHeaders[$name] = $val;
            }
            return $len;
        },
    ]);
    $body = curl_exec($ch);
    $errno = curl_errno($ch);
    $err = curl_error($ch);
    $code = (int) curl_getinfo($ch, CURLINFO_HTTP_CODE);
    curl_close($ch);

    if ($errno !== 0 || $body === false) {
        clash_json_error(502, '拉取订阅失败: ' . ($err ?: '网络异常'));
    }
    if ($code < 200 || $code >= 300) {
        clash_json_error(502, '订阅服务器返回 HTTP ' . $code);
    }
    $bodyStr = (string) $body;
    if (trim($bodyStr) === '') {
        clash_json_error(422, '订阅返回空内容');
    }
    if (str_starts_with(ltrim($bodyStr), '<')) {
        clash_json_error(422, '订阅返回的是网页而不是有效的 Clash 配置');
    }

    // Parse title from Content-Disposition or profile-title
    $title = '';
    if (!empty($respHeaders['profile-title'])) {
        $pt = $respHeaders['profile-title'];
        if (str_starts_with($pt, 'base64:')) {
            $dec = base64_decode(substr($pt, 7), true);
            if (is_string($dec) && trim($dec) !== '') {
                $title = trim($dec);
            }
        } else {
            $title = trim($pt);
        }
    }
    if ($title === '' && !empty($respHeaders['content-disposition'])) {
        $cd = $respHeaders['content-disposition'];
        if (preg_match("/filename\*=UTF-8''([^;\r\n]+)/i", $cd, $m)) {
            $title = rawurldecode($m[1]);
        } elseif (preg_match('/filename="?([^";\r\n]+)"?/i', $cd, $m)) {
            $title = trim($m[1]);
        }
    }
    if ($title === '') {
        $title = $host;
    }

    // Parse subscription-userinfo
    $upload = 0;
    $download = 0;
    $total = 0;
    $expire = 0;
    if (!empty($respHeaders['subscription-userinfo'])) {
        $ui = $respHeaders['subscription-userinfo'];
        if (preg_match('/upload=(\d+)/i', $ui, $m)) $upload = (int) $m[1];
        if (preg_match('/download=(\d+)/i', $ui, $m)) $download = (int) $m[1];
        if (preg_match('/total=(\d+)/i', $ui, $m)) $total = (int) $m[1];
        if (preg_match('/expire=(\d+)/i', $ui, $m)) $expire = (int) $m[1];
    }

    return [
        'title' => $title,
        'content' => $bodyStr,
        'upload' => $upload,
        'download' => $download,
        'total' => $total,
        'expire' => $expire,
        'nodeCount' => clash_estimate_node_count($bodyStr),
    ];
}
