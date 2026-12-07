import { Euler, Quaternion, Vector3 } from 'three';

const fingerNames = ['Thumb', 'Index', 'Middle', 'Ring', 'Little'];
const fingerSegments = ['Proximal', 'Intermediate', 'Distal'];
const thumbSegments = ['Metacarpal', 'Proximal', 'Distal'];
const axis = new Vector3(0, 0, 1);

export function bindWebVrmMotion(humanoid, readMotion, { legacy = false } = {}) {
  if (!humanoid) return undefined;
  const head = humanoid.getNormalizedBoneNode('head');
  const restHead = head?.position.clone();
  const restHeadRotation = head?.quaternion.clone();
  const chest = humanoid.getNormalizedBoneNode('chest') ?? humanoid.getNormalizedBoneNode('spine');
  const restChestRotation = chest?.quaternion.clone();
  const deltaRotation = new Quaternion();
  const targetRotation = new Quaternion();
  const headEuler = new Euler(0, 0, 0, 'ZYX');
  const modelFacing = legacy ? -1 : 1;
  const torsoRotation = new Quaternion();
  const torsoEuler = new Euler(0, 0, 0, 'YXZ');
  // A real spine follows the head: turns with it, leans with it, and pitches much less.
  const torsoYaw = 0.35;
  const torsoRoll = 0.30;
  const torsoPitch = 0.15;
  const hands = ['left', 'right'].map((side) => bindHand(humanoid, side));
  let tracking = false;

  return (elapsed = 1 / 60) => {
    const motion = readMotion();
    if (head) {
      head.position.copy(restHead);
      head.quaternion.copy(restHeadRotation);
      if (motion.head) {
        // The headset looks along -Z, while the front-facing VRM looks along +Z.
        // Convert pitch before accounting for the VRM 0.x scene's extra half-turn.
        targetRotation.fromArray(motion.head.rotation).normalize();
        headEuler.setFromQuaternion(targetRotation);
        headEuler.set(-modelFacing * headEuler.x, headEuler.y, -modelFacing * headEuler.z);
        targetRotation.setFromEuler(headEuler);
        if (tracking) deltaRotation.slerp(targetRotation, 1 - Math.exp(-elapsed / 0.045));
        else deltaRotation.copy(targetRotation);
        tracking = true;
        head.quaternion.premultiply(deltaRotation);
        // A real spine follows the head a little; mirroring a fraction of the same delta keeps
        // the silhouette from looking like a floating head when the wearer turns or tilts.
        if (chest) {
          torsoEuler.setFromQuaternion(deltaRotation, 'YXZ');
          torsoEuler.x *= torsoPitch;
          torsoEuler.y *= torsoYaw;
          torsoEuler.z *= torsoRoll;
          torsoRotation.setFromEuler(torsoEuler);
          chest.quaternion.copy(restChestRotation).premultiply(torsoRotation);
        }
      } else tracking = false;
    }
    if (chest && !motion.head) chest.quaternion.copy(restChestRotation);
    hands.forEach(({ side, apply }) => apply(motion.hands?.[side]));
  };
}

function bindHand(humanoid, side) {
  const upper = humanoid.getNormalizedBoneNode(`${side}UpperArm`);
  const lower = humanoid.getNormalizedBoneNode(`${side}LowerArm`);
  const wrist = humanoid.getNormalizedBoneNode(`${side}Hand`);
  const restDirection = lower?.position.clone().normalize();
  const restArm = upper?.quaternion.clone();
  const restWrist = wrist?.quaternion.clone();
  const direction = new Vector3();
  const incomingRotation = new Quaternion();
  const fingers = fingerNames.flatMap((finger) => {
    const segments = finger === 'Thumb' ? thumbSegments : fingerSegments;
    return segments.flatMap((segment, index) => {
      const node = humanoid.getNormalizedBoneNode(side + finger + segment);
      const joint = (name) => `${finger.toUpperCase()}_${name.toUpperCase()}`;
      if (!node) return [];
      return [{
        node, rest: node.quaternion.clone(), current: joint(segment),
        previous: index === 0 ? 'WRIST' : joint(segments[index - 1]),
        next: joint(segments[index + 1] ?? 'Tip'),
      }];
    });
  });
  const first = new Vector3();
  const second = new Vector3();
  const jointPoint = new Vector3();

  return {
    side,
    apply(hand) {
      const joints = hand?.joints;
      if (upper && restDirection) {
        upper.quaternion.copy(restArm);
        if (joints?.WRIST) {
          direction.fromArray(joints.WRIST);
          direction.x -= side === 'left' ? .16 : -.16;
          direction.y += .22;
          if (direction.lengthSq() > .000001) {
            upper.quaternion.multiply(incomingRotation.setFromUnitVectors(restDirection, direction.normalize()));
          }
        }
      }
      if (wrist) {
        wrist.quaternion.copy(restWrist);
        if (hand?.wristRotation) wrist.quaternion.multiply(incomingRotation.fromArray(hand.wristRotation).normalize());
      }
      for (const { node, rest, current, previous, next } of fingers) {
        node.quaternion.copy(rest);
        if (!(joints?.[previous] && joints?.[current] && joints?.[next])) continue;
        jointPoint.fromArray(joints[current]);
        first.fromArray(joints[previous]).negate().add(jointPoint);
        second.fromArray(joints[next]).sub(jointPoint);
        if (first.lengthSq() > 0 && second.lengthSq() > 0) {
          const bend = Math.min(1.5, first.angleTo(second)) * (side === 'left' ? -1 : 1);
          node.quaternion.multiply(incomingRotation.setFromAxisAngle(axis, bend));
        }
      }
    },
  };
}
