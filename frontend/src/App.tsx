import { lazy, ReactNode, Suspense } from 'react';
import { Navigate, Route, Routes, useLocation } from 'react-router-dom';
import { Result, Spin } from 'antd';
import { hasRole, useAuth } from './auth';
import { ROLE_HOME } from './utils/format';
import AppLayout from './components/AppLayout';
import LoginPage from './pages/LoginPage';
import { CLASSIC_ENGINEER_PATH, ENGINEER_UI } from './featureFlags';

const OperatorPage = lazy(() => import('./pages/OperatorPage'));
const LabPage = lazy(() => import('./pages/lab/LabPage'));
const EngineerPage = lazy(() => import('./pages/engineer/EngineerPage'));
const ClassicEngineerPage = lazy(() => import('./pages/engineer/ClassicEngineerPage'));
const ReportsPage = lazy(() => import('./pages/engineer/ReportsPage'));
const SettingsPage = lazy(() => import('./pages/engineer/SettingsPage'));
const HistoryPage = lazy(() => import('./pages/engineer/HistoryPage'));
const AdminPage = lazy(() => import('./pages/AdminPage'));
const DemoPage = lazy(() => import('./pages/DemoPage'));

function Guard({ roles, children }: { roles: string[]; children: ReactNode }) {
  const { user } = useAuth();
  const loc = useLocation();
  if (!user) return <Navigate to={`/login?next=${encodeURIComponent(loc.pathname)}`} replace />;
  if (!hasRole(user, roles))
    return <Result status="403" title="Нет доступа" subTitle="Раздел недоступен для вашей роли." />;
  return <>{children}</>;
}

function Home() {
  const { user } = useAuth();
  if (!user) return <Navigate to="/login" replace />;
  return <Navigate to={ROLE_HOME[user.role] ?? '/login'} replace />;
}

const fallback = (
  <div style={{ padding: 48, textAlign: 'center' }}>
    <Spin size="large" />
  </div>
);

export default function App() {
  return (
    <Routes>
      <Route path="/login" element={<LoginPage />} />
      <Route element={<AppLayout />}>
        <Route path="/" element={<Home />} />
        <Route path="/operator" element={<Guard roles={['OPERATOR']}><Suspense fallback={fallback}><OperatorPage /></Suspense></Guard>} />
        <Route path="/lab" element={<Guard roles={['LAB']}><Suspense fallback={fallback}><LabPage /></Suspense></Guard>} />
        <Route path="/engineer" element={<Guard roles={['ENGINEER']}><Suspense fallback={fallback}>
          {ENGINEER_UI === 'classic' ? <ClassicEngineerPage /> : <EngineerPage />}
        </Suspense></Guard>} />
        <Route path={CLASSIC_ENGINEER_PATH} element={<Guard roles={['ENGINEER']}><Suspense fallback={fallback}><ClassicEngineerPage /></Suspense></Guard>} />
        <Route path="/engineer/reports" element={<Guard roles={['ENGINEER']}><Suspense fallback={fallback}><ReportsPage /></Suspense></Guard>} />
        <Route path="/engineer/history" element={<Guard roles={['ENGINEER']}><Suspense fallback={fallback}><HistoryPage /></Suspense></Guard>} />
        <Route path="/engineer/settings" element={<Guard roles={['ENGINEER']}><Suspense fallback={fallback}><SettingsPage /></Suspense></Guard>} />
        <Route path="/admin" element={<Guard roles={['ADMIN']}><Suspense fallback={fallback}><AdminPage /></Suspense></Guard>} />
        <Route path="/demo" element={<Guard roles={['DEMO']}><Suspense fallback={fallback}><DemoPage /></Suspense></Guard>} />
        <Route path="*" element={<Result status="404" title="Страница не найдена" />} />
      </Route>
    </Routes>
  );
}
