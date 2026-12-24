#!/usr/bin/env bash
set -euo pipefail

jar="${1:?Expected a Minecraft 26.2 MacLuma JAR}"
jar_name="${jar##*/}"
profile_dir="$HOME/Library/Application Support/ElyPrismLauncher/instances/26.2 Metal/.minecraft"
mods_dir="$profile_dir/mods"
[[ -d "$mods_dir" ]] || exit 0

expected_name="$(unzip -p "$jar" fabric.mod.json | python3 -c '
import json, sys
mod = json.load(sys.stdin)
if mod["id"] != "metallum" or mod["depends"]["minecraft"] != "=26.2":
    sys.exit("Expected a Minecraft 26.2 MacLuma JAR")
print("macluma-mc26.2-" + mod["version"] + ".jar")
')"
if [[ "$jar_name" != "$expected_name" ]]; then
  printf 'Expected %s, got %s\n' "$expected_name" "$jar_name" >&2
  exit 2
fi

destination="$mods_dir/$jar_name"
shopt -s nullglob
installed=("$mods_dir"/macluma-mc26.2-*.jar)
for legacy in "$mods_dir/HDRMetal.jar" "$mods_dir/HRDMetal.jar"; do
  if [[ -f "$legacy" ]]; then installed+=("$legacy"); fi
done
if [[ ${#installed[@]} -eq 1 ]] && cmp -s "$jar" "$destination"; then
  shasum -a 256 "$destination"
  exit 0
fi

backup_root="$profile_dir/.metallum-backups"
mkdir -p "$backup_root"
backup_dir="$(mktemp -d "$backup_root/build-$(date '+%Y%m%dT%H%M%S')-XXXXXX")"
# Staging in mods keeps the final rename atomic even on a separate volume.
pending="$(mktemp "$mods_dir/.macluma-XXXXXX")"
updating=0
finish_install() {
  local status=$?
  trap - EXIT
  if (( status != 0 && updating )); then
    printf 'Restoring the 26.2 Metal profile from %s\n' "$backup_dir" >&2
    if [[ ! -e "$backup_dir/$jar_name" && ! -L "$backup_dir/$jar_name" ]]; then
      rm -f "$destination" || true
    fi
    for saved in "$backup_dir"/*.jar; do
      mv -f "$saved" "$mods_dir/" || printf 'Restore failed for %s\n' "$saved" >&2
    done
  fi
  rm -f "$pending"
  exit "$status"
}
trap finish_install EXIT

cp -p "$jar" "$pending"
cmp "$jar" "$pending"
# macOS Bash 3.2 treats an empty array as unset under nounset.
for old in ${installed[@]+"${installed[@]}"}; do
  [[ -f "$old" ]] || { printf 'Expected a regular JAR at %s\n' "$old" >&2; exit 1; }
  cp -pP "$old" "$backup_dir/"
  if [[ ! -L "$old" ]]; then cmp "$old" "$backup_dir/${old##*/}"; fi
done

updating=1
mv -f "$pending" "$destination"
cmp "$jar" "$destination"
for old in ${installed[@]+"${installed[@]}"}; do
  if [[ "$old" != "$destination" ]]; then rm -f "$old"; fi
done
shasum -a 256 "$destination"
printf 'Installed MacLuma in «26.2 Metal». Backups are in %s\n' "$backup_dir"
