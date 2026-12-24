#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
build_dir="$(mktemp -d "${TMPDIR:-/tmp}/metallum-loading-grid-batch.XXXXXX")"
trap 'rm -rf "$build_dir"' EXIT

javac -d "$build_dir" \
  "$repo_root/src/main/java/com/metallum/client/gui/loading/LoadingGridFillBatch.java" \
  "$repo_root/src/test/java/com/metallum/client/gui/loading/LoadingGridFillBatchCpuTests.java"
java -cp "$build_dir" com.metallum.client.gui.loading.LoadingGridFillBatchCpuTests
