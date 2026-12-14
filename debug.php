<?php
error_reporting(E_ALL);
ini_set('display_errors', 1);

require_once __DIR__ . '/config.php';
require_once __DIR__ . '/mikrotik.php';

$router = get_active_router();
$host   = $router['host'] ?? DEFAULT_ROUTER_HOST;
$port   = (int)($router['port'] ?? DEFAULT_ROUTER_PORT);
$user   = $router['user'] ?? DEFAULT_ROUTER_USER;
$pass   = $router['pass'] ?? DEFAULT_ROUTER_PASS;

echo "<h3>Diagnosa Koneksi CHR</h3>";

// Tes 1: Apakah Port API bisa dijangkau?
echo "1. Menghubungi {$host}:{$port} : ";
$fp = @fsockopen($host, $port, $errno, $errstr, 2);
if (!$fp) {
    echo "<b style='color:red'>GAGAL ($errstr)</b><br>";
    echo "👉 <i>Artinya: QEMU CHR belum berjalan, atau parameter 'hostfwd=tcp::{$port}-:{$port}' belum aktif.</i>";
    exit;
}
echo "<b style='color:green'>TERBUKA (OK)</b><br><br>";
fclose($fp);

// Tes 2: Apakah Username & Password benar?
echo "2. Mencoba Login API: ";
$mk = new MikrotikAPI();
if ($mk->connect($host, $port, $user, $pass)) {
    $mk->disconnect();
    echo "<b style='color:green'>BERHASIL LOGIN!</b><br>";
    echo "Status CHR siap digunakan.";
} else {
    echo "<b style='color:red'>GAGAL LOGIN!</b><br>";
    echo "👉 <i>Artinya: Port terbuka, tetapi Username ('" . htmlspecialchars($user) . "') atau Password salah. Detail: " . htmlspecialchars($mk->getLastError()) . "</i>";
}
