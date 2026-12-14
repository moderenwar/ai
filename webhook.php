<?php
// webhook.php - Endpoint Callback Otomatis Payment Gateway Stateless (Tripay, Midtrans, Xendit, QRIS)
error_reporting(0);
ini_set('display_errors', '0');
header('Content-Type: application/json; charset=utf-8');

require_once __DIR__ . '/config.php';
require_once __DIR__ . '/mikrotik.php';

if (!defined('PAYMENT_WEBHOOK_SECRET') || PAYMENT_WEBHOOK_SECRET === '') {
    http_response_code(503);
    echo json_encode(['status' => 'FAILED', 'message' => 'Webhook secret belum dikonfigurasi']);
    exit;
}

$raw = file_get_contents('php://input');
$data = json_decode($raw, true);

if (!$data || !is_array($data)) {
    http_response_code(400);
    echo json_encode(['status' => 'FAILED', 'message' => 'Format payload JSON tidak valid']);
    exit;
}

// =============================================================
// 1. VALIDASI KEAMANAN WEBHOOK SIGNATURE & TOKEN
// =============================================================
if (defined('PAYMENT_WEBHOOK_SECRET') && !empty(PAYMENT_WEBHOOK_SECRET)) {
    $headers = [];
    if (function_exists('getallheaders')) {
        $headers = getallheaders();
    } else {
        foreach ($_SERVER as $name => $value) {
            if (substr($name, 0, 5) === 'HTTP_') {
                $headers[str_replace(' ', '-', ucwords(strtolower(str_replace('_', ' ', substr($name, 5)))))] = $value;
            }
        }
    }

    $tripaySig   = $headers['X-Callback-Signature'] ?? ($headers['x-callback-signature'] ?? ($_SERVER['HTTP_X_CALLBACK_SIGNATURE'] ?? ''));
    $tokenHeader = $headers['X-Callback-Token'] ?? ($headers['x-callback-token'] ?? ($_SERVER['HTTP_X_CALLBACK_TOKEN'] ?? ''));
    $queryToken  = $_GET['token'] ?? ($_POST['token'] ?? ($data['token'] ?? ''));

    $isValidAuth = false;

    // Verifikasi 1: HMAC-SHA256 (Format Tripay & Gateway Standar)
    if (!empty($tripaySig)) {
        $calculatedSig = hash_hmac('sha256', $raw, PAYMENT_WEBHOOK_SECRET);
        if (hash_equals($calculatedSig, $tripaySig)) {
            $isValidAuth = true;
        }
    }

    // Verifikasi 2: Token Rahasia (Header / Bearer / Query)
    if (!$isValidAuth) {
        $authHeader  = $headers['Authorization'] ?? ($_SERVER['HTTP_AUTHORIZATION'] ?? '');
        $bearerToken = trim(str_replace(['Bearer', 'bearer'], '', $authHeader));
        $testToken   = !empty($tokenHeader) ? $tokenHeader : (!empty($bearerToken) ? $bearerToken : $queryToken);

        if (!empty($testToken) && hash_equals(PAYMENT_WEBHOOK_SECRET, $testToken)) {
            $isValidAuth = true;
        }
    }

    if (!$isValidAuth) {
        http_response_code(403);
        echo json_encode(['status' => 'FAILED', 'message' => 'Akses ditolak: Verifikasi signature atau token gagal!']);
        exit;
    }
}

// =============================================================
// 2. EKSTRAKSI IDENTIFIER & STATUS PEMBAYARAN
// =============================================================
$identifier = $data['username']
    ?? ($data['merchant_ref']
    ?? ($data['order_id']
    ?? ($data['external_id']
    ?? ($data['reference']
    ?? ($data['invoice_id'] ?? '')))));

$status = strtoupper($data['status'] ?? ($data['transaction_status'] ?? ($data['status_code'] ?? '')));

// Kriteria status sukses dari berbagai gateway
$isPaid = in_array($status, ['PAID', 'SETTLEMENT', 'CAPTURE', 'SUCCESS', 'COMPLETED', '200']);

if (!empty($identifier) && $isPaid) {
    $activeRouter = get_active_router();
    $mk = new MikrotikAPI();

    if (!$mk->connectRouter($activeRouter)) {
        http_response_code(503);
        echo json_encode(['status' => 'FAILED', 'message' => 'Gagal terhubung ke MikroTik untuk sinkronisasi isolir']);
        exit;
    }

    // Cari user langsung dari MikroTik
    $allUsers = $mk->pullAllRouterUsers();
    $targetUser = null;

    foreach ($allUsers as $u) {
        if (strcasecmp($u['username'], $identifier) === 0 ||
            strcasecmp($u['id'], $identifier) === 0 ||
            strcasecmp($u['whatsapp'], $identifier) === 0) {
            $targetUser = $u;
            break;
        }
    }

    if ($targetUser) {
        // 1. Ubah status menjadi Aktif
        $targetUser['status'] = 'Aktif';

        // 2. Perpanjang jatuh tempo +30 hari
        $baseDate = (!empty($targetUser['jatuh_tempo']) && $targetUser['jatuh_tempo'] > date('Y-m-d'))
            ? $targetUser['jatuh_tempo']
            : date('Y-m-d');
        $targetUser['jatuh_tempo'] = date('Y-m-d', strtotime($baseDate . ' +30 days'));

        // 3. Dorong update dan buka isolir seketika di MikroTik
        $mk->syncCustomerRouter($targetUser['tipe_layanan'], 'toggle', $targetUser);
        $mk->disconnect();

        clear_payment_confirmation($targetUser['username']);

        echo json_encode([
            'status'     => 'OK',
            'message'    => "Pembayaran {$targetUser['username']} berhasil! Akses internet dibuka otomatis.",
            'username'   => $targetUser['username'],
            'new_status' => 'Aktif',
            'expired_at' => $targetUser['jatuh_tempo']
        ]);
        exit;
    }

    $mk->disconnect();
}

http_response_code(400);
echo json_encode(['status' => 'FAILED', 'message' => 'Verifikasi pembayaran gagal atau user tidak ditemukan di MikroTik']);
