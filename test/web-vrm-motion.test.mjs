import assert from 'node:assert/strict';
import { test } from 'node:test';
import { Euler, Object3D, Quaternion, Vector3 } from 'three';
import { bindVrmEyes } from '../public/models.mjs';
import { createVrmSpringClock } from '../public/vrm-spring-clock.mjs';
import { createVrmSpringPose } from '../public/vrm-spring-pose.mjs';
import { bindWebVrmMotion } from '../public/web-vrm-motion.mjs';

test('VRM head tracking preserves the neck-to-head offset when the headset translates', () => {
  const head = new Object3D();
  head.position.set(0, 0.11, 0.02);
  const rest = head.position.clone();
  const rotation = new Quaternion().setFromAxisAngle(new Vector3(0, 1, 0), 0.45);
  const humanoid = { getNormalizedBoneNode: (name) => name === 'head' ? head : null };
  const update = bindWebVrmMotion(humanoid, () => ({
    head: { position: [0.08, 0.1, -0.06], rotation: rotation.toArray() },
  }));

  update();
  assert.ok(head.position.equals(rest));
  assert.ok(head.quaternion.angleTo(rotation) < 0.000001);
});

test('web VRM looks down and up with the headset while keeping yaw and roll in both VRM versions', () => {
  const forward = new Vector3(0, 0, 1);
  const up = new Vector3(0, 1, 0);
  const legacyTurn = new Quaternion().setFromAxisAngle(up, Math.PI);
  const neutral = new Quaternion();
  for (const legacy of [false, true]) {
    const head = new Object3D();
    const chest = new Object3D();
    const humanoid = { getNormalizedBoneNode: (name) => ({ head, chest })[name] };
    let motion;
    const update = bindWebVrmMotion(humanoid, () => motion, { legacy });
    const settle = () => { for (let i = 0; i < 60; i += 1) update(); };
    const screenRotation = () => legacy
      ? head.quaternion.clone().premultiply(legacyTurn).multiply(legacyTurn.clone().invert())
      : head.quaternion.clone();

    motion = { head: { rotation: new Quaternion().setFromAxisAngle(up, 0.4).toArray() } };
    update();
    assert.ok(forward.clone().applyQuaternion(screenRotation()).x > 0);
    motion.head.rotation = new Quaternion().setFromAxisAngle(up, -0.4).toArray();
    settle();
    assert.ok(forward.clone().applyQuaternion(screenRotation()).x < 0);

    const right = new Vector3(1, 0, 0);
    // The headset faces -Z: a negative X rotation points it down.
    motion.head.rotation = new Quaternion().setFromAxisAngle(right, -0.3).toArray();
    settle();
    assert.ok(forward.clone().applyQuaternion(screenRotation()).y < 0);
    motion.head.rotation = new Quaternion().setFromAxisAngle(right, 0.3).toArray();
    settle();
    assert.ok(forward.clone().applyQuaternion(screenRotation()).y > 0);

    motion.head.rotation = new Quaternion().setFromAxisAngle(forward, 0.2).toArray();
    settle();
    assert.ok(up.clone().applyQuaternion(screenRotation()).x > 0);

    motion.head.rotation = new Quaternion().setFromEuler(new Euler(0.3, 0.4, 0.2, 'ZYX')).toArray();
    settle();
    const expected = new Quaternion().setFromEuler(new Euler(-0.3, 0.4, -0.2, 'ZYX'));
    assert.ok(screenRotation().angleTo(expected) < 0.000001);

    motion = {};
    update();
    assert.ok(head.quaternion.angleTo(neutral) < 0.000001);
    assert.ok(chest.quaternion.angleTo(neutral) < 0.000001);
  }
});

test('VRM head motion smooths tracking updates across frames and keeps the shortest rotation', () => {
  const head = new Object3D();
  const motion = { head: { rotation: [0, 0, 0, 1] } };
  const update = bindWebVrmMotion({ getNormalizedBoneNode: (name) => name === 'head' ? head : null }, () => motion);
  const pitch = new Vector3(1, 0, 0);
  const target = new Quaternion().setFromAxisAngle(pitch, -0.6);
  update();
  motion.head.rotation = new Quaternion().setFromAxisAngle(pitch, 0.6).toArray();
  update();
  const firstDistance = head.quaternion.angleTo(target);
  assert.ok(firstDistance > 0 && firstDistance < 0.6);
  motion.head.rotation = motion.head.rotation.map((value) => -value);
  update();
  assert.ok(head.quaternion.angleTo(target) < firstDistance);
});

test('VRM springs step at a stable rate and bound catch-up after stalls', () => {
  const steps = [];
  const advance = createVrmSpringClock((elapsed) => steps.push(elapsed));
  advance(1 / 120);
  assert.deepEqual(steps, []);
  advance(1 / 120);
  advance(1 / 30);
  assert.deepEqual(steps, Array(3).fill(1 / 60));
  advance(0.5);
  assert.deepEqual(steps, Array(6).fill(1 / 60));
  advance(0);
  assert.equal(steps.length, 6);
});

test('VRM spring presentation softens a sudden rotation and restores the solver pose after drawing', () => {
  const bone = new Object3D();
  bone.matrixAutoUpdate = false;
  const springPose = createVrmSpringPose([{ bone }]);
  const axis = new Vector3(0, 0, 1);
  const neutral = bone.quaternion.clone();
  const target = new Quaternion().setFromAxisAngle(axis, 0.3);
  bone.quaternion.copy(target);
  springPose.update(1 / 60);
  springPose.render(() => {
    const visibleAngle = bone.quaternion.angleTo(neutral);
    assert.ok(visibleAngle > 0 && visibleAngle < 0.1);
    assert.ok(bone.quaternion.angleTo(springPose.rotation(bone)) < 1e-6);
    assert.ok(new Quaternion().setFromRotationMatrix(bone.matrix).angleTo(bone.quaternion) < 1e-6);
  });
  assert.ok(bone.quaternion.angleTo(target) < 1e-6);
  assert.ok(new Quaternion().setFromRotationMatrix(bone.matrix).angleTo(target) < 1e-6);

  springPose.update(1 / 60, true);
  assert.ok(springPose.rotation(bone).angleTo(target) < 1e-6);
});

test('VRM eye morphs keep the headset weights for combined and individual blinks', () => {
  const mesh = {
    morphTargetDictionary: { 'VRM.blink': 0, 'VRM.Blink_L': 1, 'VRM.Blink_R': 2, 'VRM.eyeWideRight': 3 },
    morphTargetInfluences: [0, 0, 0, 0],
  };
  const fallback = { morphTargetInfluences: [0] };
  const expressionMap = {
    blinkLeft: { _binds: [{ primitives: [mesh, fallback], index: 0, weight: 0.5 }] },
  };
  const apply = bindVrmEyes({ traverse: (visit) => visit(mesh) }, { expressionMap },
    ['eyeBlinkLeft', 'eyeBlinkRight', 'eyeWideRight']);

  apply({ eyeBlinkLeft: 0.62, eyeBlinkRight: 0.62, eyeWideRight: 0 });
  assert.deepEqual(mesh.morphTargetInfluences, [0.62, 0.62, 0.62, 0]);
  apply({ eyeBlinkLeft: 0.05, eyeBlinkRight: 0.62, eyeWideRight: 0.2 });
  assert.deepEqual(mesh.morphTargetInfluences, [0.62, 0.05, 0.62, 0.2]);
  assert.deepEqual(fallback.morphTargetInfluences, [0.025]);
  apply({});
  assert.deepEqual(mesh.morphTargetInfluences, [0, 0, 0, 0]);
});
