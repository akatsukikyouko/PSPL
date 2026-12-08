import { Quaternion } from 'three';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';
import { VRMNodeConstraintLoaderPlugin, VRMSpringBoneLoaderPlugin } from '@pixiv/three-vrm';
import { createVrmSpringClock } from './vrm-spring-clock.mjs';
import { createVrmSpringPose } from './vrm-spring-pose.mjs';

export async function loadVrmSecondaryRig(model, legacy) {
  const loader = new GLTFLoader()
    .register((parser) => new VRMNodeConstraintLoaderPlugin(parser))
    .register((parser) => new VRMSpringBoneLoaderPlugin(parser));
  const { parser, scene, userData } = await loader.parseAsync(JSON.stringify(model), '');
  const nodes = await parser.getDependencies('node');
  const manager = userData.vrmSpringBoneManager;
  const constraints = userData.vrmNodeConstraintManager;
  const rest = nodes.map((node) => node.quaternion.clone());
  const inverseRest = rest.map((rotation) => rotation.clone().invert());
  const indices = new Map(nodes.map((node, index) => [node, index]));
  const springBones = new Set(Array.from(manager?.joints ?? [], ({ bone }) => bone));
  const destinations = new Set(Array.from(constraints?.constraints ?? [], ({ destination }) => destination));
  const drivenNodes = nodes.filter((node) => springBones.has(node) || destinations.has(node));
  const rotation = new Quaternion();
  const advanceSprings = createVrmSpringClock((step) => manager.update(step));
  const springPose = createVrmSpringPose(manager?.joints ?? []);
  let primed = false;

  return {
    jointCount: drivenNodes.length,
    constraintCount: destinations.size,
    update(pose, elapsed, yaw) {
      if (!drivenNodes.length) return [];
      scene.rotation.y = (legacy ? Math.PI : 0) + yaw * Math.PI / 180;
      for (const [index, delta] of pose) {
        nodes[index].quaternion.copy(rest[index]).multiply(rotation.fromArray(delta)).normalize();
      }
      // Match the full VRM renderer: follow the humanoid, then solve constraints before springs.
      constraints?.update();
      const reset = !primed || elapsed > 1;
      if (reset) {
        scene.updateMatrixWorld(true);
        manager?.reset();
        primed = true;
      }
      if (springBones.size) {
        advanceSprings(elapsed);
        springPose.update(elapsed, reset);
      }
      return drivenNodes.map((node) => {
        const index = indices.get(node);
        const poseRotation = springBones.has(node) ? springPose.rotation(node) : node.quaternion;
        return [index, ...rotation.copy(inverseRest[index]).multiply(poseRotation).normalize().toArray()];
      });
    },
  };
}
