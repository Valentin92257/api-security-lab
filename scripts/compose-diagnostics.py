"""Summarize Compose failures for CI without publishing raw logs or configuration."""

import json
import re
import subprocess
import sys
from collections import Counter
from pathlib import Path


SERVICES = ("db", "lab-control", "lab-detector", "lab-gateway", "lab-ui", "shop-protected", "shop-vulnerable")
STATES = {"created", "restarting", "running", "removing", "paused", "exited", "dead"}
HEALTH_STATES = {"starting", "healthy", "unhealthy"}
ERROR_LEVELS = {"WARN", "WARNING", "ERROR", "FATAL", "PANIC"}
ERROR_CATEGORIES = (
    ("database authentication", r"password authentication failed"),
    ("database migration", r"flyway.*(?:failed|error)|migration .* failed|flywayexception"),
    ("dependency unhealthy", r"dependency failed to start|container .* (?:is )?unhealthy"),
    ("port unavailable", r"address already in use|port is already allocated|ports are not available"),
    ("connection refused", r"connection refused|failed to connect|could not connect"),
    ("timeout", r"timed? out|timeout|context deadline exceeded"),
    ("configuration missing or invalid", r"required variable|invalid interpolation|could not resolve placeholder|replace-with-"),
    ("container engine unavailable", r"docker daemon|docker compose v2"),
    ("image unavailable", r"pull access denied|manifest unknown|no matching manifest|failed to pull"),
    ("application startup", r"application run failed|startup failed|failed to start"),
)


def compose(*args):
    try:
        result = subprocess.run(
            ["docker", "compose", *args], capture_output=True, text=True, errors="replace", timeout=10
        )
    except (OSError, subprocess.TimeoutExpired):
        return None
    return result.stdout if result.returncode == 0 else None


def print_container_states():
    print("Container states:")
    rows = compose("ps", "--all", "--format", "{{.Service}}|{{.State}}|{{.Health}}|{{.ExitCode}}")
    if rows is None:
        print("  Compose could not list containers.")
        return

    found = False
    for row in rows.splitlines():
        fields = row.split("|")
        if len(fields) != 4:
            continue
        service, state, health, exit_code = fields
        if service not in SERVICES:
            continue
        found = True
        state = state if state in STATES else "unknown"
        health = health if health in HEALTH_STATES else "unavailable"
        exit_code = exit_code if re.fullmatch(r"[0-9]{1,3}", exit_code) else "unavailable"
        print(f"  {service}: state={state}, health={health}, exit={exit_code}")
    if not found:
        print("  No lab containers found.")


def summarize_logs(source, output):
    print(f"{source}:")
    if not output:
        print("  No logs available.")
        return

    events = Counter()
    for line in output.splitlines():
        try:
            event = json.loads(line)
        except ValueError:
            event = None
        message = event.get("message", "") if isinstance(event, dict) else line
        if isinstance(message, str):
            categories = [name for name, pattern in ERROR_CATEGORIES if re.search(pattern, message, re.I)]
            events.update(categories)
            if categories:
                continue
        if isinstance(event, dict) and isinstance(event.get("level"), str) and event["level"] in ERROR_LEVELS:
            events["unclassified warning or error"] += 1
        elif not isinstance(event, dict) and re.search(r"\b(?:ERROR|FATAL|PANIC)\s*:", line):
            events["unclassified warning or error"] += 1

    if not events:
        print("  No recognized warnings or errors in available logs.")
    for name, count in events.items():
        print(f"  {name}: {count}")


def main(start_log):
    try:
        startup = start_log.read_text(encoding="utf-8", errors="replace")
    except OSError:
        startup = None
    summarize_logs("Compose startup", startup)
    print_container_states()
    for service in SERVICES:
        summarize_logs(service, compose("logs", "--tail=200", "--no-color", "--no-log-prefix", service))


if __name__ == "__main__":
    main(Path(sys.argv[1]))
