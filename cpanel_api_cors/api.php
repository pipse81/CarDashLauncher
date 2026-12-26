<?php
declare(strict_types=1);

// Allow both car.crownfoodsco.com AND the Android APK (WebViewAssetLoader origin) to sync Trips to MySQL
$origin = $_SERVER['HTTP_ORIGIN'] ?? '*';
header('Access-Control-Allow-Origin: ' . $origin);
header('Access-Control-Allow-Methods: GET, POST, OPTIONS');
header('Access-Control-Allow-Headers: Content-Type, X-CarDash-Pin');
header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store, no-cache, must-revalidate, max-age=0');

if ($_SERVER['REQUEST_METHOD'] === 'OPTIONS') {
    http_response_code(204);
    exit;
}

if (!file_exists(__DIR__ . '/config.php')) {
    http_response_code(500);
    echo json_encode(['ok' => false, 'error' => 'config.php missing']);
    exit;
}

require_once __DIR__ . '/config.php';

function jsonOut(array $payload, int $code = 200): void {
    http_response_code($code);
    echo json_encode($payload, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function getPdo(): PDO {
    if (DB_NAME === 'your_cpanel_dbname' || DB_USER === 'your_cpanel_dbuser') {
        jsonOut([
            'ok' => false,
            'configured' => false,
            'error' => 'Database credentials not configured in config.php yet.'
        ], 200);
    }
    try {
        $dsn = 'mysql:host=' . DB_HOST . ';dbname=' . DB_NAME . ';charset=utf8mb4';
        $pdo = new PDO($dsn, DB_USER, DB_PASS, [
            PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
            PDO::ATTR_EMULATE_PREPARES => false,
        ]);
        ensureSchema($pdo);
        return $pdo;
    } catch (Throwable $e) {
        jsonOut([
            'ok' => false,
            'configured' => true,
            'error' => 'DB connection failed: ' . $e->getMessage()
        ], 500);
    }
}

function ensureSchema(PDO $pdo): void {
    $pdo->exec("
        CREATE TABLE IF NOT EXISTS `cardash_trips` (
          `id` INT UNSIGNED NOT NULL AUTO_INCREMENT,
          `client_uid` VARCHAR(64) NOT NULL,
          `start_time` DATETIME NOT NULL,
          `end_time` DATETIME NOT NULL,
          `from_location` VARCHAR(180) NOT NULL DEFAULT 'Unknown',
          `to_location` VARCHAR(180) NOT NULL DEFAULT 'Unknown',
          `start_lat` DECIMAL(10,7) NULL,
          `start_lon` DECIMAL(10,7) NULL,
          `end_lat` DECIMAL(10,7) NULL,
          `end_lon` DECIMAL(10,7) NULL,
          `distance_km` DECIMAL(10,2) NOT NULL DEFAULT 0.00,
          `duration_sec` INT UNSIGNED NOT NULL DEFAULT 0,
          `avg_speed_kmh` SMALLINT UNSIGNED NOT NULL DEFAULT 0,
          `max_speed_kmh` SMALLINT UNSIGNED NOT NULL DEFAULT 0,
          `fuel_liters` DECIMAL(8,2) NOT NULL DEFAULT 0.00,
          `fuel_cost` DECIMAL(10,2) NOT NULL DEFAULT 0.00,
          `notes` VARCHAR(255) NOT NULL DEFAULT '',
          `created_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
          PRIMARY KEY (`id`),
          UNIQUE KEY `uniq_client_uid` (`client_uid`),
          KEY `idx_start_time` (`start_time`)
        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
    ");

    $pdo->exec("
        CREATE TABLE IF NOT EXISTS `cardash_meta` (
          `meta_key` VARCHAR(64) NOT NULL,
          `meta_value` VARCHAR(255) NOT NULL,
          `updated_at` TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
          PRIMARY KEY (`meta_key`)
        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
    ");
}

function verifyPinIfSet(?array $body): void {
    if (API_PIN === '') return;
    $provided = $_SERVER['HTTP_X_CARDASH_PIN'] ?? ($body['pin'] ?? ($_GET['pin'] ?? ''));
    if (!hash_equals(API_PIN, (string)$provided)) {
        jsonOut(['ok' => false, 'error' => 'Invalid API PIN'], 403);
    }
}

$action = $_GET['action'] ?? 'status';
$rawBody = file_get_contents('php://input');
$body = $rawBody ? json_decode($rawBody, true) : [];
if (!is_array($body)) $body = [];

$pdo = getPdo();

switch ($action) {
    case 'status': {
        $count = (int)$pdo->query("SELECT COUNT(*) FROM cardash_trips")->fetchColumn();
        $odoStmt = $pdo->prepare("SELECT meta_value FROM cardash_meta WHERE meta_key = 'total_odo_km'");
        $odoStmt->execute();
        $odoVal = $odoStmt->fetchColumn();
        jsonOut([
            'ok' => true,
            'configured' => true,
            'trips_count' => $count,
            'total_odo_km' => $odoVal !== false ? (float)$odoVal : null
        ]);
    }

    case 'trips': {
        $limit = min(500, max(10, (int)($_GET['limit'] ?? 200)));
        $stmt = $pdo->prepare("
            SELECT id, client_uid, start_time, end_time, from_location, to_location,
                   start_lat, start_lon, end_lat, end_lon,
                   distance_km, duration_sec, avg_speed_kmh, max_speed_kmh,
                   fuel_liters, fuel_cost, notes
            FROM cardash_trips
            ORDER BY start_time DESC, id DESC
            LIMIT :lim
        ");
        $stmt->bindValue(':lim', $limit, PDO::PARAM_INT);
        $stmt->execute();
        $rows = $stmt->fetchAll();

        $summary = $pdo->query("
            SELECT COUNT(*) AS total_trips,
                   COALESCE(SUM(distance_km), 0) AS total_km,
                   COALESCE(SUM(duration_sec), 0) AS total_sec,
                   COALESCE(SUM(fuel_liters), 0) AS total_liters,
                   COALESCE(SUM(fuel_cost), 0) AS total_cost,
                   COALESCE(MAX(max_speed_kmh), 0) AS top_speed
            FROM cardash_trips
        ")->fetch();

        $odoStmt = $pdo->prepare("SELECT meta_value FROM cardash_meta WHERE meta_key = 'total_odo_km'");
        $odoStmt->execute();
        $odoVal = $odoStmt->fetchColumn();

        jsonOut([
            'ok' => true,
            'trips' => $rows,
            'summary' => $summary,
            'total_odo_km' => $odoVal !== false ? (float)$odoVal : null
        ]);
    }

    case 'save_trip': {
        verifyPinIfSet($body);
        $uid = trim((string)($body['client_uid'] ?? ''));
        if ($uid === '') $uid = 'trip_' . bin2hex(random_bytes(8));
        $startTime = (string)($body['start_time'] ?? date('Y-m-d H:i:s'));
        $endTime   = (string)($body['end_time'] ?? date('Y-m-d H:i:s'));
        $fromLoc   = mb_substr(trim((string)($body['from_location'] ?? 'Current Location')), 0, 180);
        $toLoc     = mb_substr(trim((string)($body['to_location'] ?? 'Destination')), 0, 180);
        $distKm    = max(0.0, (float)($body['distance_km'] ?? 0));
        $durSec    = max(0, (int)($body['duration_sec'] ?? 0));
        $avgSpd    = max(0, min(400, (int)($body['avg_speed_kmh'] ?? 0)));
        $maxSpd    = max(0, min(400, (int)($body['max_speed_kmh'] ?? 0)));
        $fuelL     = max(0.0, (float)($body['fuel_liters'] ?? 0));
        $fuelCost  = max(0.0, (float)($body['fuel_cost'] ?? 0));
        $notes     = mb_substr(trim((string)($body['notes'] ?? '')), 0, 255);

        $startLat = isset($body['start_lat']) && is_numeric($body['start_lat']) ? (float)$body['start_lat'] : null;
        $startLon = isset($body['start_lon']) && is_numeric($body['start_lon']) ? (float)$body['start_lon'] : null;
        $endLat   = isset($body['end_lat'])   && is_numeric($body['end_lat'])   ? (float)$body['end_lat']   : null;
        $endLon   = isset($body['end_lon'])   && is_numeric($body['end_lon'])   ? (float)$body['end_lon']   : null;

        $stmt = $pdo->prepare("
            INSERT INTO cardash_trips
              (client_uid, start_time, end_time, from_location, to_location,
               start_lat, start_lon, end_lat, end_lon,
               distance_km, duration_sec, avg_speed_kmh, max_speed_kmh,
               fuel_liters, fuel_cost, notes)
            VALUES
              (:uid, :st, :et, :fl, :tl, :slat, :slon, :elat, :elon, :dkm, :dsec, :avg, :maxs, :flit, :fcost, :notes)
            ON DUPLICATE KEY UPDATE
              end_time = VALUES(end_time),
              from_location = VALUES(from_location),
              to_location = VALUES(to_location),
              distance_km = VALUES(distance_km),
              duration_sec = VALUES(duration_sec),
              avg_speed_kmh = VALUES(avg_speed_kmh),
              max_speed_kmh = VALUES(max_speed_kmh),
              fuel_liters = VALUES(fuel_liters),
              fuel_cost = VALUES(fuel_cost),
              notes = VALUES(notes)
        ");
        $stmt->execute([
            ':uid' => $uid, ':st' => $startTime, ':et' => $endTime,
            ':fl' => $fromLoc, ':tl' => $toLoc,
            ':slat' => $startLat, ':slon' => $startLon, ':elat' => $endLat, ':elon' => $endLon,
            ':dkm' => $distKm, ':dsec' => $durSec, ':avg' => $avgSpd, ':maxs' => $maxSpd,
            ':flit' => $fuelL, ':fcost' => $fuelCost, ':notes' => $notes
        ]);

        if (isset($body['total_odo_km']) && is_numeric($body['total_odo_km'])) {
            $mStmt = $pdo->prepare("
                INSERT INTO cardash_meta (meta_key, meta_value) VALUES ('total_odo_km', :v)
                ON DUPLICATE KEY UPDATE meta_value = VALUES(meta_value)
            ");
            $mStmt->execute([':v' => number_format((float)$body['total_odo_km'], 2, '.', '')]);
        }

        jsonOut(['ok' => true, 'client_uid' => $uid, 'id' => (int)$pdo->lastInsertId()]);
    }

    case 'sync_odo': {
        verifyPinIfSet($body);
        if (!isset($body['total_odo_km']) || !is_numeric($body['total_odo_km'])) {
            jsonOut(['ok' => false, 'error' => 'Missing total_odo_km'], 400);
        }
        $mStmt = $pdo->prepare("
            INSERT INTO cardash_meta (meta_key, meta_value) VALUES ('total_odo_km', :v)
            ON DUPLICATE KEY UPDATE meta_value = VALUES(meta_value)
        ");
        $mStmt->execute([':v' => number_format((float)$body['total_odo_km'], 2, '.', '')]);
        jsonOut(['ok' => true]);
    }

    case 'delete_trip': {
        verifyPinIfSet($body);
        $uid = trim((string)($body['client_uid'] ?? ''));
        $id  = (int)($body['id'] ?? 0);
        if ($uid !== '') {
            $stmt = $pdo->prepare("DELETE FROM cardash_trips WHERE client_uid = :uid");
            $stmt->execute([':uid' => $uid]);
        } elseif ($id > 0) {
            $stmt = $pdo->prepare("DELETE FROM cardash_trips WHERE id = :id");
            $stmt->execute([':id' => $id]);
        } else {
            jsonOut(['ok' => false, 'error' => 'Missing id or client_uid'], 400);
        }
        jsonOut(['ok' => true]);
    }

    case 'export_csv': {
        header('Content-Type: text/csv; charset=utf-8');
        header('Content-Disposition: attachment; filename="CarDash_Trips_' . date('Y-m-d') . '.csv"');
        echo "\xEF\xBB\xBF";
        $out = fopen('php://output', 'w');
        fputcsv($out, ['ID', 'Start Time', 'End Time', 'From', 'To', 'Distance (km)', 'Duration (min)', 'Avg Speed (km/h)', 'Max Speed (km/h)', 'Fuel (L)', 'Cost (EGP)', 'Notes']);
        $rows = $pdo->query("SELECT * FROM cardash_trips ORDER BY start_time DESC, id DESC")->fetchAll();
        foreach ($rows as $r) {
            fputcsv($out, [
                $r['id'], $r['start_time'], $r['end_time'], $r['from_location'], $r['to_location'],
                $r['distance_km'], round(((int)$r['duration_sec']) / 60, 1),
                $r['avg_speed_kmh'], $r['max_speed_kmh'], $r['fuel_liters'], $r['fuel_cost'], $r['notes']
            ]);
        }
        fclose($out);
        exit;
    }

    default:
        jsonOut(['ok' => false, 'error' => 'Unknown action'], 400);
}
