const responseTime = 0.055;

export function createVrmSpringPose(joints) {
  const poses = new Map();
  for (const { bone } of joints) {
    if (!poses.has(bone)) {
      poses.set(bone, { solved: bone.quaternion.clone(), visible: bone.quaternion.clone() });
    }
  }

  return {
    update(elapsed, reset = false) {
      const blend = reset ? 1 : -Math.expm1(-Math.max(0, elapsed) / responseTime);
      for (const [bone, { solved, visible }] of poses) {
        solved.copy(bone.quaternion);
        visible.slerp(solved, blend);
      }
    },
    rotation(bone) {
      return poses.get(bone).visible;
    },
    render(draw) {
      for (const [bone, { visible }] of poses) {
        bone.quaternion.copy(visible);
        bone.updateMatrix();
      }
      try {
        draw();
      } finally {
        // Only the rendered pose is filtered. The next spring step uses the solver's own state.
        for (const [bone, { solved }] of poses) {
          bone.quaternion.copy(solved);
          bone.updateMatrix();
        }
      }
    },
  };
}
