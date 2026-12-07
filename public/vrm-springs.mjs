import { Quaternion } from 'three';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';
import { VRMSpringBoneLoaderPlugin } from '@pixiv/three-vrm';
import { createVrmSpringClock } from './vrm-spring-clock.mjs';
import { createVrmSpringPose } from './vrm-spring-pose.mjs';

export async function loadSpringRig(model, legacy) {
  const loader = new GLTFLoader().register((parser) => new VRMSpringBoneLoaderPlugin(parser));
  const { parser, scene, userData } = await loader.parseAsync(JSON.stringify(model), '');
  const nodes = await parser.getDependencies('node');
  const manager = userData.vrmSpringBoneManager;
  const rest = nodes.map((node) => node.quaternion.clone());
  const inverseRest = rest.map((rotation) => rotation.clone().invert());
  const indices = new Map(nodes.map((node, index) => [node, index]));
  const joints = new Map(Array.from(manager?.joints ?? [], ({ bone }) => [indices.get(bone), bone]));
  joints.delete(undefined);
  const rotation = new Quaternion();
  const advanceSprings = createVrmSpringClock((step) => manager.update(step));
  const springPose = createVrmSpringPose(manager?.joints ?? []);
  let primed = false;

  return {
    jointCount: joints.size,
    update(pose, elapsed, yaw) {
      if (!joints.size) return [];
      scene.rotation.y = (legacy ? Math.PI : 0) + yaw * Math.PI / 180;
      for (const [index, delta] of pose) {
        nodes[index].quaternion.copy(rest[index]).multiply(rotation.fromArray(delta)).normalize();
      }
      const reset = !primed || elapsed > 1;
      if (reset) {
        scene.updateMatrixWorld(true);
        manager.reset();
        primed = true;
      }
      advanceSprings(elapsed);
      springPose.update(elapsed, reset);
      return Array.from(joints, ([index, node]) => [
        index, ...rotation.copy(inverseRest[index]).multiply(springPose.rotation(node)).normalize().toArray(),
      ]);
    },
  };
}
