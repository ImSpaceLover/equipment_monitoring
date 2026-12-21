import { useEffect, useState } from 'react';
import { Alert, App, Button, Card, Col, DatePicker, Form, Grid, Input, Modal, Row, Select, Space, Statistic, Switch, Table, Tabs, Tag, Typography } from 'antd';
import { CloudDownloadOutlined, DatabaseOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { AuditEntry, authApi, Backup, Role, User } from '../api/endpoints';
import SqlTab from './SqlTab';
import { usePolling } from '../hooks/usePolling';
import { dayjs, fromPicker, fmtNum, fmtTs } from '../utils/format';
import {
  AUDIT_ACTIONS,
  auditActionLabel,
  fieldLabel,
  fmtField,
  objectTypeLabel,
  ROLE_LABELS as ROLE_NAMES,
  roleLabel,
  statusLabel,
} from '../utils/labels';

function userRole(u: User) {
  return (u.roleCode ?? u.role ?? '').toUpperCase();
}
function userActive(u: User) {
  return u.isActive ?? u.active ?? true;
}

function UsersTab() {
  const { message } = App.useApp();
  const users = usePolling(() => authApi.users(), null);
  const [search, setSearch] = useState('');
  const [roles, setRoles] = useState<Role[]>([]);
  const [edit, setEdit] = useState<User | 'new' | null>(null);
  const [form] = Form.useForm();
  useEffect(() => {
    authApi
      .roles()
      .then(setRoles)
      .catch(() => setRoles(Object.entries(ROLE_NAMES).map(([code, name]) => ({ code, name }))));
  }, []);
  const roleOptions = (roles.length ? roles : Object.entries(ROLE_NAMES).map(([code, name]) => ({ code, name }))).map((r) => ({
    value: r.code,
    label: r.name ?? r.code,
  }));
  const open = (u: User | 'new') => {
    form.resetFields();
    if (u !== 'new') form.setFieldsValue({ login: u.login, fullName: u.fullName, roleCode: userRole(u), isActive: userActive(u) });
    else form.setFieldsValue({ isActive: true });
    setEdit(u);
  };
  const save = async () => {
    const v = await form.validateFields();
    if (edit === 'new') {
      await authApi.createUser({ login: v.login, fullName: v.fullName, roleCode: v.roleCode, password: v.password, isActive: v.isActive });
      message.success('Пользователь создан');
    } else if (edit) {
      await authApi.updateUser(edit.id, {
        fullName: v.fullName,
        roleCode: v.roleCode,
        isActive: v.isActive,
        ...(v.password ? { password: v.password } : {}),
      });
      message.success('Пользователь изменён');
    }
    setEdit(null);
    void users.reload();
  };
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Input allowClear placeholder="Логин, ФИО или роль" aria-label="Поиск пользователей" value={search} onChange={(e) => setSearch(e.target.value)} />
        <Button type="primary" icon={<PlusOutlined />} onClick={() => open('new')}>
          Новый пользователь
        </Button>
        <Button aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => users.reload()} />
      </Space>
      <Table<User>
        size="small"
        rowKey="id"
        loading={users.loading}
        dataSource={(users.data ?? []).filter((u) =>
          [u.login, u.fullName, u.roleName ?? roleLabel(userRole(u))].join(' ').toLowerCase().includes(search.trim().toLowerCase()))}
        scroll={{ x: 700 }}
        pagination={false}
        columns={[
          { title: 'Логин', dataIndex: 'login' },
          { title: 'ФИО', dataIndex: 'fullName' },
          { title: 'Роль', render: (_, u) => u.roleName ?? roleLabel(userRole(u)) },
          { title: 'Активен', render: (_, u) => (userActive(u) ? <Tag color="green">да</Tag> : <Tag>нет</Tag>) },
          ...((users.data ?? []).some((u) => u.createdAt)
            ? [{ title: 'Создан', dataIndex: 'createdAt', render: (v: unknown) => fmtTs(v) }]
            : []),
          { title: '', render: (_, u) => <Button size="small" onClick={() => open(u)}>Изменить</Button> },
        ]}
      />
      <Modal
        open={!!edit}
        title={edit === 'new' ? 'Новый пользователь' : `Пользователь ${edit ? edit.login : ''}`}
        onCancel={() => setEdit(null)}
        onOk={save}
        okText="Сохранить"
        cancelText="Отмена"
      >
        <Form form={form} layout="vertical">
          <Form.Item name="login" label="Логин" rules={[{ required: true }]}>
            <Input disabled={edit !== 'new'} />
          </Form.Item>
          <Form.Item name="fullName" label="ФИО" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="roleCode" label="Роль" rules={[{ required: true }]}>
            <Select options={roleOptions} />
          </Form.Item>
          <Form.Item
            name="password"
            label={edit === 'new' ? 'Пароль' : 'Новый пароль (не менять — оставить пустым)'}
            rules={edit === 'new' ? [{ required: true }] : []}
          >
            <Input.Password autoComplete="new-password" />
          </Form.Item>
          <Form.Item name="isActive" label="Активен" valuePropName="checked">
            <Switch />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}

const DETAIL_VALUES: Record<string, string> = {
  'wrong password': 'неверный пароль',
  'unknown user': 'неизвестный пользователь',
  'user disabled': 'пользователь заблокирован',
  inactive: 'пользователь заблокирован',
};

/** Audit details as "field: value" lines, never as JSON. */
function AuditDetails({ value }: { value: unknown }) {
  if (value == null || value === '') return <>—</>;
  let obj: unknown = value;
  if (typeof value === 'string') {
    try {
      obj = JSON.parse(value);
    } catch {
      return <>{value}</>;
    }
  }
  if (!obj || typeof obj !== 'object') return <>{String(obj)}</>;
  const entries = Object.entries(obj as Record<string, unknown>).filter(([k]) => !/(^id$|Id$)/.test(k));
  if (!entries.length) return <>—</>;
  return (
    <span style={{ fontSize: 12 }}>
      {entries.map(([k, v]) => (
        <div key={k}>
          <Typography.Text type="secondary">{fieldLabel(k)}:</Typography.Text>{' '}
          {typeof v === 'string' && DETAIL_VALUES[v] ? DETAIL_VALUES[v] : fmtField(k, v)}
        </div>
      ))}
    </span>
  );
}

/** Services, users and backups at a glance. */
function SystemTab() {
  const services = usePolling(() => authApi.system(), 15000);
  const users = usePolling(() => authApi.users(), null);
  const backups = usePolling(() => authApi.backups(), null);
  const failed = usePolling(
    () => authApi.audit({ action: 'LOGIN_FAILED', from: dayjs().subtract(1, 'day').toISOString(), page: 0, size: 1 }),
    60000,
  );
  const list = services.data ?? [];
  const down = list.filter((s) => s.status !== 'UP').length;
  const lastBackup = [...(backups.data ?? [])].sort((a, b) => String(b.createdAt).localeCompare(String(a.createdAt)))[0];
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Row gutter={[16, 16]}>
        <Col xs={12} md={6}>
          <Statistic
            title="Сервисы"
            value={list.length ? `${list.length - down} из ${list.length}` : '—'}
            suffix={list.length ? 'работают' : undefined}
            valueStyle={{ color: down ? '#f5222d' : undefined }}
          />
        </Col>
        <Col xs={12} md={6}>
          <Statistic
            title="Активные пользователи"
            value={(users.data ?? []).filter((u) => u.isActive ?? u.active ?? true).length}
          />
        </Col>
        <Col xs={12} md={6}>
          <Statistic title="Неудачных входов за сутки" value={failed.data?.total ?? '—'} />
        </Col>
        <Col xs={12} md={6}>
          <Statistic title="Последняя резервная копия" value={lastBackup ? fmtTs(lastBackup.createdAt as string) : 'нет'} />
        </Col>
      </Row>
      {services.error ? (
        <Alert type="warning" showIcon message="Состояние сервисов недоступно" description="Шлюз не ответил на запрос состояния." />
      ) : (
        <Table
          size="small"
          rowKey="service"
          loading={services.loading && !services.data}
          dataSource={list}
          pagination={false}
          scroll={{ x: 600 }}
          columns={[
            { title: 'Сервис', render: (_, r) => r.title ?? r.service },
            {
              title: 'Состояние',
              dataIndex: 'status',
              render: (v) => <Tag color={statusLabel('service', v).color}>{statusLabel('service', v).text}</Tag>,
            },
            { title: 'Время ответа, мс', dataIndex: 'responseMs', align: 'right', render: (v) => fmtNum(v, 0) },
          ]}
        />
      )}
    </Space>
  );
}

function AuditTab() {
  const [filters, setFilters] = useState<{ range?: [Dayjs, Dayjs] | null; user?: string; action?: string }>({});
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const audit = usePolling(
    () =>
      authApi.audit({
        from: filters.range?.[0] ? fromPicker(filters.range[0]).toISOString() : undefined,
        to: filters.range?.[1] ? fromPicker(filters.range[1]).toISOString() : undefined,
        user: filters.user || undefined,
        action: filters.action || undefined,
        page: page - 1,
        size,
      }),
    null,
    [filters, page, size],
  );
  const [form] = Form.useForm();
  return (
    <>
      <Form
        form={form}
        layout="inline"
        style={{ marginBottom: 12 }}
        onFinish={(v) => {
          setPage(1);
          setFilters({ range: v.range, user: v.user, action: v.action });
        }}
      >
        <Form.Item name="range" label="Период">
          <DatePicker.RangePicker showTime format="DD.MM.YYYY HH:mm [МСК]" />
        </Form.Item>
        <Form.Item name="user" label="Логин">
          <Input allowClear style={{ width: 140 }} />
        </Form.Item>
        <Form.Item name="action" label="Действие">
          <Select
            allowClear
            showSearch
            optionFilterProp="label"
            placeholder="любое"
            style={{ width: 260 }}
            options={Object.entries(AUDIT_ACTIONS).map(([value, label]) => ({ value, label }))}
          />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          Найти
        </Button>
      </Form>
      <Table<AuditEntry>
        size="small"
        rowKey="id"
        loading={audit.loading}
        dataSource={audit.data?.items ?? []}
        scroll={{ x: 1000 }}
        pagination={
          audit.data?.paged
            ? {
                current: page,
                pageSize: size,
                total: audit.data.total,
                showSizeChanger: true,
                onChange: (p, s) => {
                  setPage(p);
                  setSize(s);
                },
              }
            : { pageSize: 20 }
        }
        columns={[
          { title: 'Время', dataIndex: 'ts', width: 170, render: (v) => fmtTs(v, true) },
          { title: 'Пользователь', render: (_, r) => r.userFullName ?? r.userLogin ?? '—' },
          {
            title: 'Действие',
            dataIndex: 'action',
            render: (v) => <Tag color={String(v).endsWith('FAILED') ? 'red' : undefined}>{auditActionLabel(v)}</Tag>,
          },
          {
            title: 'Объект',
            render: (_, r) => (r.objectType ? `${objectTypeLabel(r.objectType)}${r.objectId != null ? ' № ' + r.objectId : ''}` : '—'),
          },
          { title: 'Подробности', dataIndex: 'details', render: (v) => <AuditDetails value={v} /> },
        ]}
      />
    </>
  );
}

function BackupsTab() {
  const { message } = App.useApp();
  const backups = usePolling(() => authApi.backups(), null);
  const [running, setRunning] = useState(false);
  const run = async () => {
    setRunning(true);
    try {
      await authApi.backup();
      message.success('Резервная копия создана');
      void backups.reload();
    } finally {
      setRunning(false);
    }
  };
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Button type="primary" icon={<DatabaseOutlined />} loading={running} onClick={run}>
          Создать резервную копию
        </Button>
        <Button aria-label="Обновить" title="Обновить" icon={<ReloadOutlined />} onClick={() => backups.reload()} />
      </Space>
      <Table<Backup>
        size="small"
        rowKey="name"
        loading={backups.loading}
        dataSource={backups.data ?? []}
        scroll={{ x: 610 }}
        pagination={false}
        columns={[
          { title: 'Файл', dataIndex: 'name', render: (v) => <span className="mono">{v}</span> },
          { title: 'Создан', render: (_, r) => fmtTs(r.createdAt as string, true) },
          {
            title: 'Размер',
            align: 'right',
            render: (_, r) => {
              const s = Number(r.sizeBytes ?? r.size);
              return Number.isFinite(s) ? `${fmtNum(s / 1024 / 1024, 2)} МБ` : '—';
            },
          },
          {
            title: '',
            render: (_, r) => (
              <Button size="small" icon={<CloudDownloadOutlined />} onClick={() => authApi.downloadBackup(r.name)}>
                Скачать
              </Button>
            ),
          },
        ]}
      />
    </>
  );
}

export default function AdminPage() {
  const [active, setActive] = useState('system');
  const desktop = Grid.useBreakpoint().md;
  const items = [
    { key: 'system', label: 'Состояние системы', children: <SystemTab /> },
    { key: 'users', label: 'Пользователи', children: <UsersTab /> },
    { key: 'sql', label: 'База данных SQL', children: <SqlTab /> },
    { key: 'audit', label: 'Журнал аудита', children: <AuditTab /> },
    { key: 'backups', label: 'Резервные копии', children: <BackupsTab /> },
  ];
  return (
    <Card title="Администрирование">
      <Tabs
        destroyOnHidden
        items={items}
        activeKey={active}
        onChange={setActive}
        renderTabBar={desktop ? undefined : () => (
          <Select aria-label="Раздел администрирования" style={{ width: '100%', marginBottom: 16 }}
            value={active} onChange={setActive} options={items.map(({ key, label }) => ({ value: key, label }))} />
        )}
      />
    </Card>
  );
}
