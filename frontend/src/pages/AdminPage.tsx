import { useEffect, useState } from 'react';
import { App, Button, Card, DatePicker, Form, Input, Modal, Select, Space, Switch, Table, Tabs, Tag, Typography } from 'antd';
import { CloudDownloadOutlined, DatabaseOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { AuditEntry, authApi, Backup, Role, User } from '../api/endpoints';
import { usePolling } from '../hooks/usePolling';
import { fmtNum, fmtTs, ROLE_NAMES } from '../utils/format';

function userRole(u: User) {
  return (u.roleCode ?? u.role ?? '').toUpperCase();
}
function userActive(u: User) {
  return u.isActive ?? u.active ?? true;
}

function UsersTab() {
  const { message } = App.useApp();
  const users = usePolling(() => authApi.users(), null);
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
      <Space style={{ marginBottom: 12 }}>
        <Button type="primary" icon={<PlusOutlined />} onClick={() => open('new')}>
          Новый пользователь
        </Button>
        <Button icon={<ReloadOutlined />} onClick={() => users.reload()} />
      </Space>
      <Table<User>
        size="small"
        rowKey="id"
        loading={users.loading}
        dataSource={users.data ?? []}
        pagination={false}
        columns={[
          { title: 'Логин', dataIndex: 'login' },
          { title: 'ФИО', dataIndex: 'fullName' },
          { title: 'Роль', render: (_, u) => u.roleName ?? ROLE_NAMES[userRole(u)] ?? userRole(u) },
          { title: 'Активен', render: (_, u) => (userActive(u) ? <Tag color="green">да</Tag> : <Tag>нет</Tag>) },
          { title: 'Создан', dataIndex: 'createdAt', render: (v) => fmtTs(v) },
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

function AuditTab() {
  const [filters, setFilters] = useState<{ range?: [Dayjs, Dayjs] | null; user?: string; action?: string }>({});
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const audit = usePolling(
    () =>
      authApi.audit({
        from: filters.range?.[0]?.toISOString(),
        to: filters.range?.[1]?.toISOString(),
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
          <DatePicker.RangePicker showTime format="DD.MM.YYYY HH:mm" />
        </Form.Item>
        <Form.Item name="user" label="Пользователь">
          <Input allowClear style={{ width: 140 }} />
        </Form.Item>
        <Form.Item name="action" label="Действие">
          <Input allowClear style={{ width: 160 }} />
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
          { title: 'Пользователь', render: (_, r) => `${r.userLogin ?? ''}${r.userFullName ? ' (' + r.userFullName + ')' : ''}` },
          { title: 'Действие', dataIndex: 'action', render: (v) => <Tag>{v}</Tag> },
          { title: 'Объект', render: (_, r) => [r.objectType, r.objectId].filter((x) => x != null && x !== '').join(' #') },
          {
            title: 'Подробности',
            dataIndex: 'details',
            render: (v) =>
              v == null ? '—' : (
                <Typography.Text className="mono" style={{ fontSize: 12 }} ellipsis={{ tooltip: typeof v === 'string' ? v : JSON.stringify(v) }}>
                  {typeof v === 'string' ? v : JSON.stringify(v)}
                </Typography.Text>
              ),
          },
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
        <Button icon={<ReloadOutlined />} onClick={() => backups.reload()} />
      </Space>
      <Table<Backup>
        size="small"
        rowKey="name"
        loading={backups.loading}
        dataSource={backups.data ?? []}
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
  return (
    <Card title="Администрирование">
      <Tabs
        destroyInactiveTabPane
        items={[
          { key: 'users', label: 'Пользователи', children: <UsersTab /> },
          { key: 'audit', label: 'Журнал аудита', children: <AuditTab /> },
          { key: 'backups', label: 'Резервные копии', children: <BackupsTab /> },
        ]}
      />
    </Card>
  );
}
