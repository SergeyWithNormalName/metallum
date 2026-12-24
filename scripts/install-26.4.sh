#!/usr/bin/env bash
set -euo pipefail

jar="$1"
jar_name="${jar##*/}"
if [[ "$(unzip -p "$jar" fabric.mod.json | python3 -c 'import json,sys; print(json.load(sys.stdin)["depends"]["minecraft"])')" != "=26.4" ]]; then
  echo "Expected a Minecraft 26.4 release JAR" >&2
  exit 2
fi
case "$jar_name" in
  macluma-mc26.4-*.jar) ;;
  *)
    printf 'Expected a Minecraft 26.4 MacLuma JAR, got %s\n' "$jar_name" >&2
    exit 2
    ;;
esac

profile_dir="$HOME/Library/Application Support/ElyPrismLauncher/instances/26.4 Metal/minecraft"
mods_dir="$profile_dir/mods"
if [[ ! -d "$mods_dir" ]]; then
  printf 'ElyPrismLauncher profile «26.4 Metal» was not found at %s\n' "$profile_dir"
  shasum -a 256 "$jar"
  exit 0
fi

destination="$mods_dir/$jar_name"
installed_jars=("$mods_dir"/macluma-mc26.4-*.jar)
if [[ ${#installed_jars[@]} -eq 1 ]] && cmp -s "$jar" "$destination"; then
  printf '«26.4 Metal» already has this MacLuma build.\n'
  shasum -a 256 "$jar" "$destination"
  exit 0
fi

backup_root="$profile_dir/.metallum-backups"
mkdir -p "$backup_root"
backup_dir="$(mktemp -d "$backup_root/build-$(date '+%Y%m%dT%H%M%S')-XXXXXX")"
staged_jar="$backup_dir/.pending"
cp -p "$jar" "$staged_jar"
cmp "$jar" "$staged_jar"
for installed_jar in "${installed_jars[@]}"; do
  [[ -f "$installed_jar" ]] || continue
  cp -p "$installed_jar" "$backup_dir/"
done

mv -f "$staged_jar" "$destination"
for installed_jar in "${installed_jars[@]}"; do
  [[ -f "$installed_jar" && "$installed_jar" != "$destination" ]] || continue
  mv -f "$installed_jar" "$backup_dir/"
done

cmp "$jar" "$destination"
printf 'Installed MacLuma in «26.4 Metal». Backups are in %s\n' "$backup_dir"
shasum -a 256 "$jar" "$destination"
