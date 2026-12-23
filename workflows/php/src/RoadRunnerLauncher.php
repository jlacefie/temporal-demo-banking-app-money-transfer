<?php

declare(strict_types=1);

namespace Banking;

/**
 * Starts each Bug in Workflow Worker as its own RoadRunner process.
 *
 * RoadRunner fixes a process's Task Queues when it starts, so a Worker that
 * can be started, swapped and stopped on its own needs a RoadRunner process of
 * its own. The process runs worker.php with .rr.bug.yaml, and worker.php reads
 * the queue, version and identity from the BANKING_BUG_* variables set here.
 */
final class RoadRunnerLauncher implements BugWorkerLauncher
{
    /**
     * @param list<string> $command the command that starts RoadRunner, such as ['rr', 'serve', '-c', '.rr.bug.yaml']
     * @param array<string, string> $env extra environment variables for each Worker
     */
    public function __construct(
        private readonly array $command,
        private readonly string $workingDir,
        private readonly array $env = [],
    ) {}

    public function start(string $taskQueue, string $version, string $identity): BugWorkerProcess
    {
        // The Worker gets this process's environment, without the variables
        // RoadRunner set for this process: they name this process's RPC socket.
        $env = \array_filter(
            \getenv(),
            static fn(string $name): bool => !\str_starts_with($name, 'RR_'),
            ARRAY_FILTER_USE_KEY,
        );
        $env = [
            ...$env,
            ...$this->env,
            'BANKING_BUG_QUEUE' => $taskQueue,
            'BANKING_BUG_VERSION' => $version,
            'BANKING_BUG_IDENTITY' => $identity,
        ];

        // RoadRunner's log goes to this process's STDERR. Nothing goes to
        // STDOUT, which RoadRunner may be reading.
        $process = \proc_open(
            $this->command,
            [0 => ['file', '/dev/null', 'r'], 1 => \STDERR, 2 => \STDERR],
            $pipes,
            $this->workingDir,
            $env,
        );
        if ($process === false) {
            throw new \RuntimeException('Unable to start ' . \implode(' ', $this->command));
        }
        return new RoadRunnerProcess($process);
    }
}

/** One Bug in Workflow Worker's RoadRunner process. */
final class RoadRunnerProcess implements BugWorkerProcess
{
    private const SIGKILL = 9;
    private const SIGTERM = 15;

    private bool $running = true;

    /** @param resource $process */
    public function __construct(private $process) {}

    public function isRunning(): bool
    {
        if ($this->running && !\proc_get_status($this->process)['running']) {
            $this->running = false;
            \proc_close($this->process);
        }
        return $this->running;
    }

    public function requestStop(): void
    {
        // RoadRunner stops its Temporal Worker gracefully on SIGTERM.
        if ($this->isRunning()) {
            \proc_terminate($this->process, self::SIGTERM);
        }
    }

    public function wait(float $seconds): void
    {
        $deadline = \microtime(true) + $seconds;
        while ($this->isRunning() && \microtime(true) < $deadline) {
            \usleep(20_000);
        }
        $this->kill();
    }

    public function kill(): void
    {
        if ($this->isRunning()) {
            \proc_terminate($this->process, self::SIGKILL);
            while ($this->isRunning()) {
                \usleep(10_000);
            }
        }
    }
}
