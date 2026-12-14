import { createContext, ReactNode, useContext, useEffect, useState } from 'react';
import { AuthUser, clearAuth, getStoredUser, getToken, onAuthChange, scheduleRefresh, storeAuth } from './api/client';
import { authApi } from './api/endpoints';

interface AuthCtx {
  user: AuthUser | null;
  login: (login: string, password: string) => Promise<AuthUser>;
  logout: () => void;
}

const Ctx = createContext<AuthCtx>({
  user: null,
  login: async () => {
    throw new Error('no provider');
  },
  logout: () => {},
});

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<AuthUser | null>(() => (getToken() ? getStoredUser() : null));
  useEffect(() => {
    scheduleRefresh();
    return onAuthChange(() => setUser(getToken() ? getStoredUser() : null));
  }, []);
  const login = async (login: string, password: string) => {
    const resp = await authApi.login(login, password);
    if (!resp?.token) throw new Error('Сервер не вернул токен');
    return storeAuth(resp);
  };
  return <Ctx.Provider value={{ user, login, logout: clearAuth }}>{children}</Ctx.Provider>;
}

export function useAuth() {
  return useContext(Ctx);
}

export function hasRole(user: AuthUser | null, roles: string[]): boolean {
  if (!user) return false;
  return user.role === 'ADMIN' || roles.includes(user.role);
}
