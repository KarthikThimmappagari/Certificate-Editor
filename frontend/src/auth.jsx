import { createContext, useCallback, useContext, useEffect, useState } from 'react';
import { authApi } from './api.js';

const AuthContext = createContext(null);

export function AuthProvider({ children }) {
  const [state, setState] = useState({ loading: true, user: null, workspaces: [] });

  const refresh = useCallback(async () => {
    try {
      const me = await authApi.me();
      setState({ loading: false, user: me.user, workspaces: me.workspaces || [] });
      return me;
    } catch {
      setState({ loading: false, user: null, workspaces: [] });
      return null;
    }
  }, []);

  useEffect(() => {
    refresh();
    const onOut = () => setState((s) => (s.user ? { loading: false, user: null, workspaces: [] } : s));
    window.addEventListener('ce:signed-out', onOut);
    return () => window.removeEventListener('ce:signed-out', onOut);
  }, [refresh]);

  const signedIn = useCallback((me) => setState({ loading: false, user: me.user, workspaces: me.workspaces || [] }), []);
  const signOut = useCallback(async () => {
    try { await authApi.logout(); } catch { /* already signed out */ }
    setState({ loading: false, user: null, workspaces: [] });
  }, []);

  return <AuthContext.Provider value={{ ...state, refresh, signedIn, signOut }}>{children}</AuthContext.Provider>;
}

export const useAuth = () => useContext(AuthContext);
