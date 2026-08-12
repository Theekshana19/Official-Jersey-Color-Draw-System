import { useEffect, useMemo, useRef } from 'react';
import { useFrame } from '@react-three/fiber';
import * as THREE from 'three';
import type { JerseyColour } from '@/domain/jerseyColour';
import { createWheelFaceTexture } from './wheelFaceTexture';
import { SETTLE_DURATION, settleOffset, spinProgress, targetRotation } from './spinMath';

export const FACE_RADIUS = 1.6;
const BODY_DEPTH = 0.22;
const BEZEL_RADIUS = 1.78;
const HUB_RADIUS = FACE_RADIUS * 0.29;

export interface SpinRequest {
  /** Changing this triggers a new spin; the same value never spins twice. */
  readonly id: number;
  /** Segment to land on = colourNumber − 1. Comes from the backend, never from the client. */
  readonly targetIndex: number;
  readonly extraTurns: number;
  readonly durationSeconds: number;
}

interface WheelAssemblyProps {
  colours: readonly JerseyColour[];
  spin: SpinRequest | null;
  textureResolution: number;
  onSpinStart?: () => void;
  onSettled?: (finalRotation: number) => void;
}

type Phase = 'idle' | 'spinning' | 'settling';

interface Animation {
  phase: Phase;
  startRotation: number;
  targetRotation: number;
  startedAt: number;
  durationSeconds: number;
  stoppedAt: number;
}

export function WheelAssembly({
  colours,
  spin,
  textureResolution,
  onSpinStart,
  onSettled,
}: WheelAssemblyProps) {
  const disc = useRef<THREE.Group>(null);
  const animation = useRef<Animation>({
    phase: 'idle',
    startRotation: 0,
    targetRotation: 0,
    startedAt: 0,
    durationSeconds: 0,
    stoppedAt: 0,
  });

  // Held in refs so useFrame never closes over a stale render's callbacks, and so driving the
  // animation costs zero React re-renders per frame.
  const settledCallback = useRef(onSettled);
  settledCallback.current = onSettled;
  const startCallback = useRef(onSpinStart);
  startCallback.current = onSpinStart;

  const faceTexture = useMemo(
    () => createWheelFaceTexture(colours, textureResolution),
    [colours, textureResolution],
  );
  useEffect(() => () => faceTexture.dispose(), [faceTexture]);

  useEffect(() => {
    if (!spin || !disc.current) return;
    const current = disc.current.rotation.z;
    animation.current = {
      phase: 'spinning',
      startRotation: current,
      targetRotation: targetRotation(spin.targetIndex, colours.length, current, spin.extraTurns),
      startedAt: performance.now() / 1000,
      durationSeconds: spin.durationSeconds,
      stoppedAt: 0,
    };
    startCallback.current?.();
  }, [spin, colours.length]);

  useFrame(() => {
    const group = disc.current;
    if (!group) return;

    const state = animation.current;
    const now = performance.now() / 1000;

    if (state.phase === 'spinning') {
      const t = (now - state.startedAt) / state.durationSeconds;
      if (t >= 1) {
        group.rotation.z = state.targetRotation;
        state.phase = 'settling';
        state.stoppedAt = now;
        return;
      }
      const travel = state.targetRotation - state.startRotation;
      group.rotation.z = state.startRotation + travel * spinProgress(t);
      return;
    }

    if (state.phase === 'settling') {
      const elapsed = now - state.stoppedAt;
      if (elapsed >= SETTLE_DURATION) {
        // Snap back to the exact target: the wobble must not leave a residue.
        group.rotation.z = state.targetRotation;
        state.phase = 'idle';
        settledCallback.current?.(state.targetRotation);
        return;
      }
      group.rotation.z = state.targetRotation + settleOffset(elapsed);
    }
  });

  const studs = useMemo(() => {
    const count = 24;
    return Array.from({ length: count }, (_, index) => {
      const angle = (index / count) * Math.PI * 2;
      return [Math.cos(angle) * BEZEL_RADIUS, Math.sin(angle) * BEZEL_RADIUS] as const;
    });
  }, []);

  return (
    <group>
      {/* Static housing behind everything, so the disc reads as recessed into a machined body. */}
      <mesh position={[0, 0, -BODY_DEPTH * 0.75]}>
        <circleGeometry args={[BEZEL_RADIUS + 0.09, 96]} />
        <meshStandardMaterial color="#0b0c11" metalness={0.55} roughness={0.62} />
      </mesh>

      {/* The rotating disc: everything inside turns, nothing outside does. */}
      <group ref={disc}>
        <mesh rotation={[Math.PI / 2, 0, 0]}>
          <cylinderGeometry args={[FACE_RADIUS, FACE_RADIUS, BODY_DEPTH, 96, 1]} />
          <meshStandardMaterial color="#14151c" metalness={0.88} roughness={0.44} />
        </mesh>

        <mesh position={[0, 0, BODY_DEPTH / 2 + 0.003]}>
          <circleGeometry args={[FACE_RADIUS, 128]} />
          <meshStandardMaterial map={faceTexture} metalness={0.12} roughness={0.52} />
        </mesh>

        <mesh position={[0, 0, BODY_DEPTH / 2]}>
          <torusGeometry args={[FACE_RADIUS, 0.032, 18, 180]} />
          <meshStandardMaterial color="#D9A93A" metalness={1} roughness={0.24} />
        </mesh>
      </group>

      {/* Static bezel and studs. */}
      <mesh>
        <torusGeometry args={[BEZEL_RADIUS, 0.072, 22, 200]} />
        <meshStandardMaterial color="#C89B33" metalness={1} roughness={0.3} />
      </mesh>
      {studs.map(([x, y], index) => (
        <mesh key={index} position={[x, y, 0.062]}>
          <sphereGeometry args={[0.027, 12, 10]} />
          <meshStandardMaterial color="#F0D384" metalness={1} roughness={0.16} />
        </mesh>
      ))}

      {/* Static hub. The SPIN control itself is an HTML button layered over the canvas — it needs
          to be a real focusable, tappable target on a phone, not a raycast against a mesh. */}
      <group position={[0, 0, BODY_DEPTH / 2 + 0.02]}>
        <mesh>
          <circleGeometry args={[HUB_RADIUS, 64]} />
          <meshStandardMaterial color="#0a0b0f" metalness={0.7} roughness={0.38} />
        </mesh>
        <mesh position={[0, 0, 0.004]}>
          <torusGeometry args={[HUB_RADIUS, 0.026, 16, 96]} />
          <meshStandardMaterial color="#D9A93A" metalness={1} roughness={0.2} />
        </mesh>
        <mesh position={[0, 0, 0.006]}>
          <torusGeometry args={[HUB_RADIUS * 0.72, 0.012, 12, 80]} />
          <meshStandardMaterial color="#8C6C1F" metalness={1} roughness={0.34} />
        </mesh>
      </group>

      <Pointer />
    </group>
  );
}

/** Fixed marker at 12 o'clock. Never rotates — it is the reference the landing angle is defined against. */
function Pointer() {
  return (
    <group position={[0, BEZEL_RADIUS + 0.02, 0.2]}>
      <mesh rotation={[0, 0, Math.PI]}>
        <coneGeometry args={[0.09, 0.3, 4]} />
        <meshStandardMaterial color="#EFCB63" metalness={1} roughness={0.16} />
      </mesh>
      <mesh position={[0, 0.17, 0]}>
        <sphereGeometry args={[0.115, 22, 18]} />
        <meshStandardMaterial color="#191a21" metalness={0.75} roughness={0.32} />
      </mesh>
      <mesh position={[0, 0.17, 0.1]}>
        <torusGeometry args={[0.075, 0.016, 12, 48]} />
        <meshStandardMaterial color="#D9A93A" metalness={1} roughness={0.2} />
      </mesh>
    </group>
  );
}
