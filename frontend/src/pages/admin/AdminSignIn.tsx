import { useState } from 'react';
import { useAdminSession } from '@/app/adminSession';
import { Masthead, Panel } from '@/components/ui/Primitives';

/**
 * Sign-in for the control centre.
 *
 * The credential is held in memory for the life of the tab and never written to storage — see
 * `adminSession.ts`. That means a refresh asks again, which is the right trade for a laptop sitting on a
 * table at a public event.
 *
 * There is no validation of the credential here. It is simply attached to the next admin request, and the
 * server decides; a wrong password shows up as an authorisation error on the dashboard rather than being
 * guessed at locally.
 */
export function AdminSignIn() {
  const { signIn } = useAdminSession();
  const [username, setUsername] = useState('admin');
  const [password, setPassword] = useState('');

  return (
    <div className="signin">
      <Masthead caption="Official Jersey Colour Draw" />

      <Panel title="Control centre sign-in">
        <form
          className="signin__form"
          onSubmit={(event) => {
            event.preventDefault();
            if (!password) return;
            signIn({ username, password });
          }}
        >
          <label className="field">
            <span className="field__label">Administrator</span>
            <input
              className="input"
              value={username}
              onChange={(event) => setUsername(event.target.value)}
              autoComplete="username"
              required
            />
          </label>

          <label className="field">
            <span className="field__label">Password</span>
            <input
              className="input"
              type="password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              autoComplete="current-password"
              required
            />
          </label>

          <button type="submit" className="button button--primary" disabled={!password}>
            Sign in
          </button>
        </form>

        <p className="panel__note">
          Held in this browser tab only, never saved. You will be asked again after a refresh.
        </p>
      </Panel>
    </div>
  );
}
