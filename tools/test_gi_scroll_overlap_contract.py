#!/usr/bin/env python3
"""Bind scroll admission to the physical native volume, without relaxing readiness."""
import argparse
from pathlib import Path
p=argparse.ArgumentParser();p.add_argument('--root',type=Path,default=Path(__file__).resolve().parents[1]);a=p.parse_args()
s=(a.root/'src/main/java/com/metallum/client/gi/live/GiLiveCoordinator.java').read_text()
part=s[s.index('private GiLiveUpdateClass classifyObservation('):s.index('private boolean hasCompatibleReceiverCascade(')]
assert 'if (!hasCompatibleReceiverCascade(field)) return GiLiveUpdateClass.FULL_RESET;' in part
assert part.index('hasCompatibleReceiverCascade(field)') < part.index('boolean originsChanged')
assert 'BRICK_EDGE_CELLS' not in part and 'boundedScroll' not in part
assert 'return GiLiveUpdateClass.SCROLL;' in part
physical=s[s.index('static boolean physicalScrollComponentCompatible('):s.index('/** Environment irradiance changes')]
assert 'delta % cellSize == 0' in physical and 'Math.abs(delta / cellSize) < 32L' in physical
plan=s[s.index('private void computePhysicalScrollPlan('):s.index('private void computeCoalescedMasks(')]
assert plan.index('resetCascadeHistoryMask |= 1 << cascade') < plan.index('scrollExposedMask(')
print('GI scroll overlap contract PASS overlap and alignment checked per cascade')
