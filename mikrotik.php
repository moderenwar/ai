<?php
// mikrotik.php - Universal Stateless RouterOS v7 & v6 Socket Driver, Isolir Multi-Mode & Extended Metadata
require_once __DIR__ . '/config.php';

class MikrotikAPI {
    private $socket = null;
    public $connected = false;
    public $activeRouterId = DEFAULT_ROUTER_ID;
    public $activeHost = DEFAULT_ROUTER_HOST;
    public $activePort = DEFAULT_ROUTER_PORT;
    private $ensuredProfiles = [];
    private $lastError = '';

    public function getLastError() {
        return $this->lastError;
    }

    public function executeCommand($command, $params = []) {
        $this->lastError = '';
        $this->write($command);
        foreach ($params as $key => $value) {
            $this->write(is_int($key) ? (string)$value : '=' . $key . '=' . $value);
        }
        $this->write('', true);
        $raw = $this->read();
        $done = false;
        foreach ($raw as $word) {
            if ($word === '!done') $done = true;
            if ($word === '!trap' || $word === '!fatal') $this->lastError = $word;
            if (strpos($word, '=message=') === 0) {
                $this->lastError = substr($word, 9);
            }
        }
        return $done;
    }

    public function pullInterfaces() {
        return $this->queryPrint('/interface/print');
    }

    public function pullActiveConnections() {
        $ppp = $this->queryPrint('/ppp/active/print');
        $hotspot = $this->queryPrint('/ip/hotspot/active/print');
        $result = [];
        foreach ($ppp as $row) {
            $row['service'] = 'PPPOE';
            $result[] = $row;
        }
        foreach ($hotspot as $row) {
            $row['service'] = 'HOTSPOT';
            $result[] = $row;
        }
        return $result;
    }

    public function pullDhcpLeases() {
        return $this->queryPrint('/ip/dhcp-server/lease/print');
    }

    public function setInterfaceDisabled($name, $disabled) {
        $id = $this->findId('/interface', '?name=' . $name);
        if (!$id) return false;
        return $this->executeCommand('/interface/set', [
            '.id' => $id,
            'disabled' => $disabled ? 'yes' : 'no'
        ]);
    }

    public function kickActiveConnection($username, $serviceType) {
        if (strtoupper($serviceType) === 'HOTSPOT') {
            return $this->kickHotspotActive($username) !== false;
        }
        return $this->kickPppActive($username) !== false;
    }

    // -------------------------------------------------------------
    // KONEKSI & LOGIN ROUTEROS (v7.16+ CHR & v6.43+ COMPATIBLE)
    // -------------------------------------------------------------
    public function connectRouter($routerConfig = null) {
        if ($routerConfig === null) {
            $routerConfig = get_active_router();
        }

        $rawHost = $routerConfig['host'] ?? DEFAULT_ROUTER_HOST;
        $rawPort = $routerConfig['port'] ?? DEFAULT_ROUTER_PORT;
        $user    = $routerConfig['user'] ?? DEFAULT_ROUTER_USER;
        $pass    = $routerConfig['pass'] ?? DEFAULT_ROUTER_PASS;
        $this->activeRouterId = $routerConfig['id'] ?? DEFAULT_ROUTER_ID;

        $clean = sanitize_router_host($rawHost, $rawPort);
        return $this->connect($clean['host'], $clean['port'], $user, $pass);
    }

    public function connect($host, $port, $user, $pass) {
        $this->disconnect();
        $this->lastError = '';
        $clean = sanitize_router_host($host, $port);
        $this->activeHost = $clean['host'];
        $this->activePort = $clean['port'];

        $this->socket = @fsockopen($this->activeHost, (int)$this->activePort, $errno, $errstr, 3);
        if (!$this->socket) {
            $this->connected = false;
            $this->lastError = "TCP gagal ({$errno}): {$errstr}";
            return false;
        }

        stream_set_timeout($this->socket, 3);

        // Percobaan Login Modern (RouterOS v7 & v6.43+)
        $this->write('/login');
        $this->write('=name=' . $user);
        $this->write('=password=' . $pass);
        $this->write('', true);

        $res = $this->read();
        $challenge = null;

        foreach ($res as $line) {
            if ($line === '!done') {
                $this->connected = true;
                return true;
            }
            if (strpos($line, '=ret=') === 0) {
                $challenge = substr($line, 5);
            }
        }

        // Fallback Login Challenge-Response (RouterOS Legacy < v6.43)
        if ($challenge) {
            $md5Pass = md5(chr(0) . $pass . pack('H*', $challenge));
            $this->write('/login');
            $this->write('=name=' . $user);
            $this->write('=response=00' . $md5Pass);
            $this->write('', true);

            $res2 = $this->read();
            foreach ($res2 as $l2) {
                if ($l2 === '!done') {
                    $this->connected = true;
                    return true;
                }
            }
            $this->lastError = $this->responseError($res2, 'Login challenge ditolak RouterOS.');
        } else {
            $this->lastError = $this->responseError(
                $res,
                'Tidak menerima respons login API. Pastikan port tersebut menjalankan service API plaintext, bukan Winbox/API-SSL.'
            );
        }

        $this->disconnect();
        return false;
    }

    private function responseError($response, $fallback) {
        $message = '';
        foreach ($response as $word) {
            if ($word === '!fatal' || $word === '!trap') {
                $message = $fallback;
            } elseif (strpos($word, '=message=') === 0) {
                $message = substr($word, 9);
            }
        }
        return $message !== '' ? $message : $fallback;
    }

    private function write($str, $end = false) {
        if (!$this->socket) return;
        $bytes = strlen($str);
        if ($bytes < 0x80) {
            @fwrite($this->socket, chr($bytes));
        } elseif ($bytes < 0x4000) {
            $encoded = $bytes | 0x8000;
            @fwrite($this->socket, chr(($encoded >> 8) & 0xFF) . chr($encoded & 0xFF));
        } elseif ($bytes < 0x200000) {
            $encoded = $bytes | 0xC00000;
            @fwrite($this->socket, chr(($encoded >> 16) & 0xFF) .
                chr(($encoded >> 8) & 0xFF) . chr($encoded & 0xFF));
        } elseif ($bytes < 0x10000000) {
            $encoded = $bytes | 0xE0000000;
            @fwrite($this->socket, chr(($encoded >> 24) & 0xFF) .
                chr(($encoded >> 16) & 0xFF) . chr(($encoded >> 8) & 0xFF) .
                chr($encoded & 0xFF));
        } else {
            @fwrite($this->socket, chr(0xF0) . pack('N', $bytes));
        }
        if ($bytes > 0) @fwrite($this->socket, $str);
        if ($end) @fwrite($this->socket, chr(0));
    }

    private function read() {
        $response = [];
        if (!$this->socket) return $response;

        while (true) {
            if (feof($this->socket)) break;

            $meta = stream_get_meta_data($this->socket);
            if (!empty($meta['timed_out'])) break;

            $first = ord(fread($this->socket, 1));
            if ($first === 0) continue;
            if (($first & 0x80) === 0) {
                $len = $first;
            } elseif (($first & 0xC0) === 0x80) {
                $len = (($first & 0x3F) << 8) | ord(fread($this->socket, 1));
            } elseif (($first & 0xE0) === 0xC0) {
                $b = fread($this->socket, 2);
                $len = (($first & 0x1F) << 16) | (ord($b[0]) << 8) | ord($b[1]);
            } elseif (($first & 0xF0) === 0xE0) {
                $b = fread($this->socket, 3);
                $len = (($first & 0x0F) << 24) | (ord($b[0]) << 16) |
                    (ord($b[1]) << 8) | ord($b[2]);
            } else {
                $len = unpack('N', fread($this->socket, 4))[1];
            }
            $word = '';
            while (strlen($word) < $len) {
                $chunk = fread($this->socket, $len - strlen($word));
                if ($chunk === false || $chunk === '') break;
                $word .= $chunk;
            }
            $response[] = $word;
            if ($word === '!done' || $word === '!fatal' || $word === '!trap') {
                @fread($this->socket, 1);
                break;
            }
        }
        return $response;
    }

    public function queryPrint($command, $params = []) {
        $this->lastError = '';
        $this->write($command);
        foreach ($params as $p) {
            $this->write($p);
        }
        $this->write('', true);

        $raw = $this->read();
        $results = [];
        $current = null;

        foreach ($raw as $word) {
            if ($word === '!re') {
                if ($current !== null) {
                    $results[] = $current;
                }
                $current = [];
            } elseif ($word === '!done' || $word === '!trap' || $word === '!fatal') {
                if ($current !== null) {
                    $results[] = $current;
                    $current = null;
                }
                if ($word === '!trap' || $word === '!fatal') {
                    $this->lastError = $word;
                }
            } elseif (strpos($word, '=message=') === 0) {
                $this->lastError = substr($word, 9);
            } elseif (strpos($word, '=') === 0) {
                $secondEqual = strpos($word, '=', 1);
                if ($secondEqual !== false) {
                    $key = substr($word, 1, $secondEqual - 1);
                    $val = substr($word, $secondEqual + 1);
                    if ($current !== null) {
                        $current[$key] = $val;
                    }
                }
            }
        }
        if ($current !== null) {
            $results[] = $current;
        }
        if (!in_array('!done', $raw, true) && $this->lastError === '') {
            $this->lastError = 'Router tidak menyelesaikan perintah ' . $command . ' (timeout atau koneksi terputus).';
        }
        return $results;
    }

    private function queryCustomerRows($command, $params = []) {
        $rows = $this->queryPrint($command, $params);
        if ($this->lastError !== '') {
            $this->lastError = 'Gagal membaca ' . $command . ': ' . $this->lastError;
            return false;
        }
        return $rows;
    }

    private function writeRouterFile($path, $contents) {
        $files = $this->queryCustomerRows('/file/print', ['?name=' . $path]);
        if ($files === false) return false;
        $params = ['contents' => $contents];
        if (!empty($files[0]['.id'])) {
            $params['.id'] = $files[0]['.id'];
            $ok = $this->executeCommand('/file/set', $params);
        } else {
            $params['name'] = $path;
            $ok = $this->executeCommand('/file/add', $params);
        }
        if (!$ok && $this->lastError === '') {
            $this->lastError = 'RouterOS gagal menyimpan file ' . $path . '.';
        }
        return $ok;
    }

    public function deployHotspotLoginTemplate($html) {
        $servers = $this->queryCustomerRows('/ip/hotspot/print');
        if ($servers === false) return false;
        $profiles = $this->queryCustomerRows('/ip/hotspot/profile/print');
        if ($profiles === false) return false;

        $profileDirectories = [];
        foreach ($profiles as $profile) {
            if (!empty($profile['name'])) {
                $profileDirectories[$profile['name']] = $profile['html-directory'] ?? 'hotspot';
            }
        }

        $directories = [];
        foreach ($servers as $server) {
            $profileName = $server['profile'] ?? 'default';
            $directory = $profileDirectories[$profileName] ?? 'hotspot';
            $directory = trim((string)$directory, '/');
            if ($directory === '' || preg_match('#^[a-zA-Z0-9._/-]+$#', $directory) !== 1 ||
                preg_match('#(^|/)\.\.?(/|$)#', $directory) === 1) {
                $this->lastError = 'Direktori HTML Hotspot tidak aman atau tidak didukung: ' . $directory;
                return false;
            }
            $directories[$directory] = true;
        }

        if (!$directories) {
            $this->lastError = 'Router belum memiliki Hotspot Server. Buat server Hotspot sebelum menerapkan halaman voucher.';
            return false;
        }

        foreach (array_keys($directories) as $directory) {
            if (!$this->writeRouterFile($directory . '/login.html', $html)) return false;
        }
        return true;
    }

    public function findId($command, ...$queries) {
        $validQueries = array_values(array_filter($queries, function($q) {
            return !empty($q);
        }));
        $rows = $this->queryPrint($command . '/print', array_merge($validQueries, ['.proplist=.id']));
        return $rows[0]['.id'] ?? null;
    }

    // =============================================================
    // STATELESS METADATA COMMENT SERIALIZER (DATABASE-LESS)
    // Format Baku: RTRW#{nama}#{wa}#{harga}#{tempo}#{paket}#{alamat}#{komentar_lama}#{original_profile}
    // =============================================================
    public function encodeCustomerComment($data) {
        $isolirProfile = defined('PPP_ISOLIR_PROFILE') ? PPP_ISOLIR_PROFILE : 'ISOLIR';
        $nama          = trim(str_replace(['#', '|'], ' ', $data['nama'] ?? 'Pelanggan'));
        $wa            = trim(str_replace(['#', '|', ' ', '-'], '', $data['whatsapp'] ?? ''));
        $harga         = (int)($data['harga'] ?? 150000);
        $tempo         = trim($data['jatuh_tempo'] ?? date('Y-m-d', strtotime('+30 days')));
        $paket         = trim(str_replace(['#', '|'], ' ', $data['paket'] ?? '10 Mbps'));
        $alamat        = trim(str_replace(['#', '|'], ' ', $data['alamat'] ?? ''));
        $oldComment    = trim(str_replace(['#', '|'], ' ', $data['komentar_lama'] ?? ($data['raw_comment'] ?? '')));

        $origProf = trim(str_replace(['#', '|'], ' ', $data['original_profile'] ?? ($data['profile'] ?? 'default')));
        if ($origProf === '' || strcasecmp($origProf, $isolirProfile) === 0) {
            $origProf = 'default';
        }

        return "RTRW#{$nama}#{$wa}#{$harga}#{$tempo}#{$paket}#{$alamat}#{$oldComment}#{$origProf}";
    }

    public function decodeCustomerComment($comment, $fallbackUsername) {
        $comment = trim((string)$comment);
        $isolirProfile = defined('PPP_ISOLIR_PROFILE') ? PPP_ISOLIR_PROFILE : 'ISOLIR';

        if (strpos($comment, 'RTRW#') === 0 || strpos($comment, 'RTRW|') === 0) {
            $delim = (strpos($comment, 'RTRW#') === 0) ? '#' : '|';
            $p = explode($delim, $comment);
            $origProf = !empty($p[8]) ? trim($p[8]) : 'default';
            if (strcasecmp($origProf, $isolirProfile) === 0) {
                $origProf = 'default';
            }

            return [
                'nama'             => !empty($p[1]) ? trim($p[1]) : ucwords(str_replace(['_', '-', '.'], ' ', $fallbackUsername)),
                'whatsapp'         => $p[2] ?? '',
                'harga'            => !empty($p[3]) ? (int)$p[3] : 150000,
                'jatuh_tempo'      => !empty($p[4]) ? trim($p[4]) : date('Y-m-d', strtotime('+30 days')),
                'paket'            => !empty($p[5]) ? trim($p[5]) : 'Paket Internet',
                'alamat'           => !empty($p[6]) ? trim($p[6]) : '',
                'komentar_lama'    => !empty($p[7]) ? trim($p[7]) : '',
                'original_profile' => $origProf,
                'raw_comment'      => $comment,
                'needs_setup'      => false
            ];
        }

        // Akun Warisan / Belum Di-Setup Baku
        $nama = ucwords(str_replace(['_', '-', '.'], ' ', $fallbackUsername));
        $wa = '';
        if (!empty($comment)) {
            if (preg_match('/(08\d{8,12}|628\d{8,12})/', $comment, $m)) {
                $wa = $m[1];
                $clean = trim(str_replace($wa, '', $comment));
                $clean = trim(trim($clean, '-|:()'));
                if (!empty($clean)) $nama = $clean;
            } else {
                $nama = $comment;
            }
        }

        return [
            'nama'             => $nama,
            'whatsapp'         => $wa,
            'harga'            => 150000,
            'jatuh_tempo'      => date('Y-m-d', strtotime('+30 days')),
            'paket'            => 'Paket Internet',
            'alamat'           => '',
            'komentar_lama'    => $comment,
            'original_profile' => 'default',
            'raw_comment'      => $comment,
            'needs_setup'      => true
        ];
    }

    // =============================================================
    // PULL DATA PELANGGAN (TARIK SEMUA AKUN DENGAN AMAN)
    // =============================================================
    public function pullAllRouterUsers($routerId = null) {
        $rId = $routerId ?: $this->activeRouterId;
        $customers = [];
        $isolirProfile = defined('PPP_ISOLIR_PROFILE') ? PPP_ISOLIR_PROFILE : 'ISOLIR';

        // 1. Tarik Peta Simple Queue
        $queues = $this->queryCustomerRows('/queue/simple/print');
        if ($queues === false) return [];
        $queueMap = [];
        foreach ($queues as $q) {
            $qName   = $q['name'] ?? '';
            $qTarget = explode('/', $q['target'] ?? '')[0];
            $qLimit  = $q['max-limit'] ?? '';
            if (!empty($qName))   $queueMap[$qName]   = $qLimit;
            if (!empty($qTarget)) $queueMap[$qTarget] = $qLimit;
        }

        $registeredUsers = [];

        // 2. Tarik Data PPPoE Secrets
        $pppProfileRates = [];
        $pppProfiles = $this->queryCustomerRows('/ppp/profile/print');
        if ($pppProfiles === false) return [];
        foreach ($pppProfiles as $profile) {
            $pppProfileRates[$profile['name'] ?? ''] = $profile['rate-limit'] ?? '';
        }
        $secrets = $this->queryCustomerRows('/ppp/secret/print');
        if ($secrets === false) return [];
        foreach ($secrets as $s) {
            $uName = $s['name'] ?? '';
            if (empty($uName)) continue;

            $prof       = $s['profile'] ?? 'default';
            $isDisabled = ($s['disabled'] ?? 'false') === 'true';
            $isIsolir   = $isDisabled || (strcasecmp($prof, $isolirProfile) === 0);

            $meta     = $this->decodeCustomerComment($s['comment'] ?? '', $uName);
            $origProf = (!$isIsolir && strcasecmp($prof, $isolirProfile) !== 0)
                ? $prof
                : ($meta['original_profile'] ?? 'default');
            $limit    = !empty($s['rate-limit']) ? $s['rate-limit'] : ($pppProfileRates[$prof] ?? ($queueMap['QUEUE_' . $uName] ?? '2M/10M'));

            $customers[] = [
                'id'               => 'PLG-' . strtoupper(substr(md5($rId . '_PPPOE_' . $uName), 0, 4)),
                'router_id'        => $rId,
                'tipe_layanan'     => 'PPPOE',
                'username'         => $uName,
                'password'         => $s['password'] ?? '123456',
                'profile'          => $prof,
                'original_profile' => $origProf,
                'rate_limit'       => $limit,
                'ip_target'        => '',
                'remote_ip'        => $s['remote-address'] ?? '',
                'mac_address'      => $s['caller-id'] ?? '',
                'nama'             => $meta['nama'],
                'whatsapp'         => $meta['whatsapp'],
                'paket'            => $meta['paket'],
                'harga'            => $meta['harga'],
                'jatuh_tempo'      => $meta['jatuh_tempo'],
                'alamat'           => $meta['alamat'],
                'komentar_lama'    => $meta['komentar_lama'],
                'raw_comment'      => $meta['raw_comment'],
                'needs_setup'      => $meta['needs_setup'],
                'status'           => $isIsolir ? 'Isolir' : 'Aktif',
                'comment'          => $s['comment'] ?? ''
            ];
            $registeredUsers[strtolower($uName)] = true;
        }

        // 3. Tarik Data Hotspot Users
        $hotspotProfileRates = [];
        $hotspotProfiles = $this->queryCustomerRows('/ip/hotspot/user/profile/print');
        if ($hotspotProfiles === false) return [];
        foreach ($hotspotProfiles as $profile) {
            $hotspotProfileRates[$profile['name'] ?? ''] = $profile['rate-limit'] ?? '';
        }
        $hotspots = $this->queryCustomerRows('/ip/hotspot/user/print');
        if ($hotspots === false) return [];
        foreach ($hotspots as $h) {
            $uName = $h['name'] ?? '';
            if (empty($uName) || $uName === 'default-trial') continue;
            if ($this->isVoucherPattern($h)) continue;

            $isDisabled = ($h['disabled'] ?? 'false') === 'true';
            $prof       = $h['profile'] ?? 'default';
            $meta       = $this->decodeCustomerComment($h['comment'] ?? '', $uName);
            $limit      = $queueMap['QUEUE_' . $uName] ?? ($hotspotProfileRates[$prof] ?? '2M/10M');

            $customers[] = [
                'id'               => 'PLG-' . strtoupper(substr(md5($rId . '_HOTSPOT_' . $uName), 0, 4)),
                'router_id'        => $rId,
                'tipe_layanan'     => 'HOTSPOT',
                'username'         => $uName,
                'password'         => $h['password'] ?? '123456',
                'profile'          => $prof,
                'original_profile' => $prof,
                'rate_limit'       => $limit,
                'ip_target'        => '',
                'remote_ip'        => '',
                'mac_address'      => $h['mac-address'] ?? '',
                'nama'             => $meta['nama'],
                'whatsapp'         => $meta['whatsapp'],
                'paket'            => $meta['paket'],
                'harga'            => $meta['harga'],
                'jatuh_tempo'      => $meta['jatuh_tempo'],
                'alamat'           => $meta['alamat'],
                'komentar_lama'    => $meta['komentar_lama'],
                'raw_comment'      => $meta['raw_comment'],
                'needs_setup'      => $meta['needs_setup'],
                'status'           => $isDisabled ? 'Isolir' : 'Aktif',
                'comment'          => $h['comment'] ?? ''
            ];
            $registeredUsers[strtolower($uName)] = true;
        }

        // 4. Tarik Hotspot IP-Binding
        $bindings = $this->queryCustomerRows('/ip/hotspot/ip-binding/print');
        if ($bindings === false) return [];
        foreach ($bindings as $b) {
            $mac = $b['mac-address'] ?? '';
            if (empty($mac)) continue;

            $type       = $b['type'] ?? 'bypassed';
            $isDisabled = ($b['disabled'] ?? 'false') === 'true';
            $isIsolir   = ($type === 'blocked') || $isDisabled;
            $ip         = $b['address'] ?? '';
            $uName      = !empty($b['comment']) ? preg_replace('/[^a-zA-Z0-9_]/', '', $b['comment']) : 'MAC_' . str_replace(':', '', substr($mac, -8));
            $meta       = $this->decodeCustomerComment($b['comment'] ?? '', $uName);
            $limit      = (!empty($ip) && isset($queueMap[$ip])) ? $queueMap[$ip] : '2M/10M';

            $customers[] = [
                'id'               => 'PLG-' . strtoupper(substr(md5($rId . '_BIND_' . $mac), 0, 4)),
                'router_id'        => $rId,
                'tipe_layanan'     => 'IP_BINDING',
                'username'         => $uName,
                'password'         => '123456',
                'profile'          => 'default',
                'original_profile' => 'default',
                'rate_limit'       => $limit,
                'ip_target'        => $ip,
                'remote_ip'        => '',
                'mac_address'      => $mac,
                'nama'             => $meta['nama'],
                'whatsapp'         => $meta['whatsapp'],
                'paket'            => $meta['paket'],
                'harga'            => $meta['harga'],
                'jatuh_tempo'      => $meta['jatuh_tempo'],
                'alamat'           => $meta['alamat'],
                'komentar_lama'    => $meta['komentar_lama'],
                'raw_comment'      => $meta['raw_comment'],
                'needs_setup'      => $meta['needs_setup'],
                'status'           => $isIsolir ? 'Isolir' : 'Aktif',
                'comment'          => $b['comment'] ?? ''
            ];
            $registeredUsers[strtolower($uName)] = true;
        }

        // 5. Tarik Data Pelanggan Static IP
        $isolirList = $this->queryCustomerRows('/ip/firewall/address-list/print', ['?list=ISOLIR']);
        if ($isolirList === false) return [];
        $isolirIpMap = [];
        foreach ($isolirList as $il) {
            $adr = explode('/', $il['address'] ?? '')[0];
            if (!empty($adr)) $isolirIpMap[$adr] = true;
        }

        foreach ($queues as $q) {
            $qName = $q['name'] ?? '';
            if (empty($qName)) continue;

            $uName = (strpos($qName, 'QUEUE_') === 0) ? substr($qName, 6) : $qName;
            if (isset($registeredUsers[strtolower($uName)])) continue;

            $rawTarget = explode('/', $q['target'] ?? '')[0];
            $comment   = $q['comment'] ?? '';

            if (strpos($qName, 'QUEUE_') !== 0 && strpos($comment, 'RTRW#') !== 0 && empty($comment)) {
                continue;
            }

            $meta     = $this->decodeCustomerComment($comment, $uName);
            $isIsolir = isset($isolirIpMap[$rawTarget]) || (($q['disabled'] ?? 'false') === 'true');
            $limit    = $q['max-limit'] ?? '2M/10M';

            $customers[] = [
                'id'               => 'PLG-' . strtoupper(substr(md5($rId . '_STATIC_' . $uName), 0, 4)),
                'router_id'        => $rId,
                'tipe_layanan'     => 'IP_ISOLIR',
                'username'         => $uName,
                'password'         => '123456',
                'profile'          => 'default',
                'original_profile' => 'default',
                'rate_limit'       => $limit,
                'ip_target'        => $rawTarget,
                'remote_ip'        => '',
                'mac_address'      => '',
                'nama'             => $meta['nama'],
                'whatsapp'         => $meta['whatsapp'],
                'paket'            => $meta['paket'],
                'harga'            => $meta['harga'],
                'jatuh_tempo'      => $meta['jatuh_tempo'],
                'alamat'           => $meta['alamat'],
                'komentar_lama'    => $meta['komentar_lama'],
                'raw_comment'      => $meta['raw_comment'],
                'needs_setup'      => $meta['needs_setup'],
                'status'           => $isIsolir ? 'Isolir' : 'Aktif',
                'comment'          => $comment
            ];
            $registeredUsers[strtolower($uName)] = true;
        }

        return $customers;
    }

    // =============================================================
    // PULL & MANAJEMEN VOUCHER MASSAL / INDIVIDUAL
    // =============================================================
    public function pullAllVouchers($routerId = null) {
        $rId = $routerId ?: $this->activeRouterId;
        $users = $this->queryPrint('/ip/hotspot/user/print');
        $vouchers = [];

        foreach ($users as $u) {
            $name = $u['name'] ?? '';
            if (empty($name) || $name === 'default-trial') continue;

            if ($this->isVoucherPattern($u)) {
                $comment = $u['comment'] ?? '';
                $batchId = 'VCH-DEFAULT';
                $harga   = 5000;

                if (preg_match('/BATCH:([A-Za-z0-9_-]+)/', $comment, $m)) {
                    $batchId = $m[1];
                }
                if (preg_match('/PRICE:(\d+)/', $comment, $mp)) {
                    $harga = (int)$mp[1];
                }

                $vouchers[] = [
                    'router_id'   => $rId,
                    'username'    => $name,
                    'password'    => $u['password'] ?? $name,
                    'profile'     => $u['profile'] ?? 'default',
                    'time_limit'  => $u['limit-uptime'] ?? '',
                    'uptime_used' => $u['uptime'] ?? '0s',
                    'bytes_in'    => (int)($u['bytes-in'] ?? 0),
                    'bytes_out'   => (int)($u['bytes-out'] ?? 0),
                    'comment'     => $comment,
                    'batch_id'    => $batchId,
                    'harga'       => $harga,
                    'disabled'    => ($u['disabled'] ?? 'false') === 'true'
                ];
            }
        }
        return $vouchers;
    }

    private function isVoucherPattern($u) {
        $comment     = $u['comment'] ?? '';
        $uptimeLimit = $u['limit-uptime'] ?? '';
        $name        = $u['name'] ?? '';
        $pass        = $u['password'] ?? '';

        if (stripos($comment, 'BATCH:') !== false || stripos($comment, 'VCH-') !== false || stripos($comment, 'mikhmon') !== false) {
            return true;
        }
        if (!empty($uptimeLimit)) {
            return true;
        }
        if ($name === $pass && strlen($name) <= 12) {
            return true;
        }
        return false;
    }

    public function batchCreateHotspotUsers($vouchers, $defaultProfile = 'default', $batchComment = '') {
        $successCount = 0;
        foreach ($vouchers as $v) {
            $uName    = $v['username'] ?? '';
            $pass     = $v['password'] ?? $uName;
            $profile  = !empty($v['profile']) ? $v['profile'] : $defaultProfile;
            $uptime   = $v['time_limit'] ?? '';
            $comment  = !empty($v['comment']) ? $v['comment'] : $batchComment;

            if (empty($uName)) continue;

            $this->write('/ip/hotspot/user/add');
            $this->write('=name=' . $uName);
            $this->write('=password=' . $pass);
            $this->write('=profile=' . $profile);
            if (!empty($uptime)) {
                $this->write('=limit-uptime=' . $uptime);
            }
            if (!empty($comment)) {
                $this->write('=comment=' . $comment);
            }
            $this->write('', true);
            $res = $this->read();

            $isDone = false;
            foreach ($res as $r) {
                if ($r === '!done') {
                    $isDone = true;
                    break;
                }
            }
            if ($isDone) $successCount++;
        }
        return $successCount;
    }

    public function removeHotspotVouchersByPattern($commentPattern) {
        if (empty($commentPattern)) return 0;
        $users = $this->queryPrint('/ip/hotspot/user/print');
        $deleted = 0;
        foreach ($users as $u) {
            $comment = $u['comment'] ?? '';
            if (stripos($comment, $commentPattern) !== false) {
                $id = $u['.id'] ?? '';
                if ($id) {
                    $this->write('/ip/hotspot/user/remove');
                    $this->write('=.id=' . $id);
                    $this->write('', true);
                    $this->read();
                    $deleted++;
                }
            }
        }
        return $deleted;
    }

    public function removeHotspotVoucherSingle($username) {
        $id = $this->findId('/ip/hotspot/user', '?name=' . $username);
        if (!$id) return false;
        $this->write('/ip/hotspot/user/remove');
        $this->write('=.id=' . $id);
        $this->write('', true);
        $this->read();
        $this->kickHotspotActive($username);
        return true;
    }

    public function addVoucherUptime($username, $additionalTime = '1h') {
        $user = $this->queryPrint('/ip/hotspot/user/print', ['?name=' . $username]);
        if (empty($user[0]['.id'])) return false;

        $id = $user[0]['.id'];
        $currentLimit = $user[0]['limit-uptime'] ?? '0s';

        $toSeconds = function($str) {
            $secs = 0;
            if (preg_match('/(\d+)w/', $str, $m)) $secs += (int)$m[1] * 7 * 86400;
            if (preg_match('/(\d+)d/', $str, $m)) $secs += (int)$m[1] * 86400;
            if (preg_match('/(\d+)h/', $str, $m)) $secs += (int)$m[1] * 3600;
            if (preg_match('/(\d+)m/', $str, $m)) $secs += (int)$m[1] * 60;
            if (preg_match('/(\d+)s/', $str, $m)) $secs += (int)$m[1];
            return $secs;
        };

        $totalSec = $toSeconds($currentLimit) + $toSeconds($additionalTime);
        if ($totalSec <= 0) $totalSec = 3600;

        $d = floor($totalSec / 86400);
        $rem = $totalSec % 86400;
        $h = floor($rem / 3600);
        $rem %= 3600;
        $m = floor($rem / 60);
        $s = $rem % 60;

        $newUptime = '';
        if ($d > 0) $newUptime .= $d . 'd';
        if ($h > 0) $newUptime .= $h . 'h';
        if ($m > 0) $newUptime .= $m . 'm';
        if ($s > 0 || empty($newUptime)) $newUptime .= $s . 's';

        $this->write('/ip/hotspot/user/set');
        $this->write('=.id=' . $id);
        $this->write('=limit-uptime=' . $newUptime);
        $this->write('', true);
        $this->read();
        return $newUptime;
    }

    // =============================================================
    // SISTEM ISOLIR FIREWALL MULTI-MODE (DROP FILTER VS NAT REDIRECT PROXY)
    // =============================================================
    public function setupIsolirFirewallRules($mode = 'DROP', $proxyPort = 8080) {
        $mode = strtoupper($mode);
        $proxyPort = (int)$proxyPort;
        if (!in_array($mode, ['DROP', 'PROXY'], true) || $proxyPort < 1 || $proxyPort > 65535) {
            $this->lastError = 'Mode isolir atau port Web Proxy tidak valid.';
            return false;
        }

        if ($mode === 'DROP') {
            $filterId = $this->findId('/ip/firewall/filter', '?comment=RTRW_ISOLIR_DROP');
            if (!$filterId) {
                if (!$this->executeCommand('/ip/firewall/filter/add', [
                    'chain' => 'forward',
                    'src-address-list' => 'ISOLIR',
                    'action' => 'drop',
                    'comment' => 'RTRW_ISOLIR_DROP'
                ])) return false;
            } elseif (!$this->executeCommand('/ip/firewall/filter/set', [
                '.id' => $filterId,
                'disabled' => 'no'
            ])) {
                return false;
            }

            $natId = $this->findId('/ip/firewall/nat', '?comment=RTRW_ISOLIR_REDIRECT');
            if ($natId && !$this->executeCommand('/ip/firewall/nat/set', [
                '.id' => $natId,
                'disabled' => 'yes'
            ])) {
                return false;
            }
        } elseif ($mode === 'PROXY') {
            if (!$this->executeCommand('/ip/proxy/set', [
                'enabled' => 'yes',
                'port' => (string)$proxyPort
            ])) return false;

            $natId = $this->findId('/ip/firewall/nat', '?comment=RTRW_ISOLIR_REDIRECT');
            if ($natId) {
                if (!$this->executeCommand('/ip/firewall/nat/set', [
                    '.id' => $natId,
                    'disabled' => 'no',
                    'to-ports' => (string)$proxyPort
                ])) return false;
            } else {
                if (!$this->executeCommand('/ip/firewall/nat/add', [
                    'chain' => 'dstnat',
                    'protocol' => 'tcp',
                    'dst-port' => '80',
                    'src-address-list' => 'ISOLIR',
                    'action' => 'redirect',
                    'to-ports' => (string)$proxyPort,
                    'comment' => 'RTRW_ISOLIR_REDIRECT'
                ])) return false;
            }

            $filterId = $this->findId('/ip/firewall/filter', '?comment=RTRW_ISOLIR_DROP');
            if ($filterId && !$this->executeCommand('/ip/firewall/filter/set', [
                '.id' => $filterId,
                'disabled' => 'yes'
            ])) {
                return false;
            }
        }
        return true;
    }

    public function setIsolirIP($ip, $isolir = true) {
        if (empty($ip)) return false;

        $cleanIp = explode('/', $ip)[0];
        $allIsolir = $this->queryPrint('/ip/firewall/address-list/print', ['?list=ISOLIR']);

        if ($isolir) {
            $found = false;
            foreach ($allIsolir as $item) {
                $itemIp = explode('/', $item['address'] ?? '')[0];
                if ($itemIp === $cleanIp) {
                    $found = true;
                    break;
                }
            }
            if (!$found) {
                $this->write('/ip/firewall/address-list/add');
                $this->write('=list=ISOLIR');
                $this->write('=address=' . $cleanIp);
                $this->write('=comment=Tagihan_Belum_Bayar');
                $this->write('', true);
                $this->read();
            }
        } else {
            foreach ($allIsolir as $item) {
                $itemIp = explode('/', $item['address'] ?? '')[0];
                if ($itemIp === $cleanIp) {
                    $id = $item['.id'] ?? '';
                    if ($id) {
                        $this->write('/ip/firewall/address-list/remove');
                        $this->write('=.id=' . $id);
                        $this->write('', true);
                        $this->read();
                    }
                }
            }
        }
        return true;
    }

    // =============================================================
    // TARIK LOG SISTEM CEPAT
    // =============================================================
    public function pullRecentLogs($limit = 15) {
        $raw = $this->queryPrint('/log/print');
        if (empty($raw)) return [];
        return array_slice(array_reverse($raw), 0, (int)$limit);
    }

    // =============================================================
    // DIRECT TARGET SHOT (< 0.1 DETIK TANPA SCANNING & SIMPAN PROFIL ASLI)
    // =============================================================
    public function toggleUserDirect($username, $serviceType = 'PPPOE', $targetStatus = null) {
        $serviceType   = strtoupper($serviceType);
        $isolirProfile = defined('PPP_ISOLIR_PROFILE') ? PPP_ISOLIR_PROFILE : 'ISOLIR';

        switch ($serviceType) {
            case 'PPPOE':
                $sec = $this->queryPrint('/ppp/secret/print', ['?name=' . $username]);
                if (empty($sec[0]['.id'])) return false;

                $currentProf       = $sec[0]['profile'] ?? 'default';
                $rawComment        = $sec[0]['comment'] ?? '';
                $meta              = $this->decodeCustomerComment($rawComment, $username);
                $isCurrentlyIsolir = (strcasecmp($currentProf, $isolirProfile) === 0);
                $newIsAktif        = ($targetStatus !== null) ? ($targetStatus === 'Aktif') : $isCurrentlyIsolir;

                if (!$newIsAktif) {
                    // Simpan profil asli sebelum dipindah ke profil ISOLIR
                    $rememberedProf = (strcasecmp($currentProf, $isolirProfile) !== 0 && !empty($currentProf))
                        ? $currentProf
                        : ($meta['original_profile'] ?? 'default');
                    $meta['original_profile'] = $rememberedProf;
                    $updatedComment = $this->encodeCustomerComment($meta);

                    $this->ensurePppProfile($isolirProfile, '128k/128k');
                    $targetProf = $isolirProfile;
                } else {
                    // Pulihkan profil asli pelanggan dari metadata komentar
                    $targetProf = (!empty($meta['original_profile']) && strcasecmp($meta['original_profile'], $isolirProfile) !== 0)
                        ? $meta['original_profile']
                        : 'default';
                    if ($targetProf !== 'default') {
                        $this->ensurePppProfile($targetProf);
                    }
                    $updatedComment = null;
                }

                $this->write('/ppp/secret/set');
                $this->write('=.id=' . $sec[0]['.id']);
                $this->write('=profile=' . $targetProf);
                $this->write('=disabled=no');
                if ($updatedComment !== null) {
                    $this->write('=comment=' . $updatedComment);
                }
                $this->write('', true);
                $this->read();

                $this->kickPppActive($username);
                return $newIsAktif ? 'Aktif' : 'Isolir';

            case 'HOTSPOT':
                $hs = $this->queryPrint('/ip/hotspot/user/print', ['?name=' . $username]);
                if (empty($hs[0]['.id'])) return false;

                $isDisabled = ($hs[0]['disabled'] ?? 'false') === 'true';
                $newIsAktif = ($targetStatus !== null) ? ($targetStatus === 'Aktif') : $isDisabled;

                $this->write('/ip/hotspot/user/set');
                $this->write('=.id=' . $hs[0]['.id']);
                $this->write('=disabled=' . ($newIsAktif ? 'no' : 'yes'));
                $this->write('', true);
                $this->read();

                $this->kickHotspotActive($username);
                return $newIsAktif ? 'Aktif' : 'Isolir';

            case 'IP_ISOLIR':
            case 'IP_BINDING':
                return null;
        }
        return null;
    }

    // =============================================================
    // PROFILE BANDWIDTH GENERATOR & KICK ACTIVE CONTROLLER
    // =============================================================
    public function ensurePppProfile($profileName, $rateLimit = '', $localAddress = '', $remoteAddress = '') {
        if (empty($profileName) || $profileName === 'default') return true;
        if (isset($this->ensuredProfiles['PPP_' . $profileName])) return true;

        $id = $this->findId('/ppp/profile', '?name=' . $profileName);
        if ($id) {
            if (!empty($rateLimit) || !empty($localAddress) || !empty($remoteAddress)) {
                $this->write('/ppp/profile/set');
                $this->write('=.id=' . $id);
                if (!empty($rateLimit))     $this->write('=rate-limit=' . $rateLimit);
                if (!empty($localAddress))  $this->write('=local-address=' . $localAddress);
                if (!empty($remoteAddress)) $this->write('=remote-address=' . $remoteAddress);
                $this->write('', true);
                $this->read();
            }
        } else {
            $this->write('/ppp/profile/add');
            $this->write('=name=' . $profileName);
            if (!empty($rateLimit))     $this->write('=rate-limit=' . $rateLimit);
            if (!empty($localAddress))  $this->write('=local-address=' . $localAddress);
            if (!empty($remoteAddress)) $this->write('=remote-address=' . $remoteAddress);
            $this->write('', true);
            $this->read();
        }

        $this->ensuredProfiles['PPP_' . $profileName] = true;
        return true;
    }

    public function ensureHotspotProfile($profileName, $rateLimit = '') {
        if (empty($profileName) || $profileName === 'default') return true;
        if (isset($this->ensuredProfiles['HS_' . $profileName])) return true;

        $id = $this->findId('/ip/hotspot/user/profile', '?name=' . $profileName);
        if ($id) {
            if (!empty($rateLimit)) {
                $this->write('/ip/hotspot/user/profile/set');
                $this->write('=.id=' . $id);
                $this->write('=rate-limit=' . $rateLimit);
                $this->write('', true);
                $this->read();
            }
        } else {
            $this->write('/ip/hotspot/user/profile/add');
            $this->write('=name=' . $profileName);
            if (!empty($rateLimit)) $this->write('=rate-limit=' . $rateLimit);
            $this->write('', true);
            $this->read();
        }

        $this->ensuredProfiles['HS_' . $profileName] = true;
        return true;
    }

    public function pullProfiles($serviceType) {
        $serviceType = strtoupper($serviceType);
        if ($serviceType === 'PPPOE') {
            $rows = $this->queryPrint('/ppp/profile/print');
        } elseif ($serviceType === 'HOTSPOT') {
            $rows = $this->queryPrint('/ip/hotspot/user/profile/print');
        } else {
            $this->lastError = 'Tipe layanan profile tidak valid.';
            return false;
        }
        if ($this->lastError !== '') return false;

        $profiles = [];
        foreach ($rows as $row) {
            if (empty($row['name'])) continue;
            $profiles[] = [
                'id' => $row['.id'] ?? '',
                'name' => $row['name'],
                'rate_limit' => $row['rate-limit'] ?? '',
                'local_address' => $row['local-address'] ?? '',
                'remote_address' => $row['remote-address'] ?? '',
                'session_timeout' => $row['session-timeout'] ?? '',
                'shared_users' => $row['shared-users'] ?? ''
            ];
        }
        usort($profiles, function($a, $b) {
            if ($a['name'] === 'default') return -1;
            if ($b['name'] === 'default') return 1;
            return strcasecmp($a['name'], $b['name']);
        });
        return $profiles;
    }

    public function saveProfile($serviceType, $profileName, $rateLimit, $profileId = '') {
        $serviceType = strtoupper($serviceType);
        if (!in_array($serviceType, ['PPPOE', 'HOTSPOT'], true)) {
            $this->lastError = 'Tipe layanan profile tidak valid.';
            return false;
        }
        $profileName = trim((string)$profileName);
        if ($profileName === '' || strlen($profileName) > 64 || preg_match('/[\r\n#]/', $profileName)) {
            $this->lastError = 'Nama profile wajib diisi dan tidak boleh mengandung baris baru atau tanda #.';
            return false;
        }
        if ($profileName === 'default' && $profileId === '') {
            $this->lastError = 'Profile default bawaan tidak dapat dibuat ulang.';
            return false;
        }

        $path = $serviceType === 'PPPOE' ? '/ppp/profile' : '/ip/hotspot/user/profile';
        $params = ['name' => $profileName];

        if ($profileId !== '') {
            $profiles = $this->pullProfiles($serviceType);
            if ($profiles === false) return false;
            $found = false;
            $currentName = '';
            foreach ($profiles as $profile) {
                if ($profile['id'] === $profileId) {
                    $found = true;
                    $currentName = $profile['name'];
                    if ($profile['name'] === 'default') {
                        $this->lastError = 'Profile default bawaan tidak dapat diedit.';
                        return false;
                    }
                    break;
                }
            }
            if (!$found) {
                $this->lastError = 'Profile yang akan diedit tidak ditemukan.';
                return false;
            }
            if (strcasecmp($currentName, $profileName) !== 0) {
                foreach ($profiles as $profile) {
                    if ($profile['id'] !== $profileId && strcasecmp($profile['name'], $profileName) === 0) {
                        $this->lastError = 'Nama profile sudah digunakan.';
                        return false;
                    }
                }
                $usersPath = $serviceType === 'PPPOE' ? '/ppp/secret/print' : '/ip/hotspot/user/print';
                $accounts = $this->queryPrint($usersPath);
                if ($this->lastError !== '') return false;
                foreach ($accounts as $account) {
                    if (($account['profile'] ?? '') === $currentName) {
                        $this->lastError = 'Nama profile tidak dapat diubah selama masih digunakan akun ' . ($account['name'] ?? 'MikroTik') . '.';
                        return false;
                    }
                }
            }
            $params['.id'] = $profileId;
            $params['rate-limit'] = $rateLimit;
            return $this->executeCommand($path . '/set', $params);
        }

        $profiles = $this->pullProfiles($serviceType);
        if ($profiles === false) return false;
        foreach ($profiles as $profile) {
            if (strcasecmp($profile['name'], $profileName) === 0) {
                $this->lastError = 'Nama profile sudah digunakan.';
                return false;
            }
        }
        if ($rateLimit !== '') $params['rate-limit'] = $rateLimit;
        return $this->executeCommand($path . '/add', $params);
    }

    public function deleteProfile($serviceType, $profileId) {
        $serviceType = strtoupper($serviceType);
        if (!in_array($serviceType, ['PPPOE', 'HOTSPOT'], true) || $profileId === '') {
            $this->lastError = 'Permintaan hapus profile tidak valid.';
            return false;
        }
        $profiles = $this->pullProfiles($serviceType);
        if ($profiles === false) return false;
        $profileName = null;
        foreach ($profiles as $profile) {
            if ($profile['id'] === $profileId) {
                $profileName = $profile['name'];
                break;
            }
        }
        if ($profileName === null) {
            $this->lastError = 'Profile tidak ditemukan.';
            return false;
        }
        if ($profileName === 'default') {
            $this->lastError = 'Profile default bawaan tidak dapat dihapus.';
            return false;
        }

        $usersPath = $serviceType === 'PPPOE' ? '/ppp/secret/print' : '/ip/hotspot/user/print';
        $accounts = $this->queryPrint($usersPath);
        if ($this->lastError !== '') return false;
        foreach ($accounts as $account) {
            if (($account['profile'] ?? '') === $profileName) {
                $this->lastError = 'Profile masih digunakan akun ' . ($account['name'] ?? 'MikroTik') . '.';
                return false;
            }
        }

        $path = $serviceType === 'PPPOE' ? '/ppp/profile' : '/ip/hotspot/user/profile';
        return $this->executeCommand($path . '/remove', ['.id' => $profileId]);
    }

    public function kickPppActive($username) {
        $actives = $this->queryPrint('/ppp/active/print', ['?name=' . $username]);
        foreach ($actives as $act) {
            $actId = $act['.id'] ?? '';
            if ($actId) {
                $this->write('/ppp/active/remove');
                $this->write('=.id=' . $actId);
                $this->write('', true);
                $this->read();
            }
        }
        return true;
    }

    public function kickHotspotActive($username) {
        $actives = $this->queryPrint('/ip/hotspot/active/print', ['?user=' . $username]);
        foreach ($actives as $act) {
            $actId = $act['.id'] ?? '';
            if ($actId) {
                $this->write('/ip/hotspot/active/remove');
                $this->write('=.id=' . $actId);
                $this->write('', true);
                $this->read();
            }
        }
        return true;
    }

    // =============================================================
    // CRUD INDIVIDUAL PELANGGAN MULTI-SERVICE
    // =============================================================
    public function syncPppSecret($username, $password, $profile = 'default', $rateLimit = '', $remoteIp = '', $comment = '', $disabled = 'no') {
        $id = $this->findId('/ppp/secret', '?name=' . $username);
        if ($id) {
            $params = [
                '.id'      => $id,
                'password' => $password,
                'profile'  => (!empty($profile) ? $profile : 'default'),
                'disabled' => $disabled
            ];
            if (!empty($remoteIp)) $params['remote-address'] = $remoteIp;
            if (!empty($comment))  $params['comment'] = $comment;
            $ok = $this->executeCommand('/ppp/secret/set', $params);
        } else {
            $params = [
                'name'     => $username,
                'password' => $password,
                'service'  => 'pppoe',
                'profile'  => (!empty($profile) ? $profile : 'default'),
                'disabled' => $disabled
            ];
            if (!empty($remoteIp)) $params['remote-address'] = $remoteIp;
            if (!empty($comment))  $params['comment'] = $comment;
            $ok = $this->executeCommand('/ppp/secret/add', $params);
        }
        if (!$ok) return false;
        $check = $this->queryPrint('/ppp/secret/print', ['?name=' . $username]);
        return !empty($check) && ($check[0]['name'] ?? '') === $username;
    }

    public function setStatusPppSecret($username, $aktif = true, $normalProfile = 'default', $isolirProfile = 'ISOLIR', $newComment = '') {
        $id = $this->findId('/ppp/secret', '?name=' . $username);
        if (!$id) return false;

        if ($aktif) {
            if (empty($normalProfile) || strcasecmp($normalProfile, $isolirProfile) === 0) {
                $normalProfile = 'default';
            }
            if ($normalProfile !== 'default') {
                $this->ensurePppProfile($normalProfile);
            }
            $targetProfile = $normalProfile;
        } else {
            $this->ensurePppProfile($isolirProfile, '128k/128k');
            $targetProfile = $isolirProfile;
        }

        $this->write('/ppp/secret/set');
        $this->write('=.id=' . $id);
        $this->write('=profile=' . $targetProfile);
        $this->write('=disabled=no');
        if (!empty($newComment)) {
            $this->write('=comment=' . $newComment);
        }

        $this->write('', true);
        $this->read();

        $this->kickPppActive($username);
        return true;
    }

    public function removePppSecret($username) {
        $id = $this->findId('/ppp/secret', '?name=' . $username);
        if (!$id) return false;
        $this->write('/ppp/secret/remove');
        $this->write('=.id=' . $id);
        $this->write('', true);
        $this->read();
        $this->kickPppActive($username);
        return true;
    }

    public function syncHotspotUser($username, $password, $profile = 'default', $rateLimit = '', $comment = '', $disabled = 'no') {
        $id = $this->findId('/ip/hotspot/user', '?name=' . $username);
        if ($id) {
            $params = [
                '.id'      => $id,
                'password' => $password,
                'profile'  => (!empty($profile) ? $profile : 'default'),
                'disabled' => $disabled
            ];
            if (!empty($comment)) $params['comment'] = $comment;
            $ok = $this->executeCommand('/ip/hotspot/user/set', $params);
        } else {
            $params = [
                'name'     => $username,
                'password' => $password,
                'profile'  => (!empty($profile) ? $profile : 'default'),
                'disabled' => $disabled
            ];
            if (!empty($comment)) $params['comment'] = $comment;
            $ok = $this->executeCommand('/ip/hotspot/user/add', $params);
        }
        if (!$ok) return false;
        $check = $this->queryPrint('/ip/hotspot/user/print', ['?name=' . $username]);
        return !empty($check) && ($check[0]['name'] ?? '') === $username;
    }

    public function setStatusHotspot($username, $aktif = true, $newComment = '') {
        $id = $this->findId('/ip/hotspot/user', '?name=' . $username);
        if (!$id) return false;

        $this->write('/ip/hotspot/user/set');
        $this->write('=.id=' . $id);
        $this->write('=disabled=' . ($aktif ? 'no' : 'yes'));
        if (!empty($newComment)) {
            $this->write('=comment=' . $newComment);
        }
        $this->write('', true);
        $this->read();

        $this->kickHotspotActive($username);
        return true;
    }

    public function removeHotspotUser($username) {
        $id = $this->findId('/ip/hotspot/user', '?name=' . $username);
        if (!$id) return false;
        $this->write('/ip/hotspot/user/remove');
        $this->write('=.id=' . $id);
        $this->write('', true);
        $this->read();
        $this->kickHotspotActive($username);
        return true;
    }

    public function syncSimpleQueue($name, $targetIp, $rateLimit = '2M/10M', $comment = '', $disabled = 'no') {
        if (empty($targetIp)) return false;

        $queueName = (strpos($name, 'QUEUE_') === 0) ? $name : 'QUEUE_' . $name;
        $id = $this->findId('/queue/simple', '?name=' . $queueName);

        if ($id) {
            $this->write('/queue/simple/set');
            $this->write('=.id=' . $id);
            $this->write('=target=' . $targetIp);
            if (!empty($rateLimit)) $this->write('=max-limit=' . $rateLimit);
            if (!empty($comment))   $this->write('=comment=' . $comment);
            $this->write('=disabled=' . $disabled);
            $this->write('', true);
            $this->read();
        } else {
            $this->write('/queue/simple/add');
            $this->write('=name=' . $queueName);
            $this->write('=target=' . $targetIp);
            if (!empty($rateLimit)) $this->write('=max-limit=' . $rateLimit);
            if (!empty($comment))   $this->write('=comment=' . $comment);
            $this->write('=disabled=' . $disabled);
            $this->write('', true);
            $this->read();
        }
        return true;
    }

    public function removeSimpleQueue($name) {
        $queueName = (strpos($name, 'QUEUE_') === 0) ? $name : 'QUEUE_' . $name;
        $id = $this->findId('/queue/simple', '?name=' . $queueName);
        if (!$id) return false;

        $this->write('/queue/simple/remove');
        $this->write('=.id=' . $id);
        $this->write('', true);
        $this->read();
        return true;
    }

    public function syncIpBinding($mac, $ip = '', $type = 'bypassed', $comment = '') {
        if (empty($mac)) return false;

        $id = $this->findId('/ip/hotspot/ip-binding', '?mac-address=' . $mac);
        if ($id) {
            $this->write('/ip/hotspot/ip-binding/set');
            $this->write('=.id=' . $id);
            if (!empty($ip))      $this->write('=address=' . $ip);
            $this->write('=type=' . $type);
            $this->write('=disabled=no');
            if (!empty($comment)) $this->write('=comment=' . $comment);
            $this->write('', true);
            $this->read();
        } else {
            $this->write('/ip/hotspot/ip-binding/add');
            $this->write('=mac-address=' . $mac);
            if (!empty($ip))      $this->write('=address=' . $ip);
            $this->write('=type=' . $type);
            $this->write('=disabled=no');
            if (!empty($comment)) $this->write('=comment=' . $comment);
            $this->write('', true);
            $this->read();
        }
        return true;
    }

    public function setStatusIpBinding($mac, $aktif = true, $newComment = '') {
        if (empty($mac)) return false;

        $id = $this->findId('/ip/hotspot/ip-binding', '?mac-address=' . $mac);
        if (!$id) return false;

        $type = $aktif ? 'bypassed' : 'blocked';
        $this->write('/ip/hotspot/ip-binding/set');
        $this->write('=.id=' . $id);
        $this->write('=type=' . $type);
        $this->write('=disabled=no');
        if (!empty($newComment)) {
            $this->write('=comment=' . $newComment);
        }
        $this->write('', true);
        $this->read();
        return true;
    }

    public function removeIpBinding($mac) {
        if (empty($mac)) return false;

        $id = $this->findId('/ip/hotspot/ip-binding', '?mac-address=' . $mac);
        if (!$id) return false;

        $this->write('/ip/hotspot/ip-binding/remove');
        $this->write('=.id=' . $id);
        $this->write('', true);
        $this->read();
        return true;
    }

    // =============================================================
    // UNIFIED SYNCHRONIZER
    // =============================================================
    public function syncCustomerRouter($serviceType, $action, $data) {
        $username      = $data['username'] ?? '';
        $password      = $data['password'] ?? '123456';
        $profile       = $data['profile'] ?? 'default';
        $origProfile   = $data['original_profile'] ?? $profile;
        $rateLimit     = $data['rate_limit'] ?? '2M/10M';
        $ip            = !empty($data['ip_target']) ? $data['ip_target'] : ($data['remote_ip'] ?? '');
        $remoteIp      = $data['remote_ip'] ?? '';
        $mac           = $data['mac_address'] ?? '';
        $isAktif       = ($data['status'] ?? 'Aktif') === 'Aktif';
        $isolirProfile = defined('PPP_ISOLIR_PROFILE') ? PPP_ISOLIR_PROFILE : 'ISOLIR';

        if (!empty($origProfile) && strcasecmp($origProfile, $isolirProfile) !== 0) {
            $data['original_profile'] = $origProfile;
        }
        $metaComment = $this->encodeCustomerComment($data);

        switch (strtoupper($serviceType)) {
            case 'PPPOE':
                if ($action === 'save') {
                    return $this->syncPppSecret($username, $password, $profile, $rateLimit, $remoteIp, $metaComment, $isAktif ? 'no' : 'yes');
                } elseif ($action === 'toggle') {
                    $restoreProfile = (!empty($data['original_profile']) && strcasecmp($data['original_profile'], $isolirProfile) !== 0)
                        ? $data['original_profile']
                        : $profile;
                    if ($isAktif && (empty($restoreProfile) || strcasecmp($restoreProfile, $isolirProfile) === 0)) {
                        $restoreProfile = 'default';
                    }
                    return $this->setStatusPppSecret($username, $isAktif, $restoreProfile, $isolirProfile, $metaComment);
                } elseif ($action === 'delete') {
                    return $this->removePppSecret($username);
                }
                break;

            case 'HOTSPOT':
                if ($action === 'save') {
                    return $this->syncHotspotUser($username, $password, $profile, $rateLimit, $metaComment, $isAktif ? 'no' : 'yes');
                } elseif ($action === 'toggle') {
                    return $this->setStatusHotspot($username, $isAktif, $metaComment);
                } elseif ($action === 'delete') {
                    return $this->removeHotspotUser($username);
                }
                break;

            case 'IP_ISOLIR':
                if ($action === 'save' || $action === 'toggle') {
                    if (!empty($ip)) {
                        $this->setIsolirIP($ip, !$isAktif);
                        $this->syncSimpleQueue($username, $ip, $rateLimit, $metaComment, 'no');
                    }
                    return true;
                } elseif ($action === 'delete') {
                    if (!empty($ip)) {
                        $this->setIsolirIP($ip, false);
                    }
                    $this->removeSimpleQueue($username);
                    return true;
                }
                break;

            case 'IP_BINDING':
                if ($action === 'save') {
                    $this->syncIpBinding($mac, $ip, $isAktif ? 'bypassed' : 'blocked', $metaComment);
                    if (!empty($ip)) {
                        $this->syncSimpleQueue($username, $ip, $rateLimit, $metaComment, 'no');
                    }
                    return true;
                } elseif ($action === 'toggle') {
                    $this->setStatusIpBinding($mac, $isAktif, $metaComment);
                    if (!empty($ip)) {
                        $this->syncSimpleQueue($username, $ip, $rateLimit, $metaComment, 'no');
                    }
                    return true;
                } elseif ($action === 'delete') {
                    $this->removeIpBinding($mac);
                    $this->removeSimpleQueue($username);
                    return true;
                }
                break;
        }
        return false;
    }

    public function disconnect() {
        if ($this->socket) {
            @fclose($this->socket);
            $this->socket = null;
        }
        $this->connected = false;
    }
}
