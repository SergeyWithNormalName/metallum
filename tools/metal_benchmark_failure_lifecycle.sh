#!/bin/bash

# Shared failure-report and cleanup paths used by the benchmark runner and its
# noninteractive shell integration harness.

metallum_prepare_failure_paths() {
    if [ -z "${SUMMARY_JSON:-}" ]; then
        local output_dir=${METALLUM_L2_FAILURE_REPORT_DIR:-${OUTPUT_DIR:-${RUN_DIR:-.}/logs/metallum-benchmarks}}
        local stem
        mkdir -p "$output_dir" || return 1
        stem="preflight-$(date -u +%Y%m%dT%H%M%SZ)-$$"
        SUMMARY_JSON="$output_dir/$stem.summary.json"
        RAW_REPORT="$output_dir/$stem.raw.jsonl"
        MINECRAFT_LOG="$output_dir/$stem.minecraft.log"
        CONSOLE_LOG="$output_dir/$stem.console.log"
        TRANSCRIPT_LOG="$output_dir/$stem.transcript.log"
    fi
    STDERR_LOG=${STDERR_LOG:-"${SUMMARY_JSON%.summary.json}.stderr.log"}
}

metallum_write_failure_report() {
    local exit_status=$1
    local stage=$2
    [ "$exit_status" -ne 0 ] || return 0
    metallum_prepare_failure_paths || {
        echo "ERROR: could not allocate failure-report paths" >&2
        return 1
    }
    if [ -n "${FAILURE_REASON:-}" ]; then
        printf 'ERROR: %s\n' "$FAILURE_REASON" >> "$STDERR_LOG" || return 1
    elif [ ! -e "$STDERR_LOG" ]; then
        printf 'runner exited with status %s; command=%s\n' \
            "$exit_status" "${BASH_COMMAND:-unknown}" > "$STDERR_LOG" || return 1
    fi
    python3 "$ANALYZER" failure-report "$SUMMARY_JSON" \
        --stage "$stage" \
        --exit-status "$exit_status" \
        --raw-report "$RAW_REPORT" \
        --minecraft-log "$MINECRAFT_LOG" \
        --console-log "$CONSOLE_LOG" \
        --transcript-log "$TRANSCRIPT_LOG" \
        --stderr-log "$STDERR_LOG" \
        --reason "${FAILURE_REASON:-runner exited with status $exit_status}"
}

metallum_early_cleanup() {
    local original_status=$1
    local cleanup_status=0
    trap - EXIT HUP INT TERM
    set +e
    if [ "${TEMPORARY_SETTINGS:-0}" -eq 1 ] && declare -F restore_fi_runtime_settings >/dev/null; then
        restore_fi_runtime_settings || cleanup_status=2
    fi
    if [ -n "${OPTIONS_FILE_BACKUP:-}" ]; then
        rm -f "$OPTIONS_FILE_BACKUP" || cleanup_status=2
    fi
    if [ "$original_status" -eq 0 ] && [ "$cleanup_status" -ne 0 ]; then
        original_status=$cleanup_status
    fi
    if declare -F finish_transcript >/dev/null; then
        finish_transcript || {
            [ "$original_status" -ne 0 ] || original_status=2
        }
    fi
    if [ "$original_status" -ne 0 ]; then
        metallum_write_failure_report "$original_status" early \
            || echo "ERROR: failed to persist benchmark failure summary" >&2
    fi
    exit "$original_status"
}

metallum_transcript_only_cleanup() {
    local original_status=$1
    trap - EXIT HUP INT TERM
    set +e
    if declare -F finish_transcript >/dev/null; then
        finish_transcript || {
            [ "$original_status" -ne 0 ] || original_status=2
        }
    fi
    if [ "$original_status" -ne 0 ]; then
        local stage=early
        if [ -n "${MINECRAFT_LOG:-}" ] && [ -f "$MINECRAFT_LOG" ] \
            && grep -Fq "METALLUM_BENCHMARK EVENT=FAIL" "$MINECRAFT_LOG"; then
            stage=measurement
        fi
        metallum_write_failure_report "$original_status" "$stage" \
            || echo "ERROR: failed to persist benchmark failure summary" >&2
    fi
    exit "$original_status"
}

metallum_process_isolation_error() {
    local pattern=$1
    local output_file error_file status output error
    output_file=$(mktemp) || {
        PROCESS_ISOLATION_ERROR="could not allocate process-query output file"
        return 1
    }
    error_file=$(mktemp) || {
        rm -f "$output_file"
        PROCESS_ISOLATION_ERROR="could not allocate process-query error file"
        return 1
    }
    if pgrep -fl "$pattern" > "$output_file" 2> "$error_file"; then
        status=0
    else
        status=$?
    fi
    output=$(cat "$output_file")
    error=$(cat "$error_file")
    rm -f "$output_file" "$error_file"

    # macOS pgrep(1) documents status 1 as no match, 2 as invalid options,
    # and 3 as an internal error. Accept no-match only when both streams are
    # empty; ambiguous output or any operational error fails closed.
    if [ "$status" -eq 1 ] && [ -z "$output" ] && [ -z "$error" ]; then
        PROCESS_ISOLATION_ERROR=""
        return 0
    fi
    if [ "$status" -eq 0 ] && [ -n "$output" ] && [ -z "$error" ]; then
        PROCESS_ISOLATION_ERROR="another Minecraft/runClient process is active: $output"
        return 1
    fi
    PROCESS_ISOLATION_ERROR="could not prove Minecraft process isolation (pgrep status=$status, stdout=${output:-<empty>}, stderr=${error:-<empty>})"
    return 1
}
