import { writeFile } from 'node:fs/promises';
import * as THREE from 'three';
import { GLTFExporter } from 'three/addons/exporters/GLTFExporter.js';
import { arkitNamesByPicoIndex } from '../public/tracking.mjs';

globalThis.FileReader = class {
  readAsArrayBuffer(blob) {
    blob.arrayBuffer().then((bytes) => { this.result = bytes; this.onloadend(); });
  }
};

const shell = new THREE.MeshBasicMaterial({ color: 0x223357 });
const shadow = new THREE.MeshBasicMaterial({ color: 0x132038 });
const alloy = new THREE.MeshBasicMaterial({ color: 0x7794b8 });
const glass = new THREE.MeshBasicMaterial({ color: 0x0b1627 });
const violet = new THREE.MeshBasicMaterial({ color: 0xc6a5ff });
const aqua = new THREE.MeshBasicMaterial({ color: 0x7bfaff });
const robot = new THREE.Group();
robot.name = 'PSPL_Host';

function mesh(name, geometry, material, position) {
  const part = new THREE.Mesh(geometry, material);
  part.name = name;
  part.position.set(...position);
  robot.add(part);
  return part;
}

function sphere(name, material, position, size, morph) {
  const geometry = new THREE.SphereGeometry(1, 24, 16);
  geometry.scale(...size);
  if (morph) {
    const target = geometry.attributes.position.clone();
    target.name = morph.name;
    for (let i = 0; i < target.count; i++) target.setY(i, target.getY(i) * morph.scale);
    geometry.morphAttributes.position = [target];
  }
  return mesh(name, geometry, material, position);
}

function ring(name, material, position, radius, thickness, arc = Math.PI * 2) {
  return mesh(name, new THREE.TorusGeometry(radius, thickness, 8, 56, arc), material, position);
}

const helmet = mesh('Helmet', new THREE.IcosahedronGeometry(1, 2), shell, [0, 0.045, 0]);
helmet.scale.set(0.193, 0.164, 0.132);
sphere('PewterCowl', alloy, [0, 0.061, 0.039], [0.181, 0.145, 0.109]);
sphere('VisorBezel', aqua, [0, 0.052, 0.093], [0.165, 0.108, 0.064]);
sphere('Visor', glass, [0, 0.053, 0.108], [0.158, 0.1, 0.057]);
sphere('EyeLeft', aqua, [-0.067, 0.075, 0.157], [0.033, 0.021, 0.012], { name: 'eyeBlinkLeft', scale: 0.12 });
sphere('EyeRight', aqua, [0.067, 0.075, 0.157], [0.033, 0.021, 0.012], { name: 'eyeBlinkRight', scale: 0.12 });
sphere('Mouth', violet, [0, 0.009, 0.157], [0.028, 0.0043, 0.011], { name: 'jawOpen', scale: 4.5 });
for (const side of [-1, 1]) {
  const x = 0.179 * side;
  const pod = mesh('Receiver', new THREE.CylinderGeometry(0.046, 0.06, 0.062, 8), shadow, [x, 0.055, -0.003]);
  pod.rotation.z = Math.PI / 2;
  const port = ring('ReceiverLight', violet, [x, 0.055, 0.047], 0.031, 0.004);
  port.scale.set(0.78, 1, 1);
  for (let index = 0; index < 3; index++) {
    const vent = mesh('CheekLight', new THREE.BoxGeometry(0.008, 0.003, 0.003), aqua, [side * (0.12 + index * 0.011), 0.029 - index * 0.007, 0.139 - index * 0.006]);
    vent.rotation.z = side * -0.54;
  }
}
const core = mesh('Thruster', new THREE.CylinderGeometry(0.083, 0.054, 0.044, 8), shadow, [0, -0.131, 0]);
core.rotation.y = Math.PI / 8;
ring('ThrusterLight', aqua, [0, -0.155, 0], 0.058, 0.004).rotation.x = Math.PI / 2;
const outer = ring('OuterOrbit', alloy, [0, 0.004, -0.023], 0.226, 0.004, Math.PI * 1.49);
outer.rotation.set(0.32, -0.34, -0.54);
const glow = ring('OrbitLight', violet, [0, 0.004, -0.018], 0.222, 0.005, Math.PI * 0.71);
glow.rotation.set(0.32, -0.34, 0.35);
const scan = ring('ScanArc', aqua, [0, -0.082, 0.014], 0.201, 0.004, Math.PI * 1.07);
scan.rotation.set(1.1, 0.12, 2.92);

const assets = new URL('../spatial-app/app/src/main/assets/', import.meta.url);
const glb = await new GLTFExporter().parseAsync(robot, { binary: true });
await writeFile(new URL('pspl-host.glb', assets), Buffer.from(glb));
await writeFile(new URL('pico-arkit.json', assets), `${JSON.stringify(arkitNamesByPicoIndex)}\n`);
