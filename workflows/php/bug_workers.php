<?php

declare(strict_types=1);

// Runs the Bug in Workflow Workers: one RoadRunner process per browser's queue,
// at the version the API asks for. RoadRunner starts this script as a service
// next to the main Worker (see "service" in .rr.yaml) and stops it with the
// main Worker.

use Banking\BackendClient;
use Banking\BugWorkerManager;
use Banking\RoadRunnerLauncher;

require __DIR__ . '/vendor/autoload.php';

$manager = new BugWorkerManager(
    new BackendClient(\getenv('BANKING_BACKEND_URL') ?: ''),
    new RoadRunnerLauncher([\getenv('BANKING_RR_BINARY') ?: 'rr', 'serve', '-c', '.rr.bug.yaml'], __DIR__),
);

// On SIGTERM (a deploy, docker stop) or Ctrl-C, stop every Bug in Workflow
// Worker at the same time; each gives its in-flight Activities a few seconds.
// A second Ctrl-C stops them at once.
$stopping = false;
$onSignal = static function (int $signal) use ($manager, &$stopping): void {
    if ($stopping && $signal === \SIGINT) {
        $manager->killAll();
        exit(130);
    }
    $stopping = true;
    $manager->stop();
};
\pcntl_async_signals(true);
\pcntl_signal(\SIGTERM, $onSignal);
\pcntl_signal(\SIGINT, $onSignal);

$manager->run();
