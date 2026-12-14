import { Badge, Button, Layout, Menu, Space, Tooltip } from 'antd';
import { LogoutOutlined, UserOutlined } from '@ant-design/icons';
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import { hasRole, useAuth } from '../auth';
import { useStompStatus } from '../hooks/useTopic';
import { ROLE_NAMES } from '../utils/format';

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
      <span data-testid="stomp-status">
        <Badge status={map.status} text={<span className="conn-text" style={{ color: 'rgba(255,255,255,.85)' }}>{map.text}</span>} />
      </span>
    </Tooltip>
  );
}

export default function AppLayout() {
  const { user, logout } = useAuth();
  const nav = useNavigate();
  const loc = useLocation();
  const items = ITEMS.filter((i) => hasRole(user, i.roles)).map(({ key, label }) => ({ key, label }));
  const selected = items
    .map((i) => i.key)
    .filter((k) => loc.pathname === k || loc.pathname.startsWith(k + '/'))
    .sort((a, b) => b.length - a.length)[0];
  return (
    <Layout style={{ minHeight: '100%' }}>
      <Layout.Header className="app-header">
        <div className="brand">Мониторинг ТСН</div>
        {user && (
          <Menu
            theme="dark"
            mode="horizontal"
            selectedKeys={selected ? [selected] : []}
            items={items}
            onClick={(e) => nav(e.key)}
            style={{ flex: 1, minWidth: 0 }}
          />
        )}
        {!user && <div className="spacer" />}
        <Space size="middle" className="header-right">
          {user && <ConnectionIndicator />}
          {user && (
            <Tooltip title={`${user.fullName || user.login} · ${ROLE_NAMES[user.role] || user.roleName || user.role}`}>
              <span className="user" tabIndex={0}>
                <UserOutlined aria-hidden />
                <span className="user-text">
                  {user.fullName || user.login}
                </span>
              </span>
            </Tooltip>
          )}
          {user && (
            <Button
              aria-label="Выйти из системы"
              icon={<LogoutOutlined />}
              size="small"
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
        <Outlet />
      </Layout.Content>
    </Layout>
  );
}
