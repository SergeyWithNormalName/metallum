#!/usr/bin/env python3
"""Seal separate G7 quality-cost evidence; never weaken or counterfeit GI_OFF receipts."""
from __future__ import annotations

import argparse
import copy
import hashlib
import json
import math
import re
import statistics
import sys
import tempfile
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import metal_benchmark_fixture as fixture
import metal_benchmark_report as report

CAP = 32 * 1024 * 1024
PEAK_CAP = 48 * 1024 * 1024
ROUTES = {
    'gi-quality-overworld-v1': 'gi-g0-overworld-v1',
    'gi-quality-cave-v1': 'gi-scene-stone-cave-v1',
    'gi-quality-nether-v1': 'gi-g0-nether-v1',
}
PROFILES = {'on': 'native-hdr-fancy-gi-live-v1', 'off': 'native-hdr-fancy-v1'}
PROFILE_SHA = {'on': '8bf845b207048cc442620b2ef0e8bc05e6ca6721bc27018ab6121eba8ebd1817',
               'off': '92f083512f14472312e0f0dbc13a7a033c26af907ccc6318fa2216758a9c0d7e'}
TARGET_PROFILES = {'on': 'balanced-1920-hdr-12ch-gi-live-v2', 'off': 'balanced-1920-hdr-12ch-v2'}
TARGET_PROFILE_SHA = {'off': 'df7bc0e553dacb955893e6a26ea589920dc3f7659241b432a6ed7eb45f6b5ecb',
                      'on': '3c1ad892f57c2b644dd0dc200a21cf1379fbbf846bc14e2077612ffcd734667c'}
PREPARATION_SHA = 'd6f4f15a03cd67217b3c3633b9444785765408420ae2e6e45d40aa57a8964372'
SHA = re.compile(r'[0-9a-f]{64}')


class QualityError(ValueError):
    pass


def require(condition: bool, message: str) -> None:
    if not condition:
        raise QualityError(message)


def validate_tier_profile(tier: str, warmup: int, frames: int, detail: bool) -> None:
    """Keep longer-warmup detail captures diagnostic; only the fixed basic profile is Tier C."""
    if tier == 'C':
        require(warmup == 1800 and frames == 3000 and not detail,
                'Tier C requires exactly 1800+3000/basic timing')
        return
    require(tier == 'B', 'unknown G7 quality tier')
    valid_screening = (warmup == 600 and frames in (600, 900)) or (
            warmup == 1800 and frames in (600, 900, 3000)
    )
    require(detail and valid_screening,
            'Tier B requires detail timing: 600+600/900 or 1800+600/900/3000')


def digest(path: Path) -> str:
    require(path.is_file(), f'missing evidence file: {path}')
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read_json(path: Path) -> dict[str, Any]:
    def pairs(items):
        result = {}
        for key, value in items:
            require(key not in result, f'duplicate JSON key: {key}')
            result[key] = value
        return result
    value = json.loads(path.read_text(), object_pairs_hook=pairs)
    require(isinstance(value, dict), f'expected JSON object: {path}')
    return value


def canonical(value: Any) -> bytes:
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=False).encode()


def config_digest(paths: list[Path]) -> str:
    require(len(paths) == 5, 'configuration proof requires all five runtime files')
    value = hashlib.sha256(b'metallum-gi-quality-config-v1\0')
    for index, path in enumerate(paths):
        data = path.read_bytes()
        value.update(str(index).encode() + b'\0' + str(len(data)).encode() + b'\0' + data)
    return value.hexdigest()


def route_contract(root: Path, route_id: str, route_hash: str, *, legacy: bool = False):
    if route_id in ROUTES:
        quality_id = route_id
    else:
        require(legacy and route_id in ROUTES.values() and route_id != 'gi-scene-stone-cave-v1',
                'unadmitted quality route; historical grass cave cannot qualify the authored torch cave')
        quality_id = next(key for key, value in ROUTES.items() if value == route_id)
    path = root / 'benchmark/routes' / (route_id + '.json')
    value = read_json(path)
    require(value.get('schema_version') == 1 and value.get('id') == route_id,
            'quality route must be the exact named STATIC schema-1 contract')
    require(digest(path) == route_hash, 'quality route digest differs from tracked source')
    base = read_json(root / 'benchmark/routes' / (ROUTES[quality_id] + '.json'))
    normalized = copy.deepcopy(value)
    normalized['id'] = base['id']
    if route_id in ROUTES and quality_id != 'gi-quality-nether-v1':
        require(normalized['readiness']['timeout_frames'] == 6000, 'quality startup timeout differs')
        base['readiness']['timeout_frames'] = 6000
    require(normalized == base, 'quality route changed pose, fixture, clock, weather or readiness')
    if quality_id == 'gi-quality-cave-v1':
        preparation = read_json(root / 'benchmark/gi/fixtures/ordinary-stone-cave-v1.json')
        require(digest(root / 'benchmark/gi/fixtures/ordinary-stone-cave-v1.json') == PREPARATION_SHA
                and preparation['clone_only'] is True
                and {'id': route_id, 'sha256': route_hash} in preparation['applies_to_routes'],
                'authored cave preparation is not bound to its current route')
    value.pop('id')
    # The declared 1200→6000 startup timeout does not alter a measured pose/workload.
    value['readiness'].pop('timeout_frames')
    return quality_id, hashlib.sha256(canonical(value)).hexdigest(), value


def profile_variant(metadata: dict[str, Any]) -> str:
    setting = metadata.get('settings_id')
    require(setting in (*PROFILES.values(), *TARGET_PROFILES.values()), 'unrecognized G7 quality profile')
    return 'balanced-1920' if setting in TARGET_PROFILES.values() else 'native'


def validate_profile_extent(metadata):
    variant = profile_variant(metadata)
    width, height, render, simulation = (1920, 1200, 12, 10) if variant == 'balanced-1920' else (3024, 1964, 16, 12)
    for key, expected in {'display_width': width, 'display_height': height, 'render_width': width,
                          'render_height': height, 'render_distance': render, 'simulation_distance': simulation}.items():
        require(metadata.get(key) == expected, 'quality variant changed exact extent/distance: ' + key)
    return variant


def profile_contract(root: Path, arm: str, metadata: dict[str, Any] | None = None, *, variant: str = 'native'):
    require(arm in PROFILES, 'quality arm must be on or off')
    if metadata is not None: variant = profile_variant(metadata)
    require(variant in ('native', 'balanced-1920'), 'unknown quality profile variant')
    profiles = TARGET_PROFILES if variant == 'balanced-1920' else PROFILES
    hashes = TARGET_PROFILE_SHA if variant == 'balanced-1920' else PROFILE_SHA
    path = root / 'benchmark/settings' / (profiles[arm] + '.json')
    value = read_json(path)
    require(digest(path) == hashes.get(arm), 'tracked exact quality profile changed')
    require(value['id'] == profiles[arm] and value['schema_version'] == 3,
            'quality profile identity/schema changed')
    other_arm = 'off' if arm == 'on' else 'on'
    other_path = root / 'benchmark/settings' / (profiles[other_arm] + '.json')
    require(digest(other_path) == hashes.get(other_arm), 'paired quality profile changed')
    other = read_json(other_path)
    normalized = copy.deepcopy(value)
    normalized.pop('id')
    normalized['renderer_properties'].pop('globalIllumination')
    normalized_other = copy.deepcopy(other)
    normalized_other.pop('id')
    normalized_other['renderer_properties'].pop('globalIllumination')
    require(normalized == normalized_other, 'ON/OFF profiles change quality beyond GI')
    require(value['renderer_properties']['globalIllumination'] == ('dynamic' if arm == 'on' else 'off'),
            'profile GI arm differs')
    if metadata is not None:
        require(metadata.get('settings_id') == value['id'], 'metadata profile ID differs')
        require(metadata.get('settings_spec_sha256') == digest(path), 'profile source digest differs')
        resolved = {key: value[key] for key in (
            'schema_version', 'id', 'options', 'hdr_properties', 'metalfx_properties',
            'sodium_options', 'sodium_mixin_properties', 'fabric_default_resource_packs',
            'runtime', 'renderer_properties')}
        resolved['resource_packs_sha256'] = metadata.get('resource_packs_sha256')
        expected = hashlib.sha256(fixture.SETTINGS_DIGEST_VERSION + canonical(resolved)).hexdigest()
        require(metadata.get('settings_sha256') == expected, 'resolved settings digest differs from full profile')
    return hashlib.sha256(canonical(normalized)).hexdigest()


def events(text: str, name: str):
    token = f'METALLUM_BENCHMARK EVENT={name} '
    rows = []
    for number, line in enumerate(text.splitlines(), 1):
        if token in line:
            payload = line.split(token, 1)[1]
            rows.append((number, dict(re.findall(r'(\w+)=([^\s]+)', payload))))
    return rows


def one_event(text: str, name: str):
    rows = events(text, name)
    require(len(rows) == 1, f'exactly one {name} receipt required, found {len(rows)}')
    return rows[0]


def number(row: dict[str, str], key: str, *, minimum: int | None = None) -> int:
    value = row.get(key)
    require(isinstance(value, str) and re.fullmatch(r'-?[0-9]+', value) is not None,
            f'missing/invalid receipt integer: {key}')
    result = int(value)
    require(minimum is None or result >= minimum, f'{key} below required bound')
    return result


def expect(row: dict[str, str], values: dict[str, str], label: str):
    for key, value in values.items():
        require(row.get(key) == value, f'{label}.{key} must be {value}, found {row.get(key)}')


def validate_cave_preparation(text: str, route: str):
    line, row = one_event(text, 'GI_SCENE_PREPARED')
    expect(row, {'route': route, 'scene_prep': 'ordinary-stone-cave-v1', 'preparation_sha256': PREPARATION_SHA,
                 'bounds': '98,47,-109..108,55,-99', 'cavity': '99,48,-108..107,54,-100',
                 'torch': '100,48,-104', 'pillar': '102,48,-106..102,51,-106',
                 'vein': '99,49,-106..99,51,-103', 'clone_only': 'true',
                 'deterministic': 'true', 'status': 'PASS'}, 'CAVE_PREPARATION')
    require(1 <= number(row, 'changed_blocks') <= 1089, 'cave writes exceed the declared clone volume')
    require(line < one_event(text, 'ROUTE_READY')[0], 'cave preparation follows route readiness')


def validate_logs(text: str, arm: str, route: str, warmup: int, frames: int, *, variant: str = 'native'):
    require(variant in ('native', 'balanced-1920'), 'unknown quality profile variant')
    extent = '1920x1200' if variant == 'balanced-1920' else '3024x1964'
    require(not events(text, 'FAIL'), 'benchmark FAIL receipt present')
    require('Screenshot saved' not in text and not events(text, 'SCREENSHOT_REQUESTED'),
            'quality-cost runs forbid screenshots')
    armed_n, armed = one_event(text, 'ARMED')
    expect(armed, {'target': extent, 'warmup': str(warmup), 'measure': str(frames),
                  'sequence': '[OFF]', 'route': route}, 'ARMED')
    start_n, start = one_event(text, 'SEGMENT_START')
    begin_n, begin = one_event(text, 'MEASURE_START')
    end_n, end = one_event(text, 'MEASURE_END')
    complete_n, complete = one_event(text, 'COMPLETE')
    expect(start, {'index': '1', 'total': '1', 'mode': 'OFF', 'warmup': str(warmup), 'measure': str(frames)}, 'START')
    expect(begin, {'index': '1', 'mode': 'OFF', 'presented_frame': str(warmup)}, 'MEASURE_START')
    expect(end, {'index': '1', 'mode': 'OFF', 'presented_frame': str(warmup + frames)}, 'MEASURE_END')
    expect(complete, {'segments': '1', 'measured_frames': str(frames), 'framebuffer': extent}, 'COMPLETE')
    require(armed_n < start_n < begin_n < end_n < complete_n, 'benchmark phase receipts out of order')
    _, admission = one_event(text, 'ADVANCED_ADMISSION')
    expect(admission, {'expected': 'advanced', 'defaults_used': 'false', 'requested': 'advanced',
                       'resolved': 'advanced', 'l3': 'true', 'l5': 'true', 'l6': 'true', 'status': 'PASS'}, 'ADVANCED')
    _, ready = one_event(text, 'ROUTE_READY')
    expect(ready, {'route': route}, 'ROUTE_READY')
    checks = events(text, 'ROUTE_CHECK')
    for phase, before, after in (('MEASURE_START', start_n, begin_n), ('MEASURE_END', end_n, complete_n)):
        matching = [(n, row) for n, row in checks if row.get('event') == phase]
        require(len(matching) == 1, f'one {phase} route boundary proof required')
        n, row = matching[0]
        expect(row, {'route': route, 'status': 'ready'}, 'ROUTE_CHECK')
        require(before < n < after, 'route boundary receipt out of order')
    if arm == 'off':
        require(not events(text, 'GI_G6_ADMISSION') and not events(text, 'GI_G6_FINAL')
                and not events(text, 'GI_G7_STABLE'), 'OFF has live GI receipts')
        return {'combined_accounted_bytes': 0}
    admitted_n, admitted = one_event(text, 'GI_G6_ADMISSION')
    final_n, final = one_event(text, 'GI_G6_FINAL')
    stable_n, stable = one_event(text, 'GI_G7_STABLE')
    require(start_n < admitted_n < begin_n and end_n < stable_n < final_n < complete_n,
            'G6/G7 warmup/stable/final receipt ordering differs')
    expect(admitted, {'requested': 'g6_live', 'resolved': 'g6_live', 'contract': '6', 'state': 'READY',
                      'cap_bytes': str(CAP), 'peak_cap_bytes': str(PEAK_CAP),
                      'dynamic': 'true', 'vertex_only': 'true',
                      'fragment_texture3d': '0', 'stale': '0', 'rejected': '0', 'status': 'PASS'}, 'G6_ADMISSION')
    require(1 <= number(admitted, 'ready_mask') <= 7, 'admission has no ready coverage')
    number(admitted, 'field_bindings', minimum=1)
    admitted_device = number(admitted, 'device_generation', minimum=1)
    number(admitted, 'transport_dispatches', minimum=1)
    expect(final, {'state': 'READY', 'admission_emitted': 'true', 'ready_mask': '7', 'build_in_flight': 'false',
                   'stale': '0', 'rejected': '0', 'latest_bind_status': '1', 'latest_carrier_safe': 'true',
                   'latest_frame_compatible': 'true', 'latest_ready_mask': '7',
                   'latest_exact_mask_nonzero': 'true', 'cap_bytes': str(CAP), 'queue_pending': '0',
                   'queue_in_flight': '0', 'queue_algebra': 'true', 'accounted_delta': '0',
                   'readback_bytes': '0', 'status': 'PASS', 'contract': '6'}, 'G6_FINAL')
    for key in ('device_generation', 'admission_device_generation', 'latest_terrain_device_generation'):
        require(number(final, key, minimum=1) == admitted_device, 'G6 device identities diverge')
    require(number(final, 'latest_terrain_submit') >= number(admitted, 'presented_frame'),
            'terminal terrain receipt predates admission')
    for main, terrain in (('field_generation', 'latest_field_generation'), ('source_tick', 'latest_source_tick')):
        require(number(final, main, minimum=1 if main == 'field_generation' else 0)
                == number(final, terrain), 'terminal terrain/field identity differs')
    allocated = number(final, 'combined_accounted_bytes', minimum=1)
    require(allocated == number(admitted, 'combined_accounted_bytes', minimum=1) <= CAP,
            'GI resident memory exceeds 32 MiB or changed after admission')
    require(allocated + number(admitted, 'retirement_reserve_bytes', minimum=1) <= PEAK_CAP,
            'GI native overlap exceeds 48 MiB')
    require(number(final, 'measurement_start_bytes') == allocated, 'GI allocation changed in measurement')
    require(number(final, 'queue_queued') == number(final, 'queue_completed') + number(final, 'queue_discarded'),
            'terminal scheduler algebra is not exact')
    for kind, limits in (('block', (8, 16)), ('static', (8, 16)), ('scroll', (16, 32)), ('reset', (32, 64))):
        samples = number(final, kind + '_samples', minimum=0)
        p95, p99 = number(final, kind + '_p95_submits'), number(final, kind + '_p99_submits')
        if samples == 0:
            require((p95, p99, final.get(kind + '_sla')) == (-1, -1, 'false'), 'unused SLA class is not unset')
        else:
            require(0 <= p95 <= p99 and p95 <= limits[0] and p99 <= limits[1]
                    and final.get(kind + '_sla') == 'true', f'{kind} SLA failed')
    expect(stable, {'route': route, 'zero_delta': '0', 'status': 'PASS', 'contract': '7'}, 'G7_STABLE')
    require(number(stable, 'zero_before', minimum=0) == number(stable, 'zero_now', minimum=0),
            'stable measurement used a GI zero/fallback binding')
    require(number(stable, 'field_delta', minimum=1)
            == number(stable, 'field_now') - number(stable, 'field_before'), 'stable field bind delta invalid')
    return {'combined_accounted_bytes': allocated, 'final': final, 'stable': stable}


def validate_window(window: Any, arm: str, root: Path):
    meta = window.metadata
    variant = validate_profile_extent(meta)
    require(meta.get('thermal_state') in ('nominal', 'fair'), 'unknown/serious/critical measured thermal state')
    mode = 'g6_live' if arm == 'on' else 'off'
    expected = {'monitor': 'Built-in Retina Display', 'device_name': 'Apple M1 Pro', 'executor': 'METAL3',
                'display_width': 3024, 'display_height': 1964, 'render_width': 3024, 'render_height': 1964,
                'refresh_hz': 120, 'display_sync_enabled': False, 'scaler_active': False,
                'hdr_output_mode': 'ENHANCED', 'source_encoding': 'LINEAR', 'diagnostic_pattern': False,
                'persistent_metalfx_mode': 'off', 'global_illumination_mode': mode, 'max_fps': 260,
                'configured_gui_scale': 0, 'sodium_chunk_builder_threads': 4,
                'render_distance': 16, 'simulation_distance': 12, 'graphics_preset': 'fancy',
                'entity_distance_scaling': 1.0, 'particles': 0, 'mipmap_levels': 4,
                'ablation_mode': 'FULL_ADVANCED', 'benchmark_simulation_frozen': True,
                'benchmark_player_name': 'MetallumBench',
                'benchmark_player_uuid': 'b07a402a-d8ea-354f-9398-aaf208a798b9', 'native_pipeline_failure_count': 0}
    if variant == 'balanced-1920':
        expected.update(display_width=1920, display_height=1200, render_width=1920, render_height=1200,
                        render_distance=12, simulation_distance=10, graphics_preset='custom')
    for key, value in expected.items():
        require(meta.get(key) == value, f'metadata.{key} differs: {meta.get(key)} != {value}')
    require(meta.get('thermal_state') in ('nominal', 'fair'), 'unknown/serious/critical measured thermal state')
    require(isinstance(meta.get('current_edr_headroom'), (int, float))
            and not isinstance(meta.get('current_edr_headroom'), bool)
            and math.isfinite(meta['current_edr_headroom']) and meta['current_edr_headroom'] > 1,
            'HDR headroom unavailable')
    for key, value in (('hdr_strength', 1.0), ('bloom_strength', 0.18), ('hdr_bloom_strength', 0.18)):
        require(isinstance(meta.get(key), (int, float)) and abs(meta[key] - value) < 1e-6,
                f'HDR {key} differs')
    for key in ('source_sha256', 'artifact_sha256', 'resource_packs_sha256', 'sodium_settings_sha256'):
        require(isinstance(meta.get(key), str) and SHA.fullmatch(meta[key]) is not None, f'unknown {key}')
    profile_contract(root, arm, meta)
    generation = window.renderer_generation
    require(isinstance(generation, dict), 'renderer generation proof missing')
    for key, value in {'resolved_render_contract': 'metallum', 'resolved_lighting_model': 'advanced',
                       'lighting_preset': 'balanced', 'resolved_output_mode': 'hdr',
                       'resolved_upscale_mode': 'native', 'resolved_interpolation_mode': 'off'}.items():
        require(generation.get(key) == value, f'renderer generation {key} differs')
    require(window.schema == 6 and window.low_1 is not None and window.low_01 is not None
            and window.present_interval is not None, 'schema-6 complete timing/lows proof missing')
    require(isinstance(window.workload, dict) and isinstance(window.workload.get('private_geometry_heap'), dict),
            'private heap telemetry missing')
    heap = window.workload['private_geometry_heap']
    require(meta.get('static_geometry_heaps_enabled') == heap.get('enabled'), 'heap mode declaration differs')
    gi = window.global_illumination
    require(isinstance(gi, dict) and gi.get('mode') == ('active' if arm == 'on' else 'off'), 'GI window mode differs')
    if arm == 'on':
        require(gi.get('allocated_bytes', 0) > 0 and gi.get('resource_count', 0) > 0, 'ON has no admitted GI allocation')
        require(gi.get('stale_cell_rejects') == 0, 'stale GI cell seen in measurement')
        require(all(value == 0 for key, value in gi['fallback_reasons'].items() if key != 'none'),
                'GI fallback recorded during measurement')
    else:
        require(all(gi.get(key) == 0 for key in report.GI_V2_INTEGER_KEYS if key != 'contract_version'),
                'OFF has GI resources/work/epochs')
    require(window.workload['copy_bytes']['gpu_to_cpu'] == 0, 'production quality run has GPU readback')


def validate_run(root: Path, raw: Path, log: Path, arm: str, tier: str, *, legacy: bool = False, console: Path | None = None):
    windows = report.load_report(raw)
    frames = sum(w.frames for w in windows if w.phase == 'measure')
    warmup = sum(w.frames for w in windows if w.phase == 'warmup')
    measured_detail = all(w.detail for w in windows if w.phase == 'measure')
    validate_tier_profile(tier, warmup, frames, measured_detail)
    measured, _ = report.select_measurement(windows, frames, 0, 'OFF')
    require(all(w.frames == 300 and w.detail == measured_detail for w in measured), 'detail/frame tier differs')
    require(len(measured) == frames // 300, 'incomplete measurement windows')
    for window in measured:
        validate_window(window, arm, root)
    for key in ('allocation_failures_total', 'fallback_invalid_query_total', 'fallback_heap_create_total',
                'fallback_heap_allocate_total', 'device_teardown_with_live_allocations_total'):
        first = windows[0].workload['private_geometry_heap'][key]
        last = windows[-1].workload['private_geometry_heap'][key]
        require(last == first, f'new private heap failure: {key}')
    summary = report.summarize(raw, frames, 0, 'OFF')
    if console is not None:
        require(console.read_text().strip() != '', 'console evidence is empty')
        if tier == 'C':
            # Log-only display/worker/phase verification does not mutate GI metadata or invoke GI_OFF validation.
            report._validate_log_evidence(log, console, summary, {'scaler_mode': 'OFF', 'measure_frames': 3000},
                g7_target_settings_id=summary['metadata']['settings_id']
                if profile_variant(summary['metadata']) == 'balanced-1920' else None)
    meta = summary['metadata']
    quality_route, route_fingerprint, route = route_contract(root, meta['route'], meta['route_sha256'], legacy=legacy)
    require(meta['fixture'] == meta['world'] == route['fixture']['id']
            and meta['fixture_sha256'] == route['fixture']['sha256']
            and meta['benchmark_dimension'] == route['dimension'], 'fixture/dimension declaration differs')
    if legacy:
        require(arm == 'off' and tier == 'C', 'only attested OFF baseline aliases can be imported')
        attestation = report.verify_attestation(raw)
        require(attestation['metadata'] == meta, 'OFF attestation metadata differs')
        census = {'combined_accounted_bytes': 0}
    else:
        census = validate_logs(log.read_text(), arm, meta['route'], warmup, frames, variant=profile_variant(meta))
        if quality_route == 'gi-quality-cave-v1': validate_cave_preparation(log.read_text(), meta['route'])
        else: require(not events(log.read_text(), 'GI_SCENE_PREPARED'), 'unrequested cave preparation')
    return {'summary': summary, 'quality_route': quality_route, 'route_payload_sha256': route_fingerprint,
            'quality_profile_sha256': profile_contract(root, arm, meta), 'census': census}


def seal_receipt(args):
    result = validate_run(args.root, args.raw, args.log, args.arm, args.tier, console=args.console)
    meta = result['summary']['metadata']
    text = args.transcript.read_text()
    rows = [line for line in text.splitlines() if line.startswith('GI_QUALITY_TEARDOWN ')]
    require(len(rows) == 1, 'one byte-restoration/source/artifact teardown receipt required')
    teardown = dict(re.findall(r'(\w+)=([^\s]+)', rows[0]))
    expect(teardown, {'arm': args.arm, 'tier': args.tier, 'source_sha256': meta['source_sha256'],
                      'artifact_sha256': meta['artifact_sha256'], 'fixture_sha256': meta['fixture_sha256'],
                      'process_quiescent': 'true', 'temporary_world_removed': 'true', 'status': 'PASS'}, 'TEARDOWN')
    require(SHA.fullmatch(teardown.get('config_before', '')) is not None
            and teardown['config_before'] == teardown.get('config_after'), 'five-file byte restoration failed')
    require(fixture.source_digest(args.root) == meta['source_sha256'], 'current source changed before receipt seal')
    require(fixture.artifact_digest(args.root, [Path('build/classes/java/main'), Path('build/resources/main'),
                                              Path('build/generated/metallum/natives/macos/libmetallum.dylib')])
            == meta['artifact_sha256'], 'current built artifact changed before receipt seal')
    result.update({'schema_version': 1, 'kind': 'GI_G7_QUALITY_COST', 'arm': args.arm, 'tier': args.tier,
                   'production_performance_evidence': args.tier == 'C',
                   'status': 'VALID_TIER_C_RUN' if args.tier == 'C' else 'DIAGNOSTIC_SCREENING',
                   'teardown': teardown})
    result['files'] = {name: {'path': str(path.resolve()), 'sha256': digest(path)} for name, path in
                       (('raw', args.raw), ('log', args.log), ('transcript', args.transcript), ('console', args.console))}
    args.output.write_text(json.dumps(result, indent=2, sort_keys=True) + '\n')
    print(f'G7 {args.tier} evidence sealed: {args.output}')


def load_receipt(path: Path, root: Path):
    value = read_json(path)
    if value.get('accepted') is True:
        raw = Path(value['raw_report'])
        result = validate_run(root, raw, Path(value['minecraft_log']), 'off', 'C', legacy=True)
        return {**result, 'arm': 'off', 'tier': 'C', 'input': str(path), 'legacy_off_attestation': True}
    require(value.get('schema_version') == 1 and value.get('kind') == 'GI_G7_QUALITY_COST', 'unknown quality receipt')
    for info in value['files'].values():
        require(Path(info['path']).is_absolute() and digest(Path(info['path'])) == info['sha256'], 'sealed evidence changed')
    files = value['files']
    result = validate_run(root, Path(files['raw']['path']), Path(files['log']['path']), value['arm'], value['tier'],
                          console=Path(files['console']['path']))
    for key in ('summary', 'quality_route', 'route_payload_sha256', 'quality_profile_sha256', 'census'):
        require(value.get(key) == result[key], f'receipt {key} differs from recomputed evidence')
    require(value.get('production_performance_evidence') == (value['tier'] == 'C'), 'receipt tier claim differs')
    lines = [line for line in Path(files['transcript']['path']).read_text().splitlines()
             if line.startswith('GI_QUALITY_TEARDOWN ')]
    require(len(lines) == 1 and dict(re.findall(r'(\w+)=([^\s]+)', lines[0])) == value.get('teardown'),
            'receipt teardown proof differs from immutable transcript')
    return {**result, 'arm': value['arm'], 'tier': value['tier'], 'input': str(path)}


def budget(off: list[float], on: list[float], *, upper: bool):
    reference = statistics.mean(off)
    ratio = statistics.mean(on) / reference
    passed = ratio <= 1.20 if upper else ratio >= 0.80
    return {'off_mean': reference, 'on_mean': statistics.mean(on), 'ratio': ratio,
            'off_range': [min(off), max(off)], 'on_range': [min(on), max(on)], 'passed': passed}


def compare(args):
    off = [load_receipt(p, args.root) for p in args.off]
    on = [load_receipt(p, args.root) for p in args.on]
    require(len(off) >= 2 and len(on) >= 2, 'at least two independent OFF and ON runs required')
    all_runs = off + on
    require(len({run['input'] for run in all_runs}) == len(all_runs), 'duplicate run receipt')
    require(all(run['arm'] == 'off' for run in off) and all(run['arm'] == 'on' for run in on), 'comparison arm differs')
    tier = 'B' if args.screening else 'C'
    require(all(run['tier'] == tier for run in all_runs), 'screening/production evidence cannot be mixed')
    require(len({run['quality_route'] for run in all_runs}) == 1
            and len({run['route_payload_sha256'] for run in all_runs}) == 1
            and len({run['quality_profile_sha256'] for run in all_runs}) == 1,
            'compared routes/poses/quality differ')
    allowed = {'global_illumination_mode', 'settings_id', 'settings_spec_sha256', 'settings_sha256',
               'route', 'route_sha256'}
    if args.allow_source_change:
        allowed |= {'source_sha256', 'artifact_sha256'}
    for key in report.COMPARISON_METADATA_KEYS:
        if key in allowed:
            continue
        values = [run['summary']['metadata'].get(key) for run in all_runs]
        require(all(value == values[0] for value in values), f'comparison metadata.{key} changed')
    thermal = [run['summary']['thermal']['worst_thermal_state'] for run in all_runs]
    require(len(set(thermal)) == 1 and thermal[0] in ('nominal', 'fair'), 'thermal states are not comparable')
    gpu = budget([r['summary']['presenting_command_buffer_gpu_ms']['percentile_window_summaries']['p95']['window_frame_weighted_mean'] for r in off],
                 [r['summary']['presenting_command_buffer_gpu_ms']['percentile_window_summaries']['p95']['window_frame_weighted_mean'] for r in on], upper=True)
    lows = budget([r['summary']['fps_low_window_summaries']['one_percent']['window_frame_weighted_mean'] for r in off],
                  [r['summary']['fps_low_window_summaries']['one_percent']['window_frame_weighted_mean'] for r in on], upper=False)
    passed = gpu['passed'] and lows['passed']
    result = {'schema_version': 1, 'kind': 'GI_G7_QUALITY_COST_COMPARISON', 'tier': tier,
              'quality_route': all_runs[0]['quality_route'], 'inputs': [r['input'] for r in all_runs],
              'source_change_allowed': args.allow_source_change, 'gpu_p95_window_summaries': gpu,
              'one_percent_low_window_summaries': lows, 'memory_cap_bytes': CAP,
              'production_performance_evidence': tier == 'C',
              'status': ('PASS_PERFORMANCE_BUDGET' if passed else 'REJECT_PERFORMANCE_BUDGET') if tier == 'C'
                        else ('SCREENING_WITHIN_BUDGET' if passed else 'SCREENING_OVER_BUDGET'),
              'visual_and_motion_acceptance': 'SEPARATE_REQUIRED_GATE',
              'interpretation': 'Window-summary means, not exact merged percentiles; no G7 product acceptance.'}
    if args.output:
        args.output.write_text(json.dumps(result, indent=2, sort_keys=True) + '\n')
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0 if passed else 1


def self_test(root: Path):
    def reject(operation, label):
        try:
            operation()
        except (QualityError, report.ReportError):
            return
        raise AssertionError('accepted invalid ' + label)
    for warmup, frames in ((600, 600), (600, 900), (1800, 600), (1800, 900), (1800, 3000)):
        validate_tier_profile('B', warmup, frames, True)
    validate_tier_profile('C', 1800, 3000, False)
    reject(lambda: validate_tier_profile('C', 1800, 3000, True),
           'Tier C detail capture must not gain Tier C status')
    for warmup, frames, detail in ((600, 3000, True), (1800, 1200, True),
                                   (1200, 600, True), (1800, 600, False)):
        reject(lambda w=warmup, f=frames, d=detail: validate_tier_profile('B', w, f, d),
               'invalid Tier B duration/detail combination')
    for warmup, frames, detail in ((600, 3000, False), (1800, 900, False),
                                   (1800, 3000, True)):
        reject(lambda w=warmup, f=frames, d=detail: validate_tier_profile('C', w, f, d),
               'invalid Tier C duration/detail combination')
    for quality in ROUTES:
        route_contract(root, quality, digest(root / 'benchmark/routes' / (quality + '.json')))
    require(profile_contract(root, 'on') == profile_contract(root, 'off'), 'profile test differs')
    require(profile_contract(root, 'on', variant='balanced-1920') == profile_contract(root, 'off', variant='balanced-1920'),
            'target paired profile differs beyondGI')
    reject(lambda: profile_contract(root, 'on', variant='unknown'), 'unknown target variant')
    reject(lambda: profile_variant({'settings_id': 'unknown'}), 'unknown target profile')
    target_meta = {'settings_id': TARGET_PROFILES['on'], 'display_width': 1920, 'display_height': 1200,
                   'render_width': 1920, 'render_height': 1200, 'render_distance': 12, 'simulation_distance': 10}
    validate_profile_extent(target_meta)
    for key in ('render_width', 'display_height', 'render_distance', 'simulation_distance'):
        reject(lambda k=key: validate_profile_extent({**target_meta, k: target_meta[k] + 1}), 'target dimension/quality change')
    require(budget([10, 10], [12, 12], upper=True)['passed'], '20% boundary rejected')
    require(not budget([10, 10], [12.01, 12.01], upper=True)['passed'], 'GPU over-budget accepted')
    require(budget([100, 100], [80, 80], upper=False)['passed'], 'low boundary rejected')
    require(not budget([100, 100], [79, 79], upper=False)['passed'], 'low regression accepted')
    reject(lambda: validate_logs('', 'on', 'gi-quality-overworld-v1', 1800, 3000), 'missing receipts')
    reject(lambda: route_contract(root, 'unknown', 'a' * 64), 'unknown route')
    # Exercise final identity/census guards independently of the timing parser's own tests.
    common = 'METALLUM_BENCHMARK EVENT='
    records = [
        'ARMED target=3024x1964 warmup=1800 measure=3000 sequence=[OFF] route=gi-quality-overworld-v1',
        'ADVANCED_ADMISSION expected=advanced defaults_used=false requested=advanced resolved=advanced l3=true l5=true l6=true status=PASS',
        'ROUTE_READY route=gi-quality-overworld-v1',
        'SEGMENT_START index=1 total=1 mode=OFF warmup=1800 measure=3000',
        'GI_G6_ADMISSION requested=g6_live resolved=g6_live contract=6 state=READY cap_bytes=33554432 retirement_reserve_bytes=14000000 peak_cap_bytes=50331648 dynamic=true vertex_only=true fragment_texture3d=0 stale=0 rejected=0 status=PASS ready_mask=7 field_bindings=1 device_generation=1 transport_dispatches=1 combined_accounted_bytes=32000000 presented_frame=100',
        'ROUTE_CHECK event=MEASURE_START route=gi-quality-overworld-v1 status=ready',
        'MEASURE_START index=1 mode=OFF presented_frame=1800',
        'MEASURE_END index=1 mode=OFF presented_frame=4800',
        'ROUTE_CHECK event=MEASURE_END route=gi-quality-overworld-v1 status=ready',
        'GI_G7_STABLE route=gi-quality-overworld-v1 zero_delta=0 status=PASS contract=7 zero_before=10 zero_now=10 field_before=1 field_now=11 field_delta=10',
        'GI_G6_FINAL state=READY admission_emitted=true ready_mask=7 build_in_flight=false stale=0 rejected=0 latest_bind_status=1 latest_carrier_safe=true latest_frame_compatible=true latest_ready_mask=7 latest_exact_mask_nonzero=true cap_bytes=33554432 queue_pending=0 queue_in_flight=0 queue_algebra=true accounted_delta=0 readback_bytes=0 status=PASS contract=6 device_generation=1 admission_device_generation=1 latest_terrain_device_generation=1 latest_terrain_submit=4800 field_generation=1 latest_field_generation=1 source_tick=1 latest_source_tick=1 combined_accounted_bytes=32000000 measurement_start_bytes=32000000 queue_queued=0 queue_completed=0 queue_discarded=0 ' + ' '.join(f'{k}_samples=0 {k}_p95_submits=-1 {k}_p99_submits=-1 {k}_sla=false' for k in ('block', 'static', 'scroll', 'reset')),
        'COMPLETE segments=1 measured_frames=3000 framebuffer=3024x1964',
    ]
    text = '\n'.join(common + line for line in records)
    validate_logs(text, 'on', 'gi-quality-overworld-v1', 1800, 3000)
    for before, after, label in [('ready_mask=7', 'ready_mask=0', 'zero mask'),
                                 ('latest_field_generation=1', 'latest_field_generation=2', 'stale field'),
                                 ('zero_now=10', 'zero_now=11', 'stable fallback'),
                                 ('32000000', '33554433', 'resident cap'),
                                 ('retirement_reserve_bytes=14000000', 'retirement_reserve_bytes=18331649', 'peak cap'),
                                 ('retirement_reserve_bytes=14000000', 'retirement_reserve_bytes=0', 'missing reserve'),
                                 ('cap_bytes=33554432', 'cap_bytes=25165824', 'historic cap'),
                                 ('block_sla=false', 'block_sla=true', 'unknown SLA')]:
        reject(lambda b=before, a=after: validate_logs(text.replace(b, a), 'on', 'gi-quality-overworld-v1', 1800, 3000), label)
    meta = {'thermal_state': 'unknown'}
    reject(lambda: validate_window(SimpleNamespace(metadata=meta), 'on', root), 'unknown thermal/quality')
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / 'settings.json'
        path.write_text('{"id":"x","id":"y"}')
        reject(lambda: read_json(path), 'duplicate JSON key')
        temp_root = Path(tmp) / 'root'
        settings = temp_root / 'benchmark/settings'
        settings.mkdir(parents=True)
        for arm in PROFILES:
            original = root / 'benchmark/settings' / (PROFILES[arm] + '.json')
            (settings / original.name).write_bytes(original.read_bytes())
        on_path = settings / (PROFILES['on'] + '.json')
        modified = read_json(on_path)
        modified['options']['renderDistance'] = 12
        on_path.write_text(json.dumps(modified))
        reject(lambda: profile_contract(temp_root, 'on'), 'quality reduction')
        configs = [Path(tmp) / ('config' + str(index)) for index in range(5)]
        for file in configs:
            file.write_bytes(b'original\n')
        original_digest = config_digest(configs)
        configs[3].write_bytes(b'original\r\n')
        require(config_digest(configs) != original_digest, 'configuration proof ignored byte changes')
    print('G7 quality receipt/comparison self-test passed')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    p = sub.add_parser('config-digest'); p.add_argument('paths', nargs=5, type=Path)
    p = sub.add_parser('preflight')
    p.add_argument('--root', type=Path, default=Path('.')); p.add_argument('--route', required=True)
    p.add_argument('--route-sha256', required=True); p.add_argument('--arm', choices=PROFILES, required=True)
    p.add_argument('--profile', choices=('native', 'balanced-1920'), default='native')
    p.add_argument('--settings-id', required=True); p.add_argument('--settings-spec-sha256', required=True)
    p = sub.add_parser('check-log')
    p.add_argument('--log', type=Path, required=True); p.add_argument('--arm', choices=PROFILES, required=True)
    p.add_argument('--route', choices=ROUTES, required=True); p.add_argument('--warmup', type=int, required=True)
    p.add_argument('--frames', type=int, required=True)
    p.add_argument('--profile', choices=('native', 'balanced-1920'), default='native')
    p = sub.add_parser('receipt')
    p.add_argument('--root', type=Path, default=Path('.')); p.add_argument('--arm', choices=PROFILES, required=True)
    p.add_argument('--tier', choices=('B', 'C'), required=True)
    for key in ('raw', 'log', 'transcript', 'console', 'output'):
        p.add_argument('--' + key, type=Path, required=True)
    p = sub.add_parser('compare')
    p.add_argument('--root', type=Path, default=Path('.')); p.add_argument('--off', type=Path, nargs='+', required=True)
    p.add_argument('--on', type=Path, nargs='+', required=True); p.add_argument('--output', type=Path)
    p.add_argument('--allow-source-change', action='store_true'); p.add_argument('--screening', action='store_true')
    p = sub.add_parser('self-test'); p.add_argument('--root', type=Path, default=Path('.'))
    args = parser.parse_args()
    try:
        if args.command == 'config-digest': print(config_digest(args.paths))
        elif args.command == 'preflight':
            route_contract(args.root, args.route, args.route_sha256)
            profile_contract(args.root, args.arm, variant=args.profile)
            profiles = TARGET_PROFILES if args.profile == 'balanced-1920' else PROFILES
            path = args.root / 'benchmark/settings' / (profiles[args.arm] + '.json')
            require(args.settings_id == profiles[args.arm] and args.settings_spec_sha256 == digest(path), 'requested profile digest differs')
        elif args.command == 'check-log': validate_logs(args.log.read_text(), args.arm, args.route, args.warmup, args.frames, variant=args.profile)
        elif args.command == 'receipt': seal_receipt(args)
        elif args.command == 'compare': return compare(args)
        else: self_test(args.root)
    except (QualityError, report.ReportError, fixture.FixtureError, OSError, ValueError, KeyError, TypeError) as error:
        print(f'G7 quality evidence rejected: {error}', file=sys.stderr)
        return 2
    return 0


if __name__ == '__main__':
    sys.exit(main())
