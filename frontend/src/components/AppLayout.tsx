import { useState } from 'react';
import { Badge, Button, Drawer, Layout, Menu, Space, Tooltip } from 'antd';
import { DashboardOutlined, LogoutOutlined, MenuOutlined, UserOutlined } from '@ant-design/icons';
import { Link, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { hasRole, useAuth } from '../auth';
import { useStompStatus } from '../hooks/useTopic';
import { ROLE_HOME, ROLE_NAMES } from '../utils/format';

const ITEMS: { key: string; label: string; roles: string[] }[] = [
  { key: '/operator', label: 'Оперативный контроль', roles: ['OPERATOR'] },
  { key: '/lab', label: 'Испытания', roles: ['LAB'] },
  { key: '/engineer', label: 'Состояние ТСН', roles: ['ENGINEER'] },
  { key: '/engineer/history', label: 'История оборудования', roles: ['ENGINEER'] },
  { key: '/engineer/reports', label: 'Отчёты и задания', roles: ['ENGINEER'] },
  { key: '/engineer/settings', label: 'Настройка', roles: ['ENGINEER'] },
  { key: '/admin', label: 'Администрирование', roles: ['ADMIN'] },
  { key: '/demo', label: 'Демонстрация сценариев', roles: ['DEMO'] },
];

function ConnectionIndicator() {
  const s = useStompStatus();
  const map = {
    connected: { status: 'success' as const, text: 'Онлайн', tip: 'Соединение реального времени установлено' },
    connecting: { status: 'processing' as const, text: 'Подключение…', tip: 'Подключение к WebSocket /ws' },
    disconnected: { status: 'error' as const, text: 'Нет связи', tip: 'Нет соединения реального времени' },
  }[s];
  return (
    <Tooltip title={map.tip}>
      <span data-testid="stomp-status" role="status" aria-label={map.text}>
        <Badge status={map.status} text={<span className="conn-text" style={{ color: 'rgba(255,255,255,.85)' }}>{map.text}</span>} />
      </span>
    </Tooltip>
  );
}

export default function AppLayout() {
  const { user, logout } = useAuth();
  const [drawer, setDrawer] = useState(false);
  const nav = useNavigate();
  const loc = useLocation();
  const items = ITEMS.filter((i) => hasRole(user, i.roles)).map(({ key, label }) => ({ key, label }));
  const selected = items
    .map((i) => i.key)
    .filter((k) => loc.pathname === k || loc.pathname.startsWith(k + '/'))
    .sort((a, b) => b.length - a.length)[0];
  const current = items.find((i) => i.key === selected)?.label;
  const fullName = user?.fullName || user?.login;
  return (
    <Layout className="app-shell">
      <Layout.Header className="app-header">
        <Link to={ROLE_HOME[user?.role ?? ''] ?? '/'} className="brand">
          <DashboardOutlined aria-hidden /> Мониторинг ТСН
        </Link>
        {user && items.length > 1 && (
          <>
            <Button className={user.role === 'ENGINEER' ? 'section-button compact-only' : 'section-button'}
              type="text" icon={<MenuOutlined />} aria-label="Все разделы" onClick={() => setDrawer(true)}>
              <span className="section-name">{user.role === 'ADMIN' ? 'Все разделы' : current}</span>
            </Button>
            {user.role === 'ENGINEER' && (
              <nav className="main-nav" aria-label="Разделы инженера">
                {items.map(({ key, label }) => (
                  <Link key={key} to={key} aria-current={key === selected ? 'page' : undefined}>{label}</Link>
                ))}
              </nav>
            )}
            <Drawer title="Разделы" open={drawer} onClose={() => setDrawer(false)} placement="left"
              width={320} styles={{ body: { padding: 8 } }}>
              <p className="drawer-user">{fullName}<br />{ROLE_NAMES[user.role]}</p>
              <Menu mode="inline" selectedKeys={selected ? [selected] : []} items={items}
                onClick={(e) => { setDrawer(false); nav(e.key); }} />
            </Drawer>
          </>
        )}
        <div className="spacer" />
        <Space size="middle" className="header-right">
          {user && <ConnectionIndicator />}
          {user && (
            <Tooltip title={`${user.fullName || user.login} · ${ROLE_NAMES[user.role] || user.roleName || user.role}`}>
              <span className="user" tabIndex={0}>
                <UserOutlined aria-hidden />
                <span className="user-text">
                  {fullName?.replace(/\s*\([^)]*\)$/, '')}
                </span>
              </span>
            </Tooltip>
          )}
          {user && (
            <Button
              aria-label="Выйти из системы"
              icon={<LogoutOutlined />}
              type="text"
              className="logout"
              onClick={() => {
                logout();
                nav('/login');
              }}
            >
              <span className="logout-text">Выход</span>
            </Button>
          )}
        </Space>
      </Layout.Header>
      <Layout.Content className="app-content">
        {current && ['/engineer', '/lab', '/operator'].includes(loc.pathname) && (
          <h1 className="page-title">{current}</h1>
        )}
        <Outlet />
      </Layout.Content>
    </Layout>
  );
}
