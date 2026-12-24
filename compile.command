#!/usr/bin/env bash
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$repo_root"

target=26.4
install=1
patches_only=0
usage() {
  echo "Usage: ./compile.command [--minecraft 26.4|26.3|26.2] [--no-install] [Gradle arguments]"
  echo "       ./compile.command --check-ports"
}
while (( $# )); do
  case "$1" in
    --minecraft)
      case "${2:-}" in
        26.2|26.3|26.4) target="$2" ;;
        *) usage >&2; exit 2 ;;
      esac
      shift 2 ;;
    --no-install) install=0; shift ;;
    --check-ports) patches_only=1; shift ;;
    --help|-h) usage; exit 0 ;;
    *) break ;;
  esac
done
for arg in "$@"; do
  case "$arg" in
    --minecraft|--no-install|--check-ports) usage >&2; exit 2 ;;
  esac
done
if (( patches_only )) && [[ "$target" != 26.4 || $# != 0 ]]; then
  usage >&2
  exit 2
fi

port_project=""
port_runtime_fixture=""
root_update_started=0
finish_build() {
  local status=$?
  trap - EXIT
  if [[ -n "$port_project" ]]; then
    if [[ -d "$port_runtime_fixture" ]]; then
      find "$port_runtime_fixture" -type d -exec chmod u+w {} +
    fi
    rm -rf "$port_project"
  fi
  if (( status != 0 && root_update_started )); then
    for jar in HDRMetal.jar HRDMetal.jar; do
      if [[ -f "$backup_dir/$jar" ]]; then
        cp -p "$backup_dir/$jar" "$repo_root/$jar" || true
      else
        rm -f "$repo_root/$jar"
      fi
    done
  fi
  exit "$status"
}
trap finish_build EXIT

if [[ -z "${JAVA_HOME:-}" ]] && [[ -x "/usr/libexec/java_home" ]]; then
  JAVA_HOME="$(/usr/libexec/java_home -v 25 2>/dev/null || true)"
  if [[ -n "$JAVA_HOME" ]]; then export JAVA_HOME; fi
fi
if [[ -n "${JAVA_HOME:-}" ]]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi

mod_version="$(sed -n 's/^mod_version=//p' gradle.properties)"
if [[ -z "$mod_version" ]]; then
  echo "Missing mod_version in gradle.properties" >&2
  exit 1
fi

build_jar() {
  local project_dir="$1"
  local game_version="$2"
  shift 2
  printf 'Building MacLuma for Minecraft %s\n' "$game_version"
  "$project_dir/gradlew" --project-dir "$project_dir" --no-daemon --max-workers=2 \
    --console=plain --no-build-cache "$@" -PmetallumSkipRootJar \
    buildMacNative linkMacBuiltinMetallib compileJava jar

  local jar="$project_dir/build/libs/macluma-mc${game_version}-${mod_version}.jar"
  if [[ ! -f "$jar" ]]; then
    echo "Build did not produce $jar" >&2
    exit 1
  fi
}

if [[ "$target" != 26.2 ]]; then
  # Each RenderPearl target applies its API changes to the current source in isolation.
  mkdir -p "$repo_root/build"
  port_project="$(mktemp -d "$repo_root/build/minecraft-$target.XXXXXX")"
  for gradle_argument in "$@"; do
    case "${gradle_argument##*:}" in
      build|check|giG4TransportContractTest|giQualityRunnerContractTest|giVisualProbeRunnerContractTest)
        # Keep the staged source overlay separate from the shared, historical Git objects.
        source_revision="$(git rev-parse HEAD)"
        git clone --shared --no-checkout --quiet "$repo_root" "$port_project"
        git -C "$port_project" update-ref --no-deref HEAD "$source_revision"
        git -C "$port_project" read-tree HEAD
        break
        ;;
    esac
  done
  cp -R build.gradle settings.gradle gradle.properties gradlew gradlew.bat .gitignore LICENSE NOTICE THANKS.md \
    src tools config benchmark gradle scripts "$port_project/"
  # Stage the GI contract inputs without copying local archives or experiment captures.
  mkdir -p "$port_project/docs"
  cp docs/GI_G4.md docs/GI_G5.md docs/GI_G6.md docs/GI_VISUAL_PROBE.md "$port_project/docs/"
  for gradle_argument in "$@"; do
    case "${gradle_argument##*:}" in
      build|check|giQualityRunnerContractTest|giVisualProbeRunnerContractTest)
        # The preflights edit and restore settings. Give them only private copies
        # of the benchmark inputs, including the single hash-verified world.
        port_run="$port_project/run"
        port_runtime_fixture="$port_run/benchmark-fixtures/hdrtest-static-v1"
        mkdir -p "$port_run/config" "$port_run/data" "$port_run/resourcepacks" \
          "$port_run/saves" "$port_runtime_fixture"
        cp run/options.txt "$port_run/options.txt"
        cp run/config/{metallum-hdr.properties,metallum-renderer.properties,metallum-metalfx.properties,metallum-metalfx-temporal.properties,sodium-options.json,sodium-mixins.properties} \
          "$port_run/config/"
        cp run/data/fabric_default_resource_packs.json "$port_run/data/"
        cp -Rp run/benchmark-fixtures/hdrtest-static-v1/world "$port_runtime_fixture/"
        break
        ;;
    esac
  done
  GIT_CEILING_DIRECTORIES="$repo_root/build" git -C "$port_project" apply --no-index \
    "$repo_root/gradle/minecraft-26.3.patch"
  if [[ "$target" == 26.4 ]]; then
    GIT_CEILING_DIRECTORIES="$repo_root/build" git -C "$port_project" apply --no-index \
      "$repo_root/gradle/minecraft-26.4.patch"
  fi
  if (( patches_only )); then
    echo "26.3 and 26.4 patches applied in sequence. No compilation or installation."
    exit 0
  fi
  build_jar "$port_project" "$target" "$@"
fi

if [[ "$target" == 26.2 ]]; then
  build_jar "$repo_root" 26.2 "$@"
  primary_jar="build/libs/macluma-mc26.2-${mod_version}.jar"

  if (( ! install )); then
    shasum -a 256 "$primary_jar"
    exit 0
  fi
  backup_dir="$repo_root/run/build-backups/prebuild-$(date '+%Y%m%dT%H%M%S')-$$"
  mkdir -p "$backup_dir"
  for jar in HDRMetal.jar HRDMetal.jar; do
    if [[ -f "$jar" ]]; then
      cp -p "$jar" "$backup_dir/$jar"
    fi
  done
  root_update_started=1
  if ! cmp -s "$primary_jar" HDRMetal.jar; then
    cp -p "$primary_jar" HDRMetal.jar
  fi
  if ! cmp -s "$primary_jar" HDRMetal.jar; then
    echo "Root HDRMetal.jar is not byte-identical to $primary_jar" >&2
    exit 1
  fi
  # The historical misspelling was archived above.
  rm -f HRDMetal.jar

  shasum -a 256 "$primary_jar" HDRMetal.jar
  bash "$repo_root/scripts/install-26.2.sh" "$primary_jar"
fi

if [[ "$target" != 26.2 ]]; then
  port_jar="build/libs/macluma-mc${target}-${mod_version}.jar"
  mkdir -p build/libs
  mv -f "$port_project/$port_jar" "$port_jar"
  if (( install )) && [[ "$target" == 26.4 ]]; then
    bash "$repo_root/scripts/install-26.4.sh" "$port_jar"
  else
    shasum -a 256 "$port_jar"
  fi
fi
