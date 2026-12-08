import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Quaternion, Vector3 } from 'three';
import { loadVrmSecondaryRig } from '../public/vrm-springs.mjs';

const constraint = (rule) => ({
  VRMC_node_constraint: { specVersion: '1.0', constraint: rule },
});

test('VRM arm and sleeve helpers follow constrained elbows and wrists on the native pose rig', async () => {
  const rig = await loadVrmSecondaryRig({
    asset: { version: '2.0' },
    scenes: [{ nodes: [0] }],
    extensionsUsed: ['VRMC_node_constraint'],
    nodes: [
      { children: [1, 4, 6, 7] },
      { children: [2] },
      { translation: [1, 0, 0], children: [3] },
      { translation: [1, 0, 0] },
      { children: [5], extensions: constraint({ aim: { aimAxis: 'PositiveX', source: 2 } }) },
      { translation: [1, 0, 0], extensions: constraint({ aim: { aimAxis: 'PositiveX', source: 3 } }) },
      { extensions: constraint({ rotation: { source: 4, weight: 0.5 } }) },
      { extensions: constraint({ roll: { rollAxis: 'Y', source: 3, weight: 0.5 } }) },
    ],
  }, false);
  assert.equal(rig.constraintCount, 4);
  assert.equal(rig.jointCount, 4);

  const x = new Vector3(1, 0, 0);
  const y = new Vector3(0, 1, 0);
  const z = new Vector3(0, 0, 1);
  const lowerArm = new Quaternion().setFromAxisAngle(z, -Math.PI / 3);
  const roll = new Quaternion().setFromAxisAngle(y, Math.PI / 6);
  const close = (a, b) => assert.ok(a.angleTo(b) < 1e-6);
  const deltas = new Map(rig.update([[1, lowerArm.toArray()], [3, roll.toArray()]], 1 / 60, 0)
    .map(([index, ...rotation]) => [index, new Quaternion().fromArray(rotation)]));
  assert.ok(x.clone().applyQuaternion(deltas.get(4)).distanceTo(x.clone().applyQuaternion(lowerArm)) < 1e-6);
  close(deltas.get(5), new Quaternion());
  close(deltas.get(6), new Quaternion().setFromAxisAngle(z, -Math.PI / 6));
  close(deltas.get(7), new Quaternion().setFromAxisAngle(y, Math.PI / 12));
});
