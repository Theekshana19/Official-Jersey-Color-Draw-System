import { Canvas } from '@react-three/fiber';
import { Environment, Lightformer } from '@react-three/drei';
import type { JerseyColour } from '@/domain/jerseyColour';
import { WheelAssembly, type SpinRequest } from './WheelAssembly';

interface WheelSceneProps {
  colours: readonly JerseyColour[];
  spin: SpinRequest | null;
  textureResolution: number;
  onSpinStart?: () => void;
  onSettled?: (finalRotation: number) => void;
}

/**
 * The 3D stage. Deliberately conservative about anything that costs frames on a phone:
 *
 * - `dpr` is capped at 1.5. Rendering a 3× retina buffer triples the fill cost for detail nobody
 *   can see on a wheel this size.
 * - No shadow maps. The depth reads from the metal, the rim highlight and the baked edge band
 *   instead, which cost nothing per frame.
 * - The environment map is baked once (`frames={1}`) from in-scene light shapes rather than loaded
 *   from a CDN, so the metal gets real reflections with no network request.
 */
export function WheelScene({
  colours,
  spin,
  textureResolution,
  onSpinStart,
  onSettled,
}: WheelSceneProps) {
  return (
    <Canvas
      dpr={[1, 1.5]}
      camera={{ position: [0, 0, 4.6], fov: 44 }}
      gl={{ antialias: true, alpha: true, powerPreference: 'high-performance' }}
    >
      <ambientLight intensity={0.42} />
      <directionalLight position={[2.6, 3.4, 4.2]} intensity={1.45} color="#fff3dd" />
      <directionalLight position={[-3.2, -1.6, 2.4]} intensity={0.42} color="#8fb0ff" />
      <pointLight position={[0, 0.4, 2.6]} intensity={9} distance={9} color="#ffd7a2" />

      <Environment resolution={128} frames={1}>
        <Lightformer form="ring" intensity={2.2} position={[0, 0, 5]} scale={7} color="#ffffff" />
        <Lightformer
          form="rect"
          intensity={1.1}
          position={[-4.5, 2.2, 2.5]}
          rotation={[0, Math.PI / 4, 0]}
          scale={[4, 7, 1]}
          color="#ffcf95"
        />
        <Lightformer
          form="rect"
          intensity={0.8}
          position={[4.5, -2.2, 2.5]}
          rotation={[0, -Math.PI / 4, 0]}
          scale={[4, 7, 1]}
          color="#93b6ff"
        />
      </Environment>

      <WheelAssembly
        colours={colours}
        spin={spin}
        textureResolution={textureResolution}
        {...(onSpinStart ? { onSpinStart } : {})}
        {...(onSettled ? { onSettled } : {})}
      />
    </Canvas>
  );
}
