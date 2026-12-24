#!/usr/bin/env python3
"""Seal completed disposable GI visual runs separately from performance evidence."""
from __future__ import annotations
import argparse
import json
import math
import re
import tempfile
from pathlib import Path
import gi_quality_acceptance as quality
import metal_benchmark_fixture as fixture
import metal_benchmark_report as report

SCHEMA = 'metallum-gi-visual-run-v1'
ROUTE = 'hdrtest-gi-visual-probe-v1'
FRAMES = (570, 600, 660, 720)
COMPONENTS = ('none', 'carrier', 'irradiance', 'sample_uv', 'normal', 'world_position')
require = quality.require
read_json = quality.read_json
digest = quality.digest


def file_info(path):
    return {'path': str(path.resolve()), 'sha256': digest(path)}


def verify_file(entry):
    require(Path(entry['path']).is_absolute() and quality.SHA.fullmatch(entry.get('sha256', '')) is not None
            and digest(Path(entry['path'])) == entry['sha256'], 'sealed visual file changed')


def validate_source_control(text, source):
    rows = quality.events(text, 'TORCH_EPOCH_PASS_NO_SOURCE_MUTATION')
    if source == 'on':
        require(not rows, 'positive source cannot reuse a no-mutation negative control')
        return
    require(len(rows) == 1, 'source-off requires its explicit no-mutation control receipt')
    quality.expect(rows[0][1], {'route': ROUTE, 'position': '80,75,-112', 'measured_frame': '870',
                               'requested_frame': '870', 'source_state': 'air-confirmed',
                               'world_mutation': 'false', 'rebuild_expected': 'false',
                               'mutation_telemetry_started': 'false', 'status': 'PASS'}, 'NO_SOURCE_MUTATION')
    require(not quality.events(text, 'TORCH_EPOCH_END'), 'source-off fabricated a positive rebuild epoch')


G3_POINTS=((82,77,-110),(84,77,-110),(81,76,-111),(83,77,-110),(80,75,-112),(82,76,-110),(82,78,-110))
G6_POINTS=((0,82,76,-110),(0,82,77,-110),(0,82,78,-110),(0,84,77,-110),(0,81,76,-111),(1,82,77,-110),(2,82,77,-110))


def vector(value,count):
    data=[float(part) for part in value.split(',')]
    require(len(data)==count and all(math.isfinite(v) for v in data), 'nonfinite/malformed GPU sample vector')
    return data


def gpu_source_proof(text,source,reflector):
    direct_line,direct=quality.one_event(text,'GI_VISUAL_PROBE_GPU_DIRECT')
    field_line,field=quality.one_event(text,'GI_VISUAL_PROBE_GPU_FIELD')
    cpu_line,cpu=quality.one_event(text,'GI_VISUAL_PROBE_CPU_CHAIN')
    require(cpu_line<direct_line<field_line, 'GPU/CPU source proof ordering differs')
    for row in (direct,field):quality.expect(row,{'route':ROUTE,'reflector':reflector,'source':source,'status':'PASS'},'GPU_SOURCE_PROOF')
    quality.expect(field,{'samples':'7','sampleable':'true','source_scope':
        'NAMED_TORCH_ENABLED' if source=='on' else 'NAMED_TORCH_DISABLED_WITH_BACKGROUND',
        'outcome':'SOURCE_BOUNCE_VALIDATED' if source=='on' else 'MEASURED_BACKGROUND'},'SOURCE_SCOPE')
    lines=text.splitlines();direct_text=lines[direct_line-1];field_text=lines[field_line-1]
    require('/valid=127' in direct_text and '/ready=7/receiver=7/valid=127' in field_text, 'GPU source proof has unknown/uncovered cells')
    direct_samples=[]
    pattern=r'sample([0-6])@(-?\d+),(-?\d+),(-?\d+)/local=(-?\d+),(-?\d+),(-?\d+)/direct=([^\s]+)/geometry=(\d+)/flags=(\d+)'
    found=re.findall(pattern,direct_text)
    require(len(found)==7, 'seven actual G3 samples required')
    for index,item in enumerate(found):
        require(int(item[0])==index and tuple(map(int,item[1:4]))==G3_POINTS[index]
                and all(0<=int(v)<32 for v in item[4:7]) and int(item[8]) in (1,2) and int(item[9])==1, 'G3 sample coordinate/known flag differs')
        rgba=vector(item[7],4)
        if source=='off': require(all(v==0.0 for v in rgba), 'named source OFF local G3 sample is not exactly zero')
        direct_samples.append({'point':list(G3_POINTS[index]),'local':list(map(int,item[4:7])),
                               'direct_rgba':rgba,'geometry':int(item[8]),'flags':int(item[9])})
    samples=[]
    pattern=r'sample([0-6])=c([0-2])@(-?\d+),(-?\d+),(-?\d+)/local=(-?\d+),(-?\d+),(-?\d+)/flags=(\d+)/sh_r=([^\s/]+)/sh_g=([^\s/]+)/sh_b=([^\s/]+)/confidence=(\d+)/coverage=(\d+)'
    found=re.findall(pattern,field_text);require(len(found)==7, 'seven actual G6 samples required')
    for index,item in enumerate(found):
        require(int(item[0])==index and tuple(map(int,item[1:5]))==G6_POINTS[index]
                and all(0<=int(v)<32 for v in item[5:8]) and int(item[8])==1 and 1<=int(item[12])<=255 and 1<=int(item[13])<=255,
                'G6 sample coordinate/copy flag/confidence/coverage differs')
        sh=[vector(item[n],4) for n in (9,10,11)]
        samples.append({'point':list(G6_POINTS[index]),'local':list(map(int,item[5:8])),'sh_rgb':sh,
                        'flags':1,'confidence':int(item[12]),'coverage':int(item[13]),
                        'nonzero':any(v!=0.0 for channel in sh for v in channel)})
    nonzero=sum(sample['nonzero'] for sample in samples)
    quality.expect(field,{'c0_white_nonzero':str(samples[1]['nonzero']).lower(),
                          'c0_red_nonzero':str(samples[3]['nonzero']).lower(),
                          'c0_nonzero':str(any(sample['nonzero'] for sample in samples[:5])).lower(),
                          'sh_nonzero_samples':str(nonzero)},'ACTUAL_NONZERO_FLAGS')
    measured=vector(field['measured_rgb'],3);named=vector(field['named_expected_rgb'],3)
    require(measured==[channel[0] for channel in samples[1]['sh_rgb']], 'measured RGB differs from actual white SH')
    require(vector(field['expected_rgb'],3)==named, 'named-source expectation labels diverge')
    if source=='off':
        require(named==[0.,0.,0.] and cpu['torch_id']=='none' and float(cpu['torch_radius'])==0
                and vector(cpu['torch_rgb'],3)==[0.,0.,0.] and float(cpu['torch_intensity'])==0,
                'source OFF lacks actual namedtorch absence proof')
        require(re.search(r'torch_cell=VisualProbeSemanticCell\[[^\]]*validity=KNOWN_EMPTY[^\]]*occupancy=0',lines[cpu_line-1]),
                'named torch cell is not authoritative known AIR')
    return {'source_scope':field['source_scope'],'outcome':field['outcome'],'g6_flags_semantics':'COPY_COMPLETED',
            'named_expected_rgb':named,'measured_white_rgb':measured,
            'selected_sources':quality.number(cpu,'selected_sources',minimum=0),
            'torch_id':cpu['torch_id'],'direct_samples':direct_samples,'field_samples':samples,
            'sh_nonzero_samples':nonzero,'coarse_background_measured':samples[5]['nonzero']}


def payload_path(root, value, key):
    name = value.get(key)
    require(isinstance(name, str) and Path(name).name == name and name not in ('', '.', '..'),
            'image payload must be a sibling filename: ' + key)
    path = root / name
    require(not path.is_symlink(), 'image payload may not be a symlink')
    return path


def capture_contract(value, arm, component, *, motion=False, legacy_layout=True):
    require(value.get('schema') == 'metallum-gi-image-probe-v1'
            and value.get('raw_format') == 'RGBA16_FLOAT'
            and value.get('byte_order') == 'little_endian'
            and value.get('row_order') == 'native_texture_y_ascending', 'unknown raw image format')
    w, h = value['width'], value['height']
    require(type(w) is int and type(h) is int and (w, h, value['crop_x'], value['crop_y']) in
            (((96, 96, 1464, 934), (128, 128, 1448, 918)) if legacy_layout else ((96, 96, 1464, 934),)),
            'unrecognized synthetic crop layout')
    require(value['scene_width'] == 3024 and value['scene_height'] == 1964
            and 0 <= value['crop_x'] <= 3024 - w and 0 <= value['crop_y'] <= 1964 - h,
            'crop lies outside the exact scene')
    if w == 96:
        validate_allocation(value, arm)
    identity = value['identity']; fields = identity['fieldIdentity']
    frame = identity['renderedFrame']
    frame_valid = 620 <= frame <= 779 and (frame - 620) % 4 == 0 if motion else frame in FRAMES
    require(frame_valid and fields['component'] == component
            and fields['gi_enabled'] is (arm == 'on'), 'image frame/component/arm differs')
    require(identity['sourceEncoding'] in (0, 1, 2)
            and value['linear_decode'] == 'metallum_hdr_decode_encoding_' + str(identity['sourceEncoding']),
            'image source encoding and declared decode differ')
    if component != 'none': require(identity['sourceEncoding'] == 2, 'component encoding must be linear')
    if arm == 'on':
        require(fields['ready_mask'] == fields['latest_terrain_ready_mask'] == 7
                and fields['latest_terrain_visible_mask'] == 7 and fields['latest_exact_mask_nonzero'] is True,
                'image lacks exact current terrain coverage')
        require(fields['device_generation'] > 0 and fields['field_generation'] > 0
                and fields['field_generation'] == fields['latest_terrain_field_generation']
                and fields['source_tick'] >= 0 and fields['source_tick'] == fields['latest_terrain_source_tick']
                and 0 < fields['latest_terrain_submit'] <= value['renderer_submit'], 'stale image field tuple')
    else:
        require(component == 'none' and fields['ready_mask'] == 0
                and fields['field_generation'] == 0 and not fields['latest_exact_mask_nonzero'],
                'OFF image carries a live GI field')


def validate_allocation(value, arm):
    for key in ('staging_bytes', 'staging_allocated_bytes', 'overview_allocated_bytes',
                'diagnostic_allocated_bytes', 'gi_accounted_bytes', 'combined_gi_diagnostic_bytes',
                'gpu_row_bytes', 'completion_tail_offset'):
        require(type(value.get(key)) is int and value[key] >= 0, 'missing actual diagnostic allocation: ' + key)
    require(value['gpu_row_bytes'] >= value['width'] * 8 and value['gpu_row_bytes'] % 256 == 0
            and value['completion_tail_offset'] == value['gpu_row_bytes'] * value['height']
            and value['staging_bytes'] >= value['completion_tail_offset'] + 256
            and value['staging_allocated_bytes'] >= value['staging_bytes'], 'raw staging/status layout is unbounded')
    require(value['diagnostic_allocated_bytes'] == value['staging_allocated_bytes'] + value['overview_allocated_bytes']
            and value['combined_gi_diagnostic_bytes'] == value['gi_accounted_bytes'] + value['diagnostic_allocated_bytes']
            and 0 < value['diagnostic_allocated_bytes'] <= value['combined_gi_diagnostic_bytes'] <= quality.CAP,
            'GI plus actual image/video allocation exceeds the unchanged cap')
    require(value['gi_accounted_bytes'] > 0 if arm == 'on' else value['gi_accounted_bytes'] == 0,
            'diagnostic GI census differs from the requested arm')


def validate_video(text, captures_dir, arm, reflector, source, component, enabled, *, legacy_layout=True):
    rows = quality.events(text, 'GI_VISUAL_PROBE_VIDEO_FRAME')
    complete = quality.events(text, 'GI_VISUAL_PROBE_VIDEO_COMPLETE')
    paths = list((captures_dir / 'motion').glob('*.image.json'))
    if not enabled:
        require(not rows and not complete and not paths, 'unrequested motion diagnostic artifacts')
        return [], None
    require(len(complete) == 1 and 16 <= len(rows) <= 38 and len(paths) == len(rows), 'incomplete motion captures')
    line, end = complete[0]
    quality.expect(end, {'route': ROUTE, 'captured': str(len(rows)), 'skipped_fixed_capture': '2',
                         'scheduled': '40', 'start_frame': '620', 'end_frame': '779',
                         'step_frames': '4', 'min_captured': '16', 'status': 'PASS'}, 'VIDEO_COMPLETE')
    require(quality.number(end, 'skipped_pending', minimum=0) + len(rows) + 2 == 40, 'video schedule census differs')
    frames = [quality.number(row, 'frame', minimum=620) for _, row in rows]
    require(frames == sorted(set(frames)) and end['frames'] == ','.join(map(str, frames))
            and line > rows[-1][0] and not set(frames).intersection(FRAMES), 'video frame order/declaration differs')
    captures = []
    for index, (_, event) in enumerate(rows, 1):
        quality.expect(event, {'route': ROUTE, 'index': str(index), 'component': component,
                               'status': 'SUBMITTED'}, 'VIDEO_FRAME')
        label = event['label']; frame = frames[index - 1]
        require(label == f'motion-{reflector}-{source}-f{frame:04d}', 'motion label differs from controls/frame')
        path = captures_dir / 'motion' / (label + '.image.json'); value = read_json(path)
        capture_contract(value, arm, component, motion=True, legacy_layout=legacy_layout)
        require(value['identity']['label'] == label and value['identity']['renderedFrame'] == frame,
                'motion raw identity differs from submitted frame')
        fields = value['identity']['fieldIdentity']
        require(fields.get('capture_kind') == 'video' and fields.get('capture_index') == index
                and str(fields.get('capture_nanos')) == event.get('nanos')
                and fields.get('reflector') == reflector and fields.get('source') == source,
                'motion capture provenance differs')
        matches = re.findall(r'\[GI_IMAGE_PROBE\] COMPLETE label=' + re.escape(label)
                             + r' frame=([0-9]+) submit=([0-9]+) crop=([0-9]+)x([0-9]+)', text)
        require(len(matches) == 1 and tuple(map(int, matches[0])) ==
                (frame, value['renderer_submit'], value['width'], value['height']), 'motion raw completion differs')
        info = {'index': index, 'frame': frame, 'label': label, 'identity': value['identity'], 'image': file_info(path)}
        for key, stride in (('raw_file', 8), ('linear_file', 16)):
            binary = payload_path(path.parent, value, key)
            require(binary.stat().st_size == value['width'] * value['height'] * stride, 'truncated motion payload')
            info[key] = file_info(binary)
        captures.append(info)
    return captures, end


def validate(root, raw, log, transcript, console, captures_dir, arm, reflector, source, component, video=False, *, legacy_layout=True):
    require(arm in ('on', 'off') and reflector in ('red', 'green', 'black') and source in ('on', 'off')
            and component in COMPONENTS and (component == 'none' or arm == 'on'), 'unknown visual controls')
    windows = report.load_report(raw)
    measured, _ = report.select_measurement(windows, 1200, 0, 'OFF')
    require(sum(w.frames for w in windows if w.phase == 'warmup') == 1800
            and len(measured) == 4 and all(w.frames == 300 and not w.detail for w in measured),
            'visual run did not complete exact warmup/measurement windows')
    report.validate_selected_metadata_consistency(measured)
    meta = report.summarize(raw, 1200, 0, 'OFF')['metadata']
    require(meta.get('settings_id') == quality.PROFILES[arm], 'visual captures require the exact native profile')
    normalized_profile = quality.profile_contract(root, arm, meta)
    route = read_json(root / 'benchmark/routes' / (ROUTE + '.json'))
    require(meta['route'] == ROUTE and meta['route_sha256'] == digest(root / 'benchmark/routes' / (ROUTE + '.json'))
            and meta['world'] == meta['fixture'] == route['fixture']['id']
            and meta['fixture_sha256'] == route['fixture']['sha256']
            and meta['benchmark_dimension'] == route['dimension'], 'visual route/fixture differs')
    for key in ('source_sha256', 'artifact_sha256'):
        require(quality.SHA.fullmatch(meta.get(key, '')) is not None, 'missing source/artifact digest')
    text = log.read_text()
    require(not re.search(r'EVENT=FAIL\b|\[GI_IMAGE_PROBE\] FAIL', text), 'failed visual run cannot be sealed')
    validate_source_control(text, source)
    source_proof = None
    if arm == 'on' and (not legacy_layout or 'source_scope=' in text):
        source_proof = gpu_source_proof(text, source, reflector)
    _, complete = quality.one_event(text, 'COMPLETE')
    quality.expect(complete, {'segments': '1', 'measured_frames': '1200', 'framebuffer': '3024x1964'}, 'COMPLETE')
    submitted = [(n, row) for n, row in quality.events(text, 'GI_VISUAL_PROBE_GPU_IMAGE') if row.get('status') == 'SUBMITTED']
    finished = [(n, row) for n, row in quality.events(text, 'GI_VISUAL_PROBE_GPU_IMAGE') if row.get('status') == 'COMPLETE']
    require(len(submitted) == 4 and len(finished) == 1 and finished[0][0] > submitted[-1][0],
            'four completed image submissions required')
    quality.expect(finished[0][1], {'captures': '4', 'component': component}, 'IMAGE_COMPLETE')
    screenshots = quality.events(text, 'GI_VISUAL_PROBE_SCREENSHOT')
    require(len(screenshots) == 4, 'four presented screenshot receipts required')
    baseline = None
    if arm == 'on':
        baseline_line, baseline = quality.one_event(text, 'GI_VISUAL_PROBE_BINDING_BASELINE')
        quality.expect(baseline, {'route': ROUTE, 'rig': 'red-reflector-occluded-v1', 'status': 'PASS'}, 'BINDING_BASELINE')
        require(baseline_line < screenshots[0][0]
                and quality.number(baseline, 'bindings', minimum=1)
                == quality.number(baseline, 'zero_bindings', minimum=0)
                + quality.number(baseline, 'field_bindings', minimum=1), 'readiness baseline counters/order differ')
    else:
        require(not quality.events(text, 'GI_VISUAL_PROBE_BINDING_BASELINE'), 'OFF carries live baseline')
    png_names = re.findall(r'Saved screenshot as ([^\s]+\.png)', text)
    require(len(png_names) == len(set(png_names)) == 4 and set(png_names) == {p.name for p in captures_dir.glob('*.png')},
            'PNG completion names do not match the four copied screenshots')
    probe = None
    if not legacy_layout:
        _, probe = quality.one_event(text, 'GI_IMAGE_PROBE_READY')
        quality.expect(probe, {'route': ROUTE, 'capacity': '73984', 'video': str(bool(video)).lower(),
                               'scene_capture': 'false', 'status': 'PASS'}, 'IMAGE_PROBE_READY')
        require(quality.number(probe, 'allocated_bytes', minimum=73984) <= quality.CAP, 'unbounded diagnostic allocation')
    captures = []
    for index, frame in enumerate(FRAMES, 1):
        _, event = submitted[index - 1]
        quality.expect(event, {'route': ROUTE, 'index': str(index), 'frame': str(frame),
                               'component': component, 'status': 'SUBMITTED'}, 'IMAGE_SUBMIT')
        _, screenshot = screenshots[index - 1]
        quality.expect(screenshot, {'index': str(index), 'measured_frame': str(frame), 'pose_frame': str(frame),
                                    'pose_match': 'true', 'reflector': reflector, 'source': source}, 'SCREENSHOT')
        label = event['label']
        require(re.fullmatch(r'gi-' + arm + '-' + reflector + '-' + source + '-' + f'{index:02d}' + r'-[A-Za-z0-9_-]+', label),
                'image label differs from declared controls/index')
        path = captures_dir / (label + '.image.json'); value = read_json(path)
        capture_contract(value, arm, component, legacy_layout=legacy_layout)
        if probe is not None:
            require(value['diagnostic_allocated_bytes'] == int(probe['allocated_bytes']),
                    'capture allocation differs from setup')
        require(value['identity']['label'] == label and value['identity']['renderedFrame'] == frame,
                'raw image identity differs from controller submission')
        if arm == 'on':
            require(screenshot.get('receipt') in ('G6_CURRENT', 'G6_RETAINED'), 'screenshot lacks admitted GI field')
        fields = value['identity']['fieldIdentity']
        require(fields.get('capture_kind') == 'fixed' and fields.get('capture_index') == index
                and str(fields.get('capture_nanos')) == event.get('nanos')
                and fields.get('reflector') == reflector and fields.get('source') == source,
                'fixed capture provenance differs')
        if arm == 'on':
            require(quality.number(screenshot, 'field_generation', minimum=1) == fields['field_generation']
                    and quality.number(screenshot, 'source_tick', minimum=0) == fields['source_tick']
                    and quality.number(screenshot, 'ready_mask', minimum=0) == 7, 'screenshot and raw field tuple differ')
            require(quality.number(screenshot, 'zero_before', minimum=0)
                    == quality.number(screenshot, 'zero_now', minimum=0)
                    and quality.number(screenshot, 'field_now', minimum=1)
                    >= quality.number(screenshot, 'field_before', minimum=0), 'screenshot fallback/field counters differ')
            require(screenshot['zero_before'] == baseline['zero_bindings']
                    and screenshot['field_before'] == baseline['field_bindings'],
                    'screenshot counters do not use the readiness baseline')
        else:
            quality.expect(screenshot, {'receipt': 'GI_DISABLED', 'field_generation': '0', 'source_tick': '-1',
                                        'ready_mask': '0', 'zero_before': '0', 'zero_now': '0',
                                        'field_before': '0', 'field_now': '0'}, 'OFF_SCREENSHOT')
        matches = re.findall(r'\[GI_IMAGE_PROBE\] COMPLETE label=' + re.escape(label)
                             + r' frame=([0-9]+) submit=([0-9]+) crop=([0-9]+)x([0-9]+)', text)
        require(len(matches) == 1 and tuple(map(int, matches[0])) ==
                (frame, value['renderer_submit'], value['width'], value['height']), 'raw completion tuple differs')
        info = {'index': index, 'frame': frame, 'label': label, 'identity': value['identity'], 'image': file_info(path)}
        for key, stride in (('raw_file', 8), ('linear_file', 16)):
            binary = payload_path(captures_dir, value, key)
            require(binary.stat().st_size == value['width'] * value['height'] * stride, 'truncated raw/linear crop')
            info[key] = file_info(binary)
        info['png'] = file_info(captures_dir / png_names[index - 1])
        captures.append(info)
    require(len(list(captures_dir.glob('*.image.json'))) == 4, 'unexpected image receipt count')
    motion_captures, video_receipt = validate_video(text, captures_dir, arm, reflector, source, component, video,
                                                   legacy_layout=legacy_layout)
    rows = [line for line in transcript.read_text().splitlines() if line.startswith('GI_VISUAL_TEARDOWN ')]
    require(len(rows) == 1, 'one verified visual teardown receipt required')
    teardown = dict(re.findall(r'(\w+)=([^\s]+)', rows[0]))
    quality.expect(teardown, {'arm': arm, 'reflector': reflector, 'source': source, 'component': component,
                             'video': '1' if video else '0',
                             'source_sha256': meta['source_sha256'], 'artifact_sha256': meta['artifact_sha256'],
                             'fixture_sha256': meta['fixture_sha256'], 'process_quiescent': 'true',
                             'temporary_world_removed': 'true', 'status': 'PASS'}, 'VISUAL_TEARDOWN')
    require(quality.SHA.fullmatch(teardown.get('config_before', '')) is not None
            and teardown['config_before'] == teardown.get('config_after'), 'five original config files were not byte restored')
    result = {'schema': SCHEMA, 'status': 'COMPLETE_SEALED_VISUAL_RUN', 'production_performance_evidence': False,
            'arm': arm, 'reflector': reflector, 'source': source, 'component': component, 'metadata': meta,
            'quality_profile_sha256': normalized_profile, 'route': route, 'teardown': teardown, 'captures': captures,
            'video_enabled': bool(video), 'video_receipt': video_receipt, 'motion_captures': motion_captures,
            'files': {key: file_info(path) for key, path in (('raw', raw), ('log', log), ('transcript', transcript), ('console', console))}}
    if source_proof is not None: result['gpu_source_proof'] = source_proof
    return result


def seal(args):
    value = validate(args.root, args.raw, args.log, args.transcript, args.console, args.captures,
                     args.arm, args.reflector, args.source, args.component, video=args.video == '1', legacy_layout=False)
    meta = value['metadata']
    require(fixture.source_digest(args.root) == meta['source_sha256'], 'source changed before visual seal')
    require(fixture.artifact_digest(args.root, [Path('build/classes/java/main'), Path('build/resources/main'),
                                              Path('build/generated/metallum/natives/macos/libmetallum.dylib')])
            == meta['artifact_sha256'], 'built artifact changed before visual seal')
    args.output.write_text(json.dumps(value, indent=2, sort_keys=True) + '\n')
    print('GI visual run sealed: ' + str(args.output))


def load_receipt(path, root):
    value = read_json(path)
    require(value.get('schema') == SCHEMA and value.get('status') == 'COMPLETE_SEALED_VISUAL_RUN'
            and value.get('production_performance_evidence') is False, 'unknown visual run receipt')
    for entry in list(value['files'].values()) + [info[key] for info in value['captures'] for key in ('image', 'raw_file', 'linear_file', 'png')]:
        verify_file(entry)
    for info in value['motion_captures']:
        for key in ('image', 'raw_file', 'linear_file'): verify_file(info[key])
    files = {key: Path(info['path']) for key, info in value['files'].items()}
    captures_dir = Path(value['captures'][0]['image']['path']).parent
    recomputed = validate(root, **files, captures_dir=captures_dir, arm=value['arm'], reflector=value['reflector'],
                          source=value['source'], component=value['component'], video=value['video_enabled'])
    require(value == recomputed, 'visual receipt differs from recomputed source evidence')
    return value


def self_test_source_proof():
    prefix='METALLUM_BENCHMARK EVENT='
    common='route='+ROUTE+' reflector=red source=off status=PASS '
    cpu=prefix+'GI_VISUAL_PROBE_CPU_CHAIN route='+ROUTE+' selected_sources=10 torch_id=none torch_radius=0.0 torch_rgb=0.0,0.0,0.0 torch_intensity=0.0 torch_cell=VisualProbeSemanticCell[index=1, validity=KNOWN_EMPTY, occupancy=0] status=PASS'
    direct=prefix+'GI_VISUAL_PROBE_GPU_DIRECT '+common+'identity=world=1/valid=127 '
    for index,point in enumerate(G3_POINTS):
        direct+=f'sample{index}@'+','.join(map(str,point))+'/local=1,2,3/direct=0.0,0.0,0.0,0.0/geometry=2/flags=1 '
    field=prefix+'GI_VISUAL_PROBE_GPU_FIELD '+common+'identity=world=1/ready=7/receiver=7/valid=127 samples=7 '
    field+='source_scope=NAMED_TORCH_DISABLED_WITH_BACKGROUND outcome=MEASURED_BACKGROUND c0_white_nonzero=true c0_red_nonzero=true c0_nonzero=true sh_nonzero_samples=6 expected_rgb=0.0,0.0,0.0 named_expected_rgb=0.0,0.0,0.0 measured_rgb=0.000001,0.000002,0.000006 sampleable=true '
    for index,point in enumerate(G6_POINTS):
        values=(.000001,.000002,.000006) if index<5 else ((.0018,.0004,.00003) if index==5 else (0.,0.,0.))
        field+=f'sample{index}=c{point[0]}@'+','.join(map(str,point[1:]))+'/local=1,2,3/flags=1'
        for channel,value in zip(('r','g','b'),values):field+=f'/sh_{channel}={value},0.0,0.0,0.0'
        field+='/confidence=255/coverage=255 '
    text='\n'.join((cpu,direct,field))
    proof=gpu_source_proof(text,'off','red')
    require(proof['coarse_background_measured'] and proof['sh_nonzero_samples']==6,
            'finite physical background falsely rejected or zeroed')
    changes=[('/valid=127','/valid=126'),('/flags=1','/flags=2'),('/confidence=255','/confidence=0'),
             ('torch_id=none','torch_id=12'),('named_expected_rgb=0.0,0.0,0.0','named_expected_rgb=0.1,0.0,0.0'),
             ('c0_nonzero=true','c0_nonzero=false'),('source_scope=NAMED_TORCH_DISABLED_WITH_BACKGROUND','source_scope=ZERO_SOURCE'),
             ('/sh_r=1e-06,0.0,0.0,0.0','/sh_r=nan,0.0,0.0,0.0'),
             ('/direct=0.0,0.0,0.0,0.0','/direct=0.00001,0.0,0.0,0.0')]
    for before,after in changes:
        require(before in text, 'bad source-proof test mutation')
        try:gpu_source_proof(text.replace(before,after),'off','red')
        except (ValueError,KeyError):pass
        else:raise AssertionError('invalid background source proof accepted: '+before)


def self_test():
    self_test_source_proof()
    value = {'schema': 'metallum-gi-image-probe-v1', 'raw_format': 'RGBA16_FLOAT', 'byte_order': 'little_endian',
             'row_order': 'native_texture_y_ascending', 'width': 128, 'height': 128, 'scene_width': 3024,
             'scene_height': 1964, 'crop_x': 1448, 'crop_y': 918, 'renderer_submit': 11,
             'linear_decode': 'metallum_hdr_decode_encoding_2', 'identity': {'renderedFrame': 570,
             'sourceEncoding': 2, 'fieldIdentity': {'component': 'none', 'gi_enabled': True, 'ready_mask': 7,
             'latest_terrain_ready_mask': 7, 'latest_terrain_visible_mask': 7, 'latest_exact_mask_nonzero': True,
             'device_generation': 1, 'field_generation': 2, 'latest_terrain_field_generation': 2,
             'source_tick': 3, 'latest_terrain_source_tick': 3, 'latest_terrain_submit': 10}}}
    capture_contract(value, 'on', 'none')
    bounded = json.loads(json.dumps(value))
    bounded.update(width=96, height=96, crop_x=1464, crop_y=934, gpu_row_bytes=768,
                   completion_tail_offset=73728, staging_bytes=73984, staging_allocated_bytes=77824,
                   overview_allocated_bytes=0, diagnostic_allocated_bytes=77824,
                   gi_accounted_bytes=25048352, combined_gi_diagnostic_bytes=25126176)
    capture_contract(bounded, 'on', 'none', legacy_layout=False)
    for key, bad in (('combined_gi_diagnostic_bytes', quality.CAP + 1),
                     ('diagnostic_allocated_bytes', 77825), ('staging_allocated_bytes', 70000),
                     ('completion_tail_offset', 73729), ('gi_accounted_bytes', 0),
                     ('crop_x', 1448), ('width', 128)):
        changed = json.loads(json.dumps(bounded)); changed[key] = bad
        try: capture_contract(changed, 'on', 'none', legacy_layout=False)
        except ValueError: pass
        else: raise AssertionError('invalid current allocation/layout accepted: ' + key)
    try: capture_contract(value, 'on', 'none', legacy_layout=False)
    except ValueError: pass
    else: raise AssertionError('current sealing accepted the retired128 allocation')
    negative = ('METALLUM_BENCHMARK EVENT=TORCH_EPOCH_PASS_NO_SOURCE_MUTATION route=' + ROUTE
                + ' position=80,75,-112 measured_frame=870 requested_frame=870 source_state=air-confirmed'
                + ' world_mutation=false rebuild_expected=false mutation_telemetry_started=false status=PASS')
    validate_source_control(negative, 'off'); validate_source_control('', 'on')
    for text, source in (('', 'off'), (negative, 'on'),
                         (negative.replace('world_mutation=false', 'world_mutation=true'), 'off'),
                         (negative + '\nMETALLUM_BENCHMARK EVENT=TORCH_EPOCH_END route=' + ROUTE, 'off')):
        try: validate_source_control(text, source)
        except ValueError: pass
        else: raise AssertionError('invalid/fabricated source control accepted')
    for key, bad in (('latest_terrain_field_generation', 1), ('latest_terrain_source_tick', 2),
                     ('latest_terrain_ready_mask', 3), ('latest_terrain_visible_mask', 3), ('latest_terrain_submit', 12)):
        changed = json.loads(json.dumps(value)); changed['identity']['fieldIdentity'][key] = bad
        try: capture_contract(changed, 'on', 'none')
        except ValueError: pass
        else: raise AssertionError('stale coverage accepted: ' + key)
    with tempfile.TemporaryDirectory() as tmp:
        try: payload_path(Path(tmp), {'raw_file': '../elsewhere.bin'}, 'raw_file')
        except ValueError: pass
        else: raise AssertionError('non-sibling payload accepted')
        binary = Path(tmp) / 'capture.bin'; binary.write_bytes(b'original crop')
        sealed = file_info(binary); verify_file(sealed)
        binary.write_bytes(b'changed crop')
        try: verify_file(sealed)
        except ValueError: pass
        else: raise AssertionError('changed sealed pixel payload accepted')
        validate_video('', Path(tmp), 'on', 'red', 'on', 'none', False)
        for text, enabled in (('', True), ('METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_VIDEO_FRAME status=SUBMITTED', False)):
            try: validate_video(text, Path(tmp), 'on', 'red', 'on', 'none', enabled)
            except ValueError: pass
            else: raise AssertionError('missing/unrequested motion diagnostics accepted')
    changed = json.loads(json.dumps(value)); changed['identity']['fieldIdentity']['component'] = 'normal'
    try: capture_contract(changed, 'on', 'none')
    except ValueError: pass
    else: raise AssertionError('diagnostic component accepted as product image')
    print('GI visual receipt self-test passed')


def main():
    parser = argparse.ArgumentParser(); parser.add_argument('--self-test', action='store_true')
    for key in ('root', 'raw', 'log', 'transcript', 'console', 'captures', 'output'):
        parser.add_argument('--' + key, type=Path)
    parser.add_argument('--arm', choices=('on', 'off')); parser.add_argument('--reflector', choices=('red', 'green', 'black'))
    parser.add_argument('--source', choices=('on', 'off')); parser.add_argument('--component', choices=COMPONENTS, default='none')
    parser.add_argument('--video', choices=('0', '1'), default='0')
    args = parser.parse_args()
    if args.self_test: self_test(); return
    require(all(getattr(args, key) for key in ('root', 'raw', 'log', 'transcript', 'console', 'captures', 'output', 'arm', 'reflector', 'source')),
            'all visual run evidence and controls are required')
    seal(args)

if __name__ == '__main__': main()
