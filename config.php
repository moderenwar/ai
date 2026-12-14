<?php
// config.php - Konfigurasi Utama Sistem Billing RTRW-Net Stateless, Termux CHR & Multi-Mode Engine
error_reporting(0);
ini_set('display_errors', '0');

// Inisialisasi PHP Session untuk penyimpanan kredensial login dinamis
if (session_status() === PHP_SESSION_NONE) {
    ini_set('session.cookie_httponly', '1');
    ini_set('session.cookie_samesite', 'Lax');
    if (!empty($_SERVER['HTTPS']) && $_SERVER['HTTPS'] !== 'off') {
        ini_set('session.cookie_secure', '1');
    }
    session_start();
}

function env_value($key, $default = '') {
    $env = getenv($key);
    if ($env !== false) {
        return $env;
    }
    static $loaded = null;
    if ($loaded === null) {
        $loaded = [];
        $envFile = __DIR__ . '/.env';
        if (is_file($envFile)) {
            foreach (@file($envFile, FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES) as $line) {
                $line = trim($line);
                if ($line === '' || $line[0] === '#' || strpos($line, '=') === false) continue;
                [$name, $value] = explode('=', $line, 2);
                $loaded[trim($name)] = trim($value, " \t\n\r\0\x0B\"'");
            }
        }
    }
    return array_key_exists($key, $loaded) ? $loaded[$key] : $default;
}

function csrf_token() {
    if (empty($_SESSION['csrf_token'])) {
        $_SESSION['csrf_token'] = bin2hex(random_bytes(32));
    }
    return $_SESSION['csrf_token'];
}

function validate_csrf_request() {
    if (php_sapi_name() === 'cli') return true;
    $token = $_SERVER['HTTP_X_CSRF_TOKEN'] ?? ($_POST['_csrf'] ?? '');
    return is_string($token) && isset($_SESSION['csrf_token']) &&
        hash_equals($_SESSION['csrf_token'], $token);
}

// =============================================================
// 1. ZONA WAKTU & PENGATURAN WAKTU DINAMIS (WIB)
// =============================================================
define('DEFAULT_TIMEZONE', 'Asia/Jakarta');
date_default_timezone_set(DEFAULT_TIMEZONE);

define('SETTINGS_FILE', __DIR__ . '/settings.json');

// Simpan state sensitif di direktori temp sistem (di luar webroot publik)
$runtimeHash = substr(md5(__DIR__), 0, 8);
$tempBaseDir = rtrim(sys_get_temp_dir(), '/\\');
define('ACTIVE_ROUTER_FILE', $tempBaseDir . '/rtrw_active_router_' . $runtimeHash . '.json');
define('CONFIRMATIONS_FILE', $tempBaseDir . '/rtrw_confirmations_' . $runtimeHash . '.json');
define('PRESETS_FILE', $tempBaseDir . '/rtrw_presets_' . $runtimeHash . '.json');
define('APP_OPERATIONS_FILE', $tempBaseDir . '/rtrw_operations_' . $runtimeHash . '.json');

/**
 * Mengambil setelan aplikasi (Isolir, Waktu, Proxy Landing, Voucher Template).
 */
function get_app_settings() {
    $defaults = [
        'isolir_mode'       => 'DROP',         // 'DROP' (Filter Firewall Drop) atau 'PROXY' (NAT Redirect Landing)
        'proxy_port'        => 8080,           // Port Web-Proxy MikroTik untuk landing
        'landing_http_port' => 80,             // Port target redirect HTTP
        'time_mode'         => 'auto',         // 'auto' (NTP Server/WIB) atau 'manual'
        'manual_time_diff'  => 0,              // Selisih waktu dalam detik jika mode manual
        'auto_isolir'       => true,
        'grace_days'        => 0
    ];

    if (file_exists(SETTINGS_FILE)) {
        $json = @file_get_contents(SETTINGS_FILE);
        $data = json_decode($json, true);
        if (is_array($data)) {
            return array_merge($defaults, $data);
        }
    }
    return $defaults;
}

/**
 * Menyimpan setelan aplikasi ke file JSON ringan.
 */
function save_app_settings($newSettings) {
    $current = get_app_settings();
    $merged = array_merge($current, $newSettings);
    @file_put_contents(SETTINGS_FILE, json_encode($merged, JSON_PRETTY_PRINT), LOCK_EX);
    return $merged;
}

function default_app_presets() {
    return [
        'proxy' => <<<'HTML'
<!doctype html>
<html lang="id">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Akses Internet Terisolir</title>
<style>body{font:16px system-ui;background:#0f172a;color:#e2e8f0;display:grid;place-items:center;min-height:100vh;margin:0;padding:16px;box-sizing:border-box}.card{max-width:480px;padding:32px;border:1px solid #334155;border-radius:20px;background:#1e293b;text-align:center;box-shadow:0 12px 40px #0004}h1{color:#fbbf24}p{line-height:1.6}.button{display:inline-block;background:#2563eb;color:#fff;text-decoration:none;padding:12px 18px;border-radius:10px;font-weight:700}</style></head>
<body><main class="card"><h1>Akses Internet Terisolir</h1><p>Layanan internet Anda sementara dibatasi karena tagihan belum dibayar. Silakan hubungi pengelola jaringan untuk informasi pembayaran dan aktivasi kembali.</p><a class="button" href="https://wa.me/">Hubungi Admin</a></main></body>
</html>
HTML,
        'voucher' => <<<'HTML'
<!doctype html>
<html lang="id">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Voucher WiFi</title>
<style>body{font:16px system-ui;background:#f1f5f9;color:#0f172a;display:grid;place-items:center;min-height:100vh;margin:0;padding:16px;box-sizing:border-box}.card{max-width:480px;width:100%;padding:32px;border-radius:20px;background:#fff;box-shadow:0 12px 40px #0f172a22;text-align:center}h1{color:#2563eb}input,button{box-sizing:border-box;width:100%;padding:12px;margin:6px 0;border-radius:10px;border:1px solid #cbd5e1}button{background:#2563eb;color:#fff;font-weight:700;cursor:pointer}</style></head>
<body><main class="card"><h1>WiFi RTRW-Net</h1><p>Masukkan kode voucher untuk terhubung.</p><form action="$(link-login-only)" method="post"><input name="username" placeholder="Kode voucher" autocomplete="username" required><input name="password" type="password" placeholder="Password" autocomplete="current-password"><input type="hidden" name="dst" value="$(link-orig)"><input type="hidden" name="popup" value="true"><button type="submit">Hubungkan</button></form></main></body>
</html>
HTML
    ];
}

function get_app_presets() {
    $defaults = default_app_presets();
    if (!is_file(PRESETS_FILE)) return $defaults;
    $raw = file_get_contents(PRESETS_FILE);
    if ($raw === false) throw new RuntimeException('Gagal membaca file preset aplikasi.');
    $saved = json_decode($raw, true);
    if (!is_array($saved)) throw new RuntimeException('File preset aplikasi rusak atau bukan JSON yang valid.');
    foreach (['proxy', 'voucher'] as $type) {
        if (isset($saved[$type]) && is_string($saved[$type])) $defaults[$type] = $saved[$type];
    }
    return $defaults;
}

function save_app_presets($presets) {
    $current = get_app_presets();
    foreach (['proxy', 'voucher'] as $type) {
        if (isset($presets[$type]) && is_string($presets[$type])) $current[$type] = $presets[$type];
    }
    $json = json_encode($current, JSON_PRETTY_PRINT | JSON_UNESCAPED_SLASHES);
    if ($json === false || file_put_contents(PRESETS_FILE, $json, LOCK_EX) === false) {
        throw new RuntimeException('Gagal menyimpan preset. Periksa izin tulis direktori temporary.');
    }
    @chmod(PRESETS_FILE, 0600);
    return $current;
}

function get_app_operations() {
    $defaults = ['audit' => [], 'payments' => [], 'tickets' => []];
    if (!is_file(APP_OPERATIONS_FILE)) return $defaults;
    $raw = file_get_contents(APP_OPERATIONS_FILE);
    if ($raw === false) throw new RuntimeException('Gagal membaca data operasional aplikasi.');
    $saved = json_decode($raw, true);
    if (!is_array($saved)) throw new RuntimeException('Data operasional aplikasi rusak atau bukan JSON valid.');
    foreach ($defaults as $key => $empty) {
        if (isset($saved[$key]) && is_array($saved[$key])) $defaults[$key] = $saved[$key];
    }
    return $defaults;
}

function save_app_operations($operations) {
    $json = json_encode($operations, JSON_PRETTY_PRINT | JSON_UNESCAPED_SLASHES | JSON_INVALID_UTF8_SUBSTITUTE);
    if ($json === false) throw new RuntimeException('Gagal mengodekan data operasional.');
    $temp = tempnam(dirname(APP_OPERATIONS_FILE), 'rtrw-operations-');
    if ($temp === false) throw new RuntimeException('Tidak dapat membuat file sementara untuk data operasional.');
    if (file_put_contents($temp, $json, LOCK_EX) === false || !@rename($temp, APP_OPERATIONS_FILE)) {
        @unlink($temp);
        throw new RuntimeException('Gagal menyimpan data operasional. Periksa izin direktori temporary.');
    }
    @chmod(APP_OPERATIONS_FILE, 0600);
    return $operations;
}

function append_app_audit($action, $details = []) {
    $operations = get_app_operations();
    $operations['audit'][] = [
        'at' => date('Y-m-d H:i:s'),
        'router' => get_active_router()['id'] ?? DEFAULT_ROUTER_ID,
        'actor' => $_SESSION['operator_name'] ?? 'operator',
        'action' => (string)$action,
        'details' => $details
    ];
    $operations['audit'] = array_slice($operations['audit'], -1000);
    save_app_operations($operations);
}

function append_app_payment($payment) {
    $operations = get_app_operations();
    $operations['payments'][] = $payment;
    $operations['payments'] = array_slice($operations['payments'], -5000);
    save_app_operations($operations);
}

/**
 * Helper mendapatkan waktu sistem terkini (WIB + penyesuaian manual).
 */
function get_current_system_time() {
    $set = get_app_settings();
    $ts = time();
    if (($set['time_mode'] ?? 'auto') === 'manual') {
        $ts += (int)($set['manual_time_diff'] ?? 0);
    }
    return [
        'timestamp' => $ts,
        'datetime'  => date('Y-m-d H:i:s', $ts),
        'date'      => date('Y-m-d', $ts),
        'time'      => date('H:i:s', $ts),
        'timezone'  => 'WIB',
        'mode'      => $set['time_mode'] ?? 'auto'
    ];
}

// =============================================================
// 2. KREDENSIAL DEFAULT ROUTER (FALLBACK CHR TERMUX)
// =============================================================
define('DEFAULT_ROUTER_HOST', env_value('DEFAULT_ROUTER_HOST', '127.0.0.1'));
define('DEFAULT_ROUTER_PORT', (int)env_value('DEFAULT_ROUTER_PORT', 8728));
define('DEFAULT_ROUTER_USER', env_value('DEFAULT_ROUTER_USER', 'admin'));
define('DEFAULT_ROUTER_PASS', env_value('DEFAULT_ROUTER_PASS', '1234'));
define('DEFAULT_ROUTER_ID',   env_value('DEFAULT_ROUTER_ID', 'CHR-TERMUX'));

// =============================================================
// 3. SISTEM ISOLIR & PROFIL ROUTEROS
// =============================================================
define('PPP_ISOLIR_PROFILE',  'ISOLIR');     // Profile isolir di /ppp/profile
define('PPP_DEFAULT_PROFILE', 'default');    // Profile standar pelanggan aktif
define('AUTO_ISOLIR_ENABLED', true);         // Status cron auto-isolir
define('GRACE_PERIOD_DAYS',   0);            // 0 = cut-off tepat pada tanggal tempo

// =============================================================
// 4. KEAMANAN WEBHOOK SIGNATURE & API TOKEN
// =============================================================
define('PAYMENT_WEBHOOK_SECRET', env_value('PAYMENT_WEBHOOK_SECRET', ''));
define('API_SECRET_TOKEN',       env_value('API_SECRET_TOKEN', ''));

// =============================================================
// 5. SMART HOST & URL SANITIZER (AUTO-CLEAN INPUT)
// =============================================================
function sanitize_router_host($rawInput, $defaultPort = DEFAULT_ROUTER_PORT) {
    $input = trim((string)$rawInput);

    if (empty($input)) {
        return [
            'host' => DEFAULT_ROUTER_HOST,
            'port' => (int)$defaultPort
        ];
    }

    $input = preg_replace('#^https?://#i', '', $input);
    $input = trim(explode('/', $input)[0]);

    $host = $input;
    $port = (int)$defaultPort;

    if (strpos($input, ':') !== false) {
        $parts = explode(':', $input);
        $host  = trim($parts[0]);
        $pVal  = (int)($parts[1] ?? 0);
        if ($pVal > 0 && $pVal <= 65535) {
            $port = $pVal;
        }
    }

    if (empty($host)) {
        $host = DEFAULT_ROUTER_HOST;
    }

    return [
        'host' => $host,
        'port' => $port
    ];
}

// =============================================================
// 6. SESSION & PERSISTENT CONNECTION MANAGER (CLI + WEBHOOK SAFE)
// =============================================================
/**
 * Mengambil konfigurasi router aktif dari sesi browser atau state persisten (untuk CLI Cron & Webhook).
 */
function get_active_router() {
    if (!empty($_SESSION['active_router']) && is_array($_SESSION['active_router'])) {
        return $_SESSION['active_router'];
    }

    if (file_exists(ACTIVE_ROUTER_FILE)) {
        $raw = @file_get_contents(ACTIVE_ROUTER_FILE);
        $saved = json_decode($raw, true);
        if (is_array($saved) && !empty($saved['host']) && !empty($saved['user'])) {
            return $saved;
        }
    }

    return [
        'id'        => DEFAULT_ROUTER_ID,
        'nama'      => 'MikroTik CHR (Localhost)',
        'host'      => DEFAULT_ROUTER_HOST,
        'port'      => DEFAULT_ROUTER_PORT,
        'user'      => DEFAULT_ROUTER_USER,
        'pass'      => DEFAULT_ROUTER_PASS,
        'connected' => false
    ];
}

/**
 * Menyimpan kredensial router ke sesi browser dan file runtime persisten.
 */
function set_active_router($host, $port, $user, $pass, $nama = 'MikroTik CHR', $routerId = 'CHR-ACTIVE') {
    $clean = sanitize_router_host($host, $port);
    $routerData = [
        'id'        => $routerId,
        'nama'      => $nama ?: 'MikroTik CHR',
        'host'      => $clean['host'],
        'port'      => $clean['port'],
        'user'      => trim($user),
        'pass'      => (string)$pass,
        'connected' => true,
        'login_at'  => date('Y-m-d H:i:s')
    ];

    $_SESSION['active_router'] = $routerData;
    @file_put_contents(ACTIVE_ROUTER_FILE, json_encode($routerData, JSON_PRETTY_PRINT), LOCK_EX);
    return $routerData;
}

/**
 * Menghapus sesi login router dan file state persisten.
 */
function destroy_active_router() {
    unset($_SESSION['active_router']);
    if (file_exists(ACTIVE_ROUTER_FILE)) {
        @unlink(ACTIVE_ROUTER_FILE);
    }
}

// =============================================================
// 7. HELPER KONFIRMASI PEMBAYARAN MANDIRI PORTAL
// =============================================================
function get_payment_confirmations() {
    if (!file_exists(CONFIRMATIONS_FILE)) {
        return [];
    }
    $data = json_decode(@file_get_contents(CONFIRMATIONS_FILE), true);
    return is_array($data) ? $data : [];
}

function add_payment_confirmation($username, $nama = '') {
    $all = get_payment_confirmations();
    $key = strtolower(trim($username));
    $all[$key] = [
        'username'     => $username,
        'nama'         => $nama,
        'submitted_at' => date('Y-m-d H:i:s')
    ];
    @file_put_contents(CONFIRMATIONS_FILE, json_encode($all, JSON_PRETTY_PRINT), LOCK_EX);
    return $all[$key];
}

function clear_payment_confirmation($username) {
    $all = get_payment_confirmations();
    $key = strtolower(trim($username));
    if (isset($all[$key])) {
        unset($all[$key]);
        @file_put_contents(CONFIRMATIONS_FILE, json_encode($all, JSON_PRETTY_PRINT), LOCK_EX);
    }
}
