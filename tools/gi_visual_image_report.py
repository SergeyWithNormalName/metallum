#!/usr/bin/env python3
"""Compare exact rendered GI crops; a nonzero field receipt alone cannot pass this gate."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import tempfile

import numpy as np
from PIL import Image, ImageDraw, ImageFont


def require(condition, message):
    if not condition:
        raise ValueError(message)


def load_capture(path: Path):
    metadata = json.loads(path.read_text())
    require(metadata['schema'] == 'metallum-gi-image-probe-v1', 'unknown image probe schema')
    require(metadata['raw_format'] == 'RGBA16_FLOAT', 'image is not a raw FP16 scene crop')
    width, height = metadata['width'], metadata['height']
    require(0 < width <= 128 and 0 < height <= 128, 'unbounded image crop')
    binary = path.parent / metadata['linear_file']
    values = np.frombuffer(binary.read_bytes(), dtype='<f4')
    require(values.size == width * height * 4 and np.isfinite(values).all(), 'invalid linear HDR pixels')
    raw = np.frombuffer((path.parent / metadata['raw_file']).read_bytes(), dtype='<f2').astype(np.float32)
    require(raw.size == values.size and np.isfinite(raw).all(), 'invalid raw FP16 pixels')
    encoding = metadata['identity']['sourceEncoding']
    require(encoding in (0, 1, 2)
            and metadata['linear_decode'] == f'metallum_hdr_decode_encoding_{encoding}',
            'raw scene decoding identity mismatch')
    expected = raw.reshape(-1, 4).copy()
    rgb = expected[:, :3]
    if encoding == 0:
        rgb = np.clip(rgb, 0, 1)
    if encoding != 2:
        magnitude = np.abs(rgb)
        rgb = np.copysign(np.where(magnitude <= .04045, magnitude / 12.92,
                                  ((magnitude + .055) / 1.055) ** 2.4), rgb)
    expected[:, :3] = np.maximum(rgb, 0)
    require(np.allclose(values.reshape(-1, 4), expected, atol=1e-7, rtol=2e-6),
            'linear derivative does not decode the retained raw FP16 pixels')
    return metadata, values.reshape(height, width, 4), binary


def compare(on_meta, on, off_meta, off, on_png, off_png, control='red'):
    for key in ['width', 'height', 'crop_x', 'crop_y', 'scene_width', 'scene_height', 'linear_decode']:
        require(on_meta[key] == off_meta[key], 'different capture geometry/encoding: ' + key)
    a, b = on_meta['identity'], off_meta['identity']
    require(a['renderedFrame'] == b['renderedFrame'], 'captures belong to different rendered frames')
    for key in ['cameraX', 'cameraY', 'cameraZ', 'cameraYaw', 'cameraPitch']:
        require(abs(a[key] - b[key]) <= 1e-5, 'different rendered camera: ' + key)
    require(a['fieldIdentity']['component'] == b['fieldIdentity']['component'] == 'none',
            'component diagnostics cannot pass product image acceptance')
    require(a['fieldIdentity']['gi_enabled'] and not b['fieldIdentity']['gi_enabled'], 'wrong ON/OFF arms')
    require(a['fieldIdentity']['ready_mask'] == 7
            and a['fieldIdentity']['latest_exact_mask_nonzero'], 'ON crop lacks current exact receiver coverage')
    field = a['fieldIdentity']
    require(field['device_generation'] > 0 and field['field_generation'] > 0
            and field['latest_terrain_field_generation'] == field['field_generation']
            and field['latest_terrain_source_tick'] == field['source_tick']
            and field['latest_terrain_ready_mask'] == 7
            and field['latest_terrain_visible_mask'] == 7
            and 0 < on_meta['renderer_submit'] - field['latest_terrain_submit'] <= 1,
            'ON crop uses a stale/incompatible receiver tuple')
    require(on_png.size == off_png.size == (on_meta['scene_width'], on_meta['scene_height']),
            'PNG dimensions do not match the raw captured scene')
    # Native rows ascend in texture Y; Minecraft PNG rows are flipped. The mask excludes
    # the entire center crosshair square, and an 8-pixel border, before looking at any delta.
    w, h = on_meta['width'], on_meta['height']
    x = on_meta['crop_x']; y = on_meta['scene_height'] - on_meta['crop_y'] - h
    box = (x, y, x + w, y + h)
    aa = np.asarray(on_png.convert('RGB').crop(box)).astype(np.float32)
    bb = np.asarray(off_png.convert('RGB').crop(box)).astype(np.float32)
    yy, xx = np.indices((h, w))
    mask = (xx >= 8) & (xx < w - 8) & (yy >= 8) & (yy < h - 8)
    mask &= ~((np.abs(xx - w / 2) < 24) & (np.abs(yy - h / 2) < 24))
    delta = aa[mask] - bb[mask]
    linear_delta = (on[::-1, :, :3] - off[::-1, :, :3])[mask]
    median = np.median(delta, axis=0)
    linear_median = np.median(linear_delta, axis=0)
    passed = bool(median[0] >= 4 and linear_median[0] > 0
                  and linear_median[0] > max(linear_median[1], linear_median[2]))
    status = 'PASS_VISIBLE_RED_BOUNCE' if passed else 'FAIL_VISIBLE_RED_BOUNCE'
    criterion = 'median red PNG delta >= 4/255 and positive red-dominant raw linear delta'
    if control != 'red':
        # Colored/absorbing/source controls are assessed together against the positive red
        # result; a warm emitter need not produce green-dominant final RGB on green concrete.
        status = 'MEASURED_CONTROL'
        criterion = 'compare this exact matched control with the positive red result'
    return {
        'rendered_frame': a['renderedFrame'], 'roi': list(box), 'masked_pixels': int(mask.sum()),
        'png_median_delta_rgb_bytes': median.tolist(),
        'png_mean_delta_rgb_bytes': delta.mean(axis=0).tolist(),
        'linear_median_delta_rgb': linear_median.tolist(),
        'linear_mean_delta_rgb': linear_delta.mean(axis=0).tolist(),
        'control': control, 'criterion': criterion, 'status': status,
    }


def masked_pair_deltas(on_meta, on, off, on_png, off_png):
    # Same orientation and exact non-HUD mask as the product comparison.
    w,h=on_meta['width'],on_meta['height'];x=on_meta['crop_x'];y=on_meta['scene_height']-on_meta['crop_y']-h
    box=(x,y,x+w,y+h); yy,xx=np.indices((h,w))
    mask=(xx>=8)&(xx<w-8)&(yy>=8)&(yy<h-8)
    mask &= ~((np.abs(xx-w/2)<24)&(np.abs(yy-h/2)<24))
    png=np.asarray(on_png.convert('RGB').crop(box),dtype=np.float32)-np.asarray(off_png.convert('RGB').crop(box),dtype=np.float32)
    return (on[::-1,:,:3]-off[::-1,:,:3])[mask],png[mask]


def named_source_metrics(direct_delta,background_delta,direct_png,background_png):
    require(direct_delta.shape==background_delta.shape==direct_png.shape==background_png.shape
            and direct_delta.ndim==2 and direct_delta.shape[1]==3 and direct_delta.shape[0]>0,
            'four-way shared pixel mask differs')
    require(all(np.isfinite(v).all() for v in (direct_delta,background_delta,direct_png,background_png)),
            'non-finite four-way pixel data')
    torch=direct_delta-background_delta; torch_png=direct_png-background_png
    d=np.median(direct_delta,axis=0); b=np.median(background_delta,axis=0); t=np.median(torch,axis=0)
    tp=np.median(torch_png,axis=0); absolute=np.median(np.abs(background_delta),axis=0)
    require(d[0]>0, 'positive named-source denominator required')
    attribution=float(t[0]/d[0]); fraction=float(absolute[0]/d[0])
    background_png_p95=np.percentile(np.abs(background_png),95,axis=0)
    checks={'named_torch_attribution_at_least_99_percent':attribution>=.99,
            'background_red_fraction_at_most_1_percent':fraction<=.01,
            'source_off_png_p95_at_most_one_byte':bool(np.max(background_png_p95)<=1),
            'named_torch_visible_red_png':bool(tp[0]>=4),
            'named_torch_positive_red_dominant_hdr':bool(t[0]>0 and t[0]>max(t[1],t[2]))}
    return {'scope':'NAMED_TORCH_DISABLED_WITH_BACKGROUND','checks':checks,
            'named_torch_attribution_ratio':attribution,'background_absolute_red_fraction':fraction,
            'source_on_gi_delta_linear_median_rgb':d.tolist(),'background_linear_median_rgb':b.tolist(),
            'background_linear_mean_rgb':background_delta.mean(axis=0).tolist(),
            'background_linear_median_absolute_rgb':absolute.tolist(),
            'background_png_p95_absolute_rgb_bytes':background_png_p95.tolist(),
            'named_torch_linear_median_rgb':t.tolist(),'named_torch_png_median_rgb_bytes':tp.tolist(),
            'reduction':'subtract four rendered images per pixel on the shared non-HUD mask before median',
            'global_zero_source_numerical_oracle':'SEPARATE_BIT_EXACT_ZERO_GPU_TEST_UNCHANGED'}


def load_sealed_pair_result(result,root):
    from gi_visual_receipt import load_receipt
    require(result.get('evidence_level')=='SEALED_MATCHED_PRODUCT_IMAGES', 'unsealed control image pair')
    declared=result.get('sealed_runs')
    require(isinstance(declared,dict) and set(declared)=={'on','off'}, 'explicit sealed arm provenance required')
    runs={}
    for arm in ('on','off'):
        info=declared[arm];path=Path(info['path'])
        require(path.is_absolute() and hashlib.sha256(path.read_bytes()).hexdigest()==info['sha256'],
                'sealed control run changed')
        runs[arm]=load_receipt(path,root)
        require(runs[arm]['arm']==arm, 'sealed control arm differs')
    a,b=runs['on'],runs['off']
    for key in ('reflector','source','component','quality_profile_sha256','route'):
        require(a[key]==b[key], 'control arm identity changed: '+key)
    for key in ('source_sha256','artifact_sha256','fixture_sha256','route_sha256'):
        require(a['metadata'][key]==b['metadata'][key], 'control source/artifact/profile changed: '+key)
    actual_identity={key:a['metadata'][key] for key in ('source_sha256','artifact_sha256','fixture_sha256','route_sha256')}
    actual_identity['quality_profile_sha256']=a['quality_profile_sha256']
    require(result.get('pair_identity')==actual_identity, 'declared control identity differs from actual sealed runs')
    proof=a.get('gpu_source_proof')
    require(isinstance(proof,dict) and proof.get('source_scope')==('NAMED_TORCH_ENABLED' if a['source']=='on'
            else 'NAMED_TORCH_DISABLED_WITH_BACKGROUND'), 'control lacks scoped actual GPU source evidence')
    control='source-off' if a['source']=='off' else a['reflector']
    require(control==result['control'] and a['component']=='none', 'unknown physical control or diagnostic image')
    index=result.get('capture_index');require(type(index) is int and 1<=index<=4, 'control capture index missing')
    ac,bc=a['captures'][index-1],b['captures'][index-1]
    am,av,_=load_capture(Path(ac['image']['path']));bm,bv,_=load_capture(Path(bc['image']['path']))
    with Image.open(ac['png']['path']) as ap, Image.open(bc['png']['path']) as bp:
        actual=compare(am,av,bm,bv,ap,bp,control)
        pixels,png=masked_pair_deltas(am,av,bv,ap,bp)
    for key,value in actual.items():require(result.get(key)==value, 'control report does not match sealed pixels: '+key)
    return {'runs':runs,'meta':am,'summary':actual,'linear_delta':pixels,'png_delta':png}


def make_preview(on_png, off_png, output):
    width = 960; height = round(width * on_png.height / on_png.width)
    canvas = Image.new('RGB', (width * 2, height + 52), '#171717')
    draw = ImageDraw.Draw(canvas)
    try:
        font = ImageFont.truetype('/System/Library/Fonts/Supplemental/Arial.ttf', 28)
    except OSError:
        font = ImageFont.load_default()
    for index, (label, picture) in enumerate([('GI Off', off_png), ('GI On', on_png)]):
        draw.text((index * width + 22, 12), label, fill='white', font=font)
        canvas.paste(picture.convert('RGB').resize((width, height), Image.Resampling.LANCZOS),
                     (index * width, 52))
    canvas.save(output)


def compare_controls(results, root=None):
    red, green, black, source_off = results
    require([r['control'] for r in results] == ['red', 'green', 'black', 'source-off'],
            'red, green, black and source-off controls required in order')
    require(all(r['evidence_level'] == 'SEALED_MATCHED_PRODUCT_IMAGES' for r in results),
            'all controls require sealed matched product images')
    require(all(r['pair_identity'] == red['pair_identity'] and r['rendered_frame'] == red['rendered_frame']
                and r['roi'] == red['roi'] for r in results), 'controls do not share one artifact/profile/pose')
    require(red['status'] == 'PASS_VISIBLE_RED_BOUNCE', 'positive red result did not pass')
    pairs=[load_sealed_pair_result(r,root) for r in results]
    require(len(pairs)==4, 'all four physical pairs required')
    red_pair,background_pair=pairs[0],pairs[3]
    for pair in pairs:
        for key in ('cameraX','cameraY','cameraZ','cameraYaw','cameraPitch','renderedFrame'):
            require(pair['meta']['identity'][key]==red_pair['meta']['identity'][key], 'material controls change the captured camera/frame')
    require(red_pair['runs']['on']['reflector']==background_pair['runs']['on']['reflector']=='red',
            'named source background changes reflector material')
    for key in ('width','height','crop_x','crop_y','scene_width','scene_height','linear_decode'):
        require(red_pair['meta'][key]==background_pair['meta'][key], 'source controls have different capture geometry/encoding')
    for key in ('cameraX','cameraY','cameraZ','cameraYaw','cameraPitch','renderedFrame'):
        require(red_pair['meta']['identity'][key]==background_pair['meta']['identity'][key], 'source controls change camera/frame')
    attribution=named_source_metrics(red_pair['linear_delta'],background_pair['linear_delta'],
                                     red_pair['png_delta'],background_pair['png_delta'])
    rr, gg, bb, ss = [np.asarray(r['linear_median_delta_rgb']) for r in results]
    red_ratio = rr[1] / max(rr[0], 1e-12)
    green_ratio = gg[1] / max(gg[0], 1e-12)
    checks = {'red_positive': True,
              'green_spectrum_changes': bool(gg[1] > 0 and green_ratio >= red_ratio * 2),
              'black_reflection_is_lower': bool(np.max(bb) <= rr[0] * .25),
              **attribution['checks']}
    return {'status': 'PASS_PHYSICAL_IMAGE_CONTROLS' if all(checks.values()) else 'FAIL_PHYSICAL_IMAGE_CONTROLS',
            'checks': checks, 'red_green_over_red': float(red_ratio),
            'green_green_over_red': float(green_ratio), 'pair_identity': red['pair_identity'],
            'named_source': attribution,
            'material_scope': 'green/black each use their own matched GI pair; no subtraction of red background',
            'background_gpu_field': background_pair['runs']['on'].get('gpu_source_proof'),
            'criteria': 'green G/R >=2x; black <=25% red; pixelwise named torch >=99%, background absoluteR <=1%, sourceOFF PNG p95 <=1byte' }


def self_test():
    base = {'schema': 'metallum-gi-image-probe-v1', 'raw_format': 'RGBA16_FLOAT',
            'width': 128, 'height': 128, 'crop_x': 0, 'crop_y': 0,
            'scene_width': 128, 'scene_height': 128, 'linear_decode': 'test',
            'identity': {'renderedFrame': 570, 'cameraX': 1., 'cameraY': 2., 'cameraZ': 3.,
                         'cameraYaw': 90., 'cameraPitch': 0., 'fieldIdentity':
                         {'component': 'none', 'gi_enabled': True, 'ready_mask': 7,
                          'latest_exact_mask_nonzero': True, 'device_generation': 1,
                          'field_generation': 4, 'source_tick': 12,
                          'latest_terrain_field_generation': 4, 'latest_terrain_source_tick': 12,
                          'latest_terrain_ready_mask': 7, 'latest_terrain_visible_mask': 7,
                          'latest_terrain_submit': 29}}, 'renderer_submit': 30}
    off_meta = json.loads(json.dumps(base)); off_meta['identity']['fieldIdentity']['gi_enabled'] = False
    off = np.zeros((128, 128, 4), dtype=np.float32); on = off.copy(); on[:, :, 0] = .01
    a = Image.new('RGB', (128, 128), (24, 20, 20)); b = Image.new('RGB', (128, 128), (20, 20, 20))
    require(compare(base, on, off_meta, off, a, b)['status'].startswith('PASS'), 'positive image rejected')
    require(compare(base, off, off_meta, off, a, b)['status'].startswith('FAIL'), 'PNG-only false pass')
    require(compare(base, on, off_meta, off, b, b)['status'].startswith('FAIL'), 'field-only false pass')
    hud_only = b.copy(); ImageDraw.Draw(hud_only).rectangle((42, 42, 85, 85), fill=(255, 0, 0))
    require(compare(base, on, off_meta, off, hud_only, b)['status'].startswith('FAIL'), 'crosshair/UI false pass')
    stale = json.loads(json.dumps(base)); stale['identity']['fieldIdentity']['latest_terrain_source_tick'] = 11
    try:
        compare(stale, on, off_meta, off, a, b)
    except ValueError:
        pass
    else:
        raise AssertionError('stale field tuple accepted')
    with tempfile.TemporaryDirectory() as directory:
        directory = Path(directory)
        probe = json.loads(json.dumps(base)); probe.update(
            raw_file='raw.bin', linear_file='linear.bin', linear_decode='metallum_hdr_decode_encoding_2')
        probe['identity']['sourceEncoding'] = 2
        half = on.astype('<f2'); decoded = half.astype('<f4')
        half.tofile(directory / 'raw.bin'); decoded.tofile(directory / 'linear.bin')
        (directory / 'image.json').write_text(json.dumps(probe))
        load_capture(directory / 'image.json')
        decoded[:, :, 0] += .01; decoded.tofile(directory / 'linear.bin')
        try:
            load_capture(directory / 'image.json')
        except ValueError:
            pass
        else:
            raise AssertionError('tampered linear derivative accepted')
    d=np.tile([.01,.0002,.00002],(9,1)).astype(np.float64)
    bg=np.tile([.00001,.000002,.000006],(9,1)).astype(np.float64)
    dp=np.tile([12.,0.,0.],(9,1));bp=np.zeros_like(dp)
    good=named_source_metrics(d,bg,dp,bp)
    require(all(good['checks'].values()), 'small physical background rejected')
    high=bg.copy();high[:,0]=.000101
    require(not all(named_source_metrics(d,high,dp,bp)['checks'].values()), '1.01% background accepted')
    wrong_png=bp.copy();wrong_png[:,0]=2
    require(not all(named_source_metrics(d,bg,dp,wrong_png)['checks'].values()), 'sourceOFF PNG drift accepted')
    # Median subtraction is deliberately tested against a case where it gives a different result.
    varied=np.array([[.01,0,0],[.02,0,0],[.03,0,0]])
    background=np.array([[.009,0,0],[.001,0,0],[.03,0,0]])
    measured=named_source_metrics(varied,background,dp[:3],bp[:3])
    require(measured['named_torch_linear_median_rgb'][0]==float(np.median((varied-background)[:,0]))            and measured['named_torch_linear_median_rgb'][0] != float(np.median(varied[:,0])-np.median(background[:,0])),            'four-way oracle used median-of-medians')
    for bad in (np.full_like(bg,np.nan),bg[:2]):
        try:named_source_metrics(d,bad,dp,bp)
        except ValueError:pass
        else:raise AssertionError('nonfinite/unmatched four-way pixels accepted')
    with tempfile.TemporaryDirectory() as directory:
        path=Path(directory)/'sealed.json';path.write_text('{}')
        forged={'evidence_level':'SEALED_MATCHED_PRODUCT_IMAGES',
                'sealed_runs':{'on':{'path':str(path),'sha256':'0'*64},'off':{'path':str(path),'sha256':'0'*64}}}
        try:load_sealed_pair_result(forged,Path('.'))
        except ValueError:pass
        else:raise AssertionError('tampered control run receipt accepted')
    unknown={'evidence_level':'SEALED_MATCHED_PRODUCT_IMAGES','sealed_runs':{'on':{},'unknown':{}}}
    try:load_sealed_pair_result(unknown,Path('.'))
    except ValueError:pass
    else:raise AssertionError('unknown physical arm accepted')
    wrong_geometry=json.loads(json.dumps(base));wrong_geometry['crop_x']=1
    try:compare(wrong_geometry,on,off_meta,off,a,b)
    except ValueError:pass
    else:raise AssertionError('mismatched physical crop accepted')
    try:load_sealed_pair_result({'evidence_level':'PIXEL_SCREEN_UNSEALED'},Path('.'))
    except ValueError:pass
    else:raise AssertionError('unsealed physical control accepted')
    off_meta['identity']['cameraX'] = 2.
    try:
        compare(base, on, off_meta, off, a, b)
    except ValueError:
        return
    raise AssertionError('unmatched camera accepted')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--self-test', action='store_true')
    parser.add_argument('--on', type=Path); parser.add_argument('--off', type=Path)
    parser.add_argument('--on-png', type=Path); parser.add_argument('--off-png', type=Path)
    parser.add_argument('--output', type=Path); parser.add_argument('--preview', type=Path)
    parser.add_argument('--on-run', type=Path); parser.add_argument('--off-run', type=Path)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument('--index', type=int, choices=range(1, 5), default=1)
    parser.add_argument('--control', choices=['red', 'green', 'black', 'source-off'], default='red')
    parser.add_argument('--controls', type=Path, nargs=4, metavar=('RED', 'GREEN', 'BLACK', 'SOURCE_OFF'))
    args = parser.parse_args()
    if args.self_test:
        self_test(); print('GI visual image report self-test passed'); return
    if args.controls:
        require(args.output, 'control report output required')
        result = compare_controls([json.loads(path.read_text()) for path in args.controls], args.root)
        result['inputs_sha256'] = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in args.controls}
        args.output.write_text(json.dumps(result, indent=2) + '\n'); print(json.dumps(result, indent=2))
        if result['status'].startswith('FAIL'): raise SystemExit(1)
        return
    sealed = False
    if args.on_run or args.off_run:
        require(args.on_run and args.off_run, 'both sealed arm receipts required')
        from gi_visual_receipt import load_receipt
        arm_a = load_receipt(args.on_run, args.root); arm_b = load_receipt(args.off_run, args.root)
        require(arm_a['arm'] == 'on' and arm_b['arm'] == 'off', 'wrong sealed ON/OFF arms')
        for key in ['reflector', 'source', 'component', 'quality_profile_sha256', 'route']:
            require(arm_a[key] == arm_b[key], 'sealed arms differ: ' + key)
        for key in ['source_sha256', 'artifact_sha256', 'fixture_sha256', 'route_sha256']:
            require(arm_a['metadata'][key] == arm_b['metadata'][key], 'sealed arm identities differ: ' + key)
        require(arm_a['component'] == 'none', 'component images cannot pass product acceptance')
        expected_control = 'source-off' if arm_a['source'] == 'off' else arm_a['reflector']
        require(args.control == expected_control, 'declared control differs from sealed physical variant')
        a_capture = arm_a['captures'][args.index - 1]; b_capture = arm_b['captures'][args.index - 1]
        require(a_capture['index'] == b_capture['index'] == args.index, 'sealed capture index differs')
        for key, capture in [('on', a_capture), ('off', b_capture)]:
            for suffix, payload in [('', 'image'), ('_png', 'png')]:
                declared = getattr(args, key + suffix)
                actual = Path(capture[payload]['path'])
                require(declared is None or declared.resolve() == actual, 'capture argument differs from sealed receipt')
                setattr(args, key + suffix, actual)
        sealed = True
    require(all([args.on, args.off, args.on_png, args.off_png, args.output]), 'all capture inputs required')
    a, aa, abin = load_capture(args.on); b, bb, bbin = load_capture(args.off)
    with Image.open(args.on_png) as on_png, Image.open(args.off_png) as off_png:
        result = compare(a, aa, b, bb, on_png, off_png, args.control)
        if args.preview:
            make_preview(on_png, off_png, args.preview)
    result['inputs_sha256'] = {str(p): hashlib.sha256(p.read_bytes()).hexdigest()
                              for p in [args.on, args.off, abin, bbin, args.on_png, args.off_png]}
    result['evidence_level'] = 'SEALED_MATCHED_PRODUCT_IMAGES' if sealed else 'PIXEL_SCREEN_UNSEALED'
    if sealed:
        result['capture_index'] = args.index
        result['sealed_runs'] = {arm: {'path': str(path.resolve()), 'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}
                                 for arm,path in (('on',args.on_run),('off',args.off_run))}
        result['run_receipts_sha256'] = {str(p): hashlib.sha256(p.read_bytes()).hexdigest()
                                        for p in [args.on_run, args.off_run]}
        result['pair_identity'] = {key: arm_a['metadata'][key] for key in
                                   ['source_sha256', 'artifact_sha256', 'fixture_sha256', 'route_sha256']}
        result['pair_identity']['quality_profile_sha256'] = arm_a['quality_profile_sha256']
    args.output.write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps(result, indent=2))
    if result['status'].startswith('FAIL'):
        raise SystemExit(1)


if __name__ == '__main__':
    main()
