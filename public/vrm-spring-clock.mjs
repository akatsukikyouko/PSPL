const springStep = 1 / 60;
const maxSteps = 3;

export function createVrmSpringClock(update) {
  let accumulated = 0;
  return (elapsed) => {
    // Spring-bone drag is applied per step. Screen refresh and dropped frames must
    // not change the step size or cause a long burst of catch-up work.
    accumulated = Math.min(accumulated + Math.max(0, elapsed), springStep * maxSteps);
    while (accumulated + 1e-8 >= springStep) {
      update(springStep);
      accumulated = Math.max(0, accumulated - springStep);
    }
  };
}
