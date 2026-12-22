import { ReactNode, useState } from 'react';
import { Badge, Button, Drawer, Dropdown, Layout, Menu, Space, Tooltip } from 'antd';
import {
  AppstoreOutlined, DashboardOutlined, FileTextOutlined, HistoryOutlined, LogoutOutlined, MenuOutlined, SettingOutlined, UserOutlined,
} from '@ant-design/icons';
import { Link, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { hasRole, useAuth } from '../auth';
import { useStompStatus } from '../hooks/useTopic';
import { ROLE_HOME, ROLE_NAMES } from '../utils/format';
import { ENGINEER_UI } from '../featureFlags';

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

const RAIL_ICONS: Record<string, ReactNode> = {
  '/engineer': <AppstoreOutlined />,
  '/engineer/history': <HistoryOutlined />,
  '/engineer/reports': <FileTextOutlined />,
  '/engineer/settings': <SettingOutlined />,
};

const initials = (name?: string) =>
  (name ?? '').replace(/\s*\([^)]*\)$/, '').split(/[\s.]+/).filter(Boolean).slice(0, 2).map((w) => w[0]).join('').toUpperCase() || '?';

/** Navigation rail of the engineer shell (Cobalt, UI-03): same destinations as the header navigation. */
function NavRail({ items, selected, fullName, roleName, onLogout }: {
  items: { key: string; label: string }[];
  selected?: string;
  fullName?: string;
  roleName?: string;
  onLogout: () => void;
}) {
  const s = useStompStatus();
  const conn = { connected: ['#2fbf71', 'Онлайн'], connecting: ['#9fb0c8', 'Подключение…'], disconnected: ['#ff7a59', 'Нет связи'] }[s];
  return (
    <nav className="nav-rail" aria-label="Разделы инженера">
      <Link to="/engineer" className="brand-tile" aria-label="Мониторинг ТСН">
        <svg width="44" height="34" viewBox="0 0 44 34" aria-hidden="true" focusable="false">
          <rect x="0" y="2" width="44" height="7" rx="1.5" fill="#fff" />
          <rect x="0" y="13" width="32" height="7" rx="1.5" fill="#fff" />
          <rect x="0" y="24" width="16" height="7" rx="1.5" fill="#fff" />
        </svg>
      </Link>
      {items.map(({ key, label }) => (
        <Tooltip key={key} title={label} placement="right">
          <Link to={key} aria-label={label} aria-current={key === selected ? 'page' : undefined}>{RAIL_ICONS[key] ?? <AppstoreOutlined />}</Link>
        </Tooltip>
      ))}
      <div className="spacer" />
      <Tooltip title={conn[1]} placement="right">
        <span className="rail-conn" data-testid="stomp-status" role="status" aria-label={conn[1]} style={{ background: conn[0] }} />
      </Tooltip>
      <Dropdown trigger={['click']} placement="topRight" menu={{
        items: [
          { key: 'who', label: <span>{fullName}<br /><span style={{ color: '#566882' }}>{roleName}</span></span>, disabled: true },
          { type: 'divider' },
          { key: 'logout', icon: <LogoutOutlined />, label: 'Выйти из системы', onClick: onLogout },
        ],
      }}>
        <button type="button" className="rail-btn avatar" aria-label={`Пользователь ${fullName ?? ''}. Меню учётной записи`}>{initials(fullName)}</button>
      </Dropdown>
    </nav>
  );
}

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
  const rail = user?.role === 'ENGINEER';
  const cobaltRoute = loc.pathname === '/engineer' && ENGINEER_UI === 'cobalt';
  const doLogout = () => {
    logout();
    nav('/login');
  };
  const header = (
      <Layout.Header className={'app-header' + (rail ? ' rail-header' : '')}>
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
              onClick={doLogout}
            >
              <span className="logout-text">Выход</span>
            </Button>
          )}
        </Space>
      </Layout.Header>
  );
  const content = (
    <Layout.Content className={'app-content' + (cobaltRoute ? ' cobalt-content' : '')}>
      {current && !cobaltRoute && ['/engineer', '/engineer/classic', '/lab', '/operator'].includes(loc.pathname) && (
        <h1 className="page-title">{current}</h1>
      )}
      <Outlet />
    </Layout.Content>
  );
  if (rail && user) {
    return (
      <Layout className="app-shell rail-shell">
        <NavRail items={items} selected={selected} fullName={fullName} roleName={ROLE_NAMES[user.role] || user.roleName || user.role}
          onLogout={doLogout} />
        <div className={'rail-main' + (cobaltRoute ? ' cobalt-route' : '')}>
          {header}
          {content}
        </div>
      </Layout>
    );
  }
  return (
    <Layout className="app-shell">
      {header}
      {content}
    </Layout>
  );
}
