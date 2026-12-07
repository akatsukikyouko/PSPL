// The array order is PICO's BlendShapeIndex, not ARKit's display order.
export const arkitNamesByPicoIndex = Object.freeze([
  'eyeLookDownLeft', 'noseSneerLeft', 'eyeLookInLeft', 'browInnerUp',
  'browDownRight', 'mouthClose', 'mouthLowerDownRight', 'jawOpen',
  'mouthUpperUpRight', 'mouthShrugUpper', 'mouthFunnel', 'eyeLookInRight',
  'eyeLookDownRight', 'noseSneerRight', 'mouthRollUpper', 'jawRight',
  'browDownLeft', 'mouthShrugLower', 'mouthRollLower', 'mouthSmileLeft',
  'mouthPressLeft', 'mouthSmileRight', 'mouthPressRight', 'mouthDimpleRight',
  'mouthLeft', 'jawForward', 'eyeSquintLeft', 'mouthFrownLeft',
  'eyeBlinkLeft', 'cheekSquintLeft', 'browOuterUpLeft', 'eyeLookUpLeft',
  'jawLeft', 'mouthStretchLeft', 'mouthPucker', 'eyeLookUpRight',
  'browOuterUpRight', 'cheekSquintRight', 'eyeBlinkRight', 'mouthUpperUpLeft',
  'mouthFrownRight', 'eyeSquintRight', 'mouthStretchRight', 'cheekPuff',
  'eyeLookOutLeft', 'eyeLookOutRight', 'eyeWideRight', 'eyeWideLeft',
  'mouthRight', 'mouthDimpleLeft', 'mouthLowerDownLeft', 'tongueOut',
]);

export function toArkit(picoWeights) {
  if (!picoWeights || (picoWeights.length !== 52 && picoWeights.length !== 72)) {
    throw new RangeError('Expected 52 expression weights or the full 72-value PICO frame.');
  }
  return Object.fromEntries(arkitNamesByPicoIndex.map((name, index) => {
    const value = picoWeights[index];
    if (!Number.isFinite(value)) throw new TypeError(`Invalid PICO weight at index ${index}.`);
    return [name, Math.max(0, Math.min(1, value))];
  }));
}

export function createPicoDemoFrame(seconds) {
  const pulse = (period, offset, width) => {
    const phase = ((seconds + offset) % period + period) % period;
    return Math.max(0, 1 - Math.abs(phase - period / 2) / width);
  };
  const weights = new Float32Array(72);
  weights[7] = 0.12 + 0.37 * Math.sin(seconds * 2.2 + 0.4) ** 2;
  weights[19] = 0.2 + 0.22 * Math.sin(seconds * 0.86 + 0.65) ** 2;
  weights[21] = weights[19] * 0.92;
  weights[28] = pulse(3.2, 1.1, 0.15);
  weights[38] = pulse(3.2, 1.12, 0.15);
  weights[3] = 0.16 + 0.25 * Math.sin(seconds * 1.1 + 0.8) ** 2;
  return weights;
}

export function createVtsPreview(shapes, head) {
  const parameters = {
    EyeOpenLeft: 1 - shapes.eyeBlinkLeft,
    EyeOpenRight: 1 - shapes.eyeBlinkRight,
    MouthOpen: shapes.jawOpen,
    MouthSmile: (shapes.mouthSmileLeft + shapes.mouthSmileRight) / 2,
  };
  if (head) {
    const [x, y, z, w] = head.rotation;
    const degrees = 180 / Math.PI;
    const limit = (value, range) => Math.max(-range, Math.min(range, value));
    parameters.FaceAngleX = limit(-Math.asin(limit(2 * (w * y - z * x), 1)) * degrees, 30);
    parameters.FaceAngleY = limit(Math.atan2(2 * (w * x + y * z), 1 - 2 * (x * x + y * y)) * degrees, 30);
    parameters.FaceAngleZ = limit(Math.atan2(2 * (w * z + x * y), 1 - 2 * (y * y + z * z)) * degrees, 30);
    for (const [i, axis] of ['X', 'Y', 'Z'].entries()) {
      parameters[`FacePosition${axis}`] = limit(head.position[i] * 50, 10);
    }
  }
  return {
    apiName: 'VTubeStudioPublicAPI',
    apiVersion: '1.0',
    messageType: 'InjectParameterDataRequest',
    data: {
      faceFound: true,
      mode: 'set',
      parameterValues: Object.entries(parameters).map(([id, value]) => ({ id, value })),
    },
  };
}

export function createVmcPreview(shapes, version) {
  if (!['0.x', '1.0', 'arkit'].includes(version)) throw new RangeError('Choose VRM 0.x, 1.0, or ARKit.');
  const names = version === 'arkit' ? arkitNamesByPicoIndex
    : version === '0.x' ? ['Blink_L', 'Blink_R', 'A', 'Joy', 'Blink'] : ['blinkLeft', 'blinkRight', 'aa', 'happy', 'blink'];
  const weights = version === 'arkit' ? names.map((name) => shapes[name]) : [
    shapes.eyeBlinkLeft, shapes.eyeBlinkRight, shapes.jawOpen,
    Math.min(shapes.mouthSmileLeft, shapes.mouthSmileRight),
    Math.min(shapes.eyeBlinkLeft, shapes.eyeBlinkRight),
  ];
  return [
    ...names.map((name, index) => ({ address: '/VMC/Ext/Blend/Val', args: [name, weights[index]] })),
    { address: '/VMC/Ext/Blend/Apply', args: [] },
  ];
}
