<?php
declare(strict_types=1);
require_once __DIR__ . '/config.php';

$pin = null;
$dbErr = '';

try {
    if (DB_NAME !== 'your_cpanel_dbname') {
        $dsn = 'mysql:host=' . DB_HOST . ';dbname=' . DB_NAME . ';charset=utf8mb4';
        $pdo = new PDO($dsn, DB_USER, DB_PASS, [
            PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
        ]);
        $stmt = $pdo->prepare("SELECT meta_value FROM cardash_meta WHERE meta_key = 'parking_pin'");
        $stmt->execute();
        $raw = $stmt->fetchColumn();
        if ($raw) {
            $decoded = json_decode((string)$raw, true);
            if (is_array($decoded) && isset($decoded['lat'], $decoded['lon'])) {
                $pin = $decoded;
            }
        }
    }
} catch (Throwable $e) {
    $dbErr = $e->getMessage();
}

// Instant redirect mode: https://car.crownfoodsco.com/park.php?go=1
if ($pin && isset($_GET['go']) && $_GET['go'] === '1') {
    $dest = $pin['lat'] . ',' . $pin['lon'];
    header('Location: https://www.google.com/maps/dir/?api=1&destination=' . rawurlencode($dest) . '&travelmode=walking', true, 302);
    exit;
}

$lat = $pin ? (float)$pin['lat'] : null;
$lon = $pin ? (float)$pin['lon'] : null;
$area = $pin ? htmlspecialchars((string)($pin['area'] ?? 'Parked Car'), ENT_QUOTES, 'UTF-8') : '';
$note = $pin ? htmlspecialchars((string)($pin['note'] ?? ''), ENT_QUOTES, 'UTF-8') : '';
$timeMs = $pin && isset($pin['time']) ? (int)$pin['time'] : 0;

$walkUrl = $pin ? "https://www.google.com/maps/dir/?api=1&destination={$lat},{$lon}&travelmode=walking" : '#';
$pinUrl  = $pin ? "https://www.google.com/maps/search/?api=1&query={$lat},{$lon}" : '#';
$appleUrl = $pin ? "https://maps.apple.com/?daddr={$lat},{$lon}&dirflg=w" : '#';
$waText  = $pin ? rawurlencode("My Parked Car ({$pin['area']}): https://www.google.com/maps/search/?api=1&query={$lat},{$lon}") : '';
$waUrl   = $pin ? "https://wa.me/?text={$waText}" : '#';
?>
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover" />
  <meta name="apple-mobile-web-app-capable" content="yes" />
  <meta name="apple-mobile-web-app-status-bar-style" content="black-translucent" />
  <meta name="apple-mobile-web-app-title" content="Find My Car" />
  <meta name="theme-color" content="#060912" />
  <title>Find My Car — CarDash Ultra</title>
  <style>
    * { box-sizing: border-box; margin: 0; padding: 0; }
    body {
      min-height: 100dvh;
      font-family: -apple-system, BlinkMacSystemFont, "SF Pro Display", sans-serif;
      background: #060912;
      background-image: radial-gradient(circle at 20% 10%, rgba(0,229,255,0.12), transparent 50%),
                        radial-gradient(circle at 80% 90%, rgba(16,185,129,0.10), transparent 50%);
      color: #F8FAFC;
      display: flex;
      align-items: center;
      justify-content: center;
      padding: 20px;
    }
    .card {
      width: 100%;
      max-width: 420px;
      background: rgba(19, 26, 44, 0.88);
      border: 1px solid rgba(255, 255, 255, 0.10);
      border-radius: 26px;
      padding: 24px 20px;
      box-shadow: 0 24px 60px rgba(0, 0, 0, 0.5);
      backdrop-filter: blur(22px);
      -webkit-backdrop-filter: blur(22px);
      text-align: center;
    }
    .badge {
      display: inline-flex;
      align-items: center;
      gap: 7px;
      padding: 6px 13px;
      border-radius: 999px;
      background: rgba(16, 185, 129, 0.16);
      border: 1px solid rgba(16, 185, 129, 0.45);
      color: #10B981;
      font-size: 12px;
      font-weight: 800;
      letter-spacing: 0.4px;
      margin-bottom: 14px;
    }
    h1 { font-size: 24px; font-weight: 800; margin-bottom: 6px; }
    .sub { font-size: 14px; color: #94A3B8; margin-bottom: 14px; }
    .note-box {
      background: rgba(10, 15, 27, 0.8);
      border: 1px solid rgba(255, 255, 255, 0.08);
      border-radius: 14px;
      padding: 12px;
      margin-bottom: 18px;
      font-size: 13.5px;
      color: #E2E8F0;
    }
    .coords { font-size: 11.5px; color: #64748B; margin-top: 6px; font-variant-numeric: tabular-nums; }
    .btn {
      display: flex;
      align-items: center;
      justify-content: center;
      gap: 8px;
      width: 100%;
      height: 52px;
      border-radius: 15px;
      text-decoration: none;
      font-size: 15px;
      font-weight: 800;
      margin-bottom: 10px;
      transition: transform 0.14s ease;
    }
    .btn:active { transform: scale(0.97); }
    .btn-primary { background: #00E5FF; color: #060912; }
    .btn-secondary {
      background: rgba(255, 255, 255, 0.07);
      border: 1px solid rgba(255, 255, 255, 0.10);
      color: #F8FAFC;
      height: 46px;
      font-size: 14px;
    }
    .row { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
    .hint { font-size: 11.5px; color: #64748B; margin-top: 10px; line-height: 1.5; }
  </style>
</head>
<body>
  <div class="card">
    <div class="badge">● CARDASH CLOUD PARKING PIN</div>
    <?php if ($pin): ?>
      <h1><?= $area ?></h1>
      <div class="sub" id="parkedWhen">Loading time...</div>
      <div class="note-box">
        <?php if ($note !== ''): ?>
          <div style="font-weight:700; color:#00E5FF; margin-bottom:4px;">Note: <?= $note ?></div>
        <?php endif; ?>
        <div class="coords">GPS: <?= number_format($lat, 6) ?>, <?= number_format($lon, 6) ?></div>
      </div>

      <a class="btn btn-primary" href="<?= htmlspecialchars($walkUrl, ENT_QUOTES, 'UTF-8') ?>">
        Walk to My Car (Google Maps)
      </a>
      <a class="btn btn-secondary" href="<?= htmlspecialchars($pinUrl, ENT_QUOTES, 'UTF-8') ?>">
        Open Pin / Save in Google Maps
      </a>
      <div class="row">
        <a class="btn btn-secondary" href="<?= htmlspecialchars($appleUrl, ENT_QUOTES, 'UTF-8') ?>">Apple Maps</a>
        <a class="btn btn-secondary" href="<?= htmlspecialchars($waUrl, ENT_QUOTES, 'UTF-8') ?>">WhatsApp</a>
      </div>
      <div class="hint">
        Tip: Tap Share → <strong>Add to Home Screen</strong> on your phone for 1-tap access anytime.<br/>
        Use <code>park.php?go=1</code> for instant Google Maps redirect.
      </div>
      <script>
        (function() {
          var ms = <?= $timeMs ?>;
          if (!ms) return;
          var d = new Date(ms);
          var diffMin = Math.max(0, Math.round((Date.now() - ms) / 60000));
          var ago = diffMin < 60 ? (diffMin + " min ago") : (Math.floor(diffMin / 60) + "h " + (diffMin % 60) + "m ago");
          document.getElementById("parkedWhen").textContent = "Parked " + ago + " • " + d.toLocaleTimeString([], {hour: "2-digit", minute: "2-digit"});
        })();
      </script>
    <?php else: ?>
      <h1>No Car Pinned Yet</h1>
      <div class="sub"><?= $dbErr ? 'DB Error: ' . htmlspecialchars($dbErr, ENT_QUOTES, 'UTF-8') : 'Tap Parking Pin on your CarDash tablet when you park, and it will appear here automatically.' ?></div>
      <a class="btn btn-secondary" href="./">Open CarDash Ultra</a>
    <?php endif; ?>
  </div>
</body>
</html>
