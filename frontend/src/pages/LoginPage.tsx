import { useState } from 'react';
import { Alert, Button, Card, Form, Input, Typography } from 'antd';
import { LockOutlined, UserOutlined } from '@ant-design/icons';
import { Navigate, useNavigate, useSearchParams } from 'react-router-dom';
import { useAuth } from '../auth';
import { ApiError } from '../api/client';
import { ROLE_HOME } from '../utils/format';

const DEMO = [
  ['lab', 'лаборатория'],
  ['operator', 'оперативный персонал'],
  ['engineer', 'инженер'],
  ['admin', 'администратор'],
  ['demo', 'запуск демонстрационных сценариев'],
];

export default function LoginPage() {
  const { user, login } = useAuth();
  const nav = useNavigate();
  const [params] = useSearchParams();
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [form] = Form.useForm();

  if (user) return <Navigate to={ROLE_HOME[user.role] ?? '/'} replace />;

  const onFinish = async (v: { login: string; password: string }) => {
    setLoading(true);
    setError(null);
    try {
      const u = await login(v.login.trim(), v.password);
      const next = params.get('next');
      const home = ROLE_HOME[u.role] ?? '/';
      nav(next && (u.role === 'ADMIN' || next.startsWith(home)) ? next : home, { replace: true });
    } catch (e) {
      const st = e instanceof ApiError ? e.status : 0;
      setError(st === 401 || st === 400 || st === 403 ? 'Неверный логин или пароль' : `Не удалось войти: ${(e as Error).message}`);
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="login-page">
      <Card style={{ width: 380, maxWidth: '100%' }}>
        <Typography.Title level={4} style={{ marginTop: 0 }}>
          Мониторинг и диагностика ТСН
        </Typography.Title>
        <Typography.Paragraph type="secondary">Электроцех АЭС. Вход в систему</Typography.Paragraph>
        {params.get('expired') && !error && (
          <Alert type="warning" showIcon message="Сеанс истёк, войдите снова" style={{ marginBottom: 16 }} />
        )}
        {error && <Alert type="error" showIcon message={error} style={{ marginBottom: 16 }} />}
        <Form form={form} layout="vertical" onFinish={onFinish} autoComplete="on">
          <Form.Item name="login" label="Логин" rules={[{ required: true, message: 'Введите логин' }]}>
            <Input prefix={<UserOutlined />} autoFocus autoComplete="username" />
          </Form.Item>
          <Form.Item name="password" label="Пароль" rules={[{ required: true, message: 'Введите пароль' }]}>
            <Input.Password prefix={<LockOutlined />} autoComplete="current-password" />
          </Form.Item>
          <Button type="primary" htmlType="submit" block loading={loading}>
            Войти
          </Button>
        </Form>
        <Alert
          style={{ marginTop: 16 }}
          type="info"
          message="Демо-учётные записи (логин = пароль)"
          description={
            <div>
              {DEMO.map(([l, d]) => (
                <div key={l}>
                  <Typography.Link onClick={() => form.setFieldsValue({ login: l, password: l })}>
                    <span className="mono">{l}</span>
                  </Typography.Link>{' '}
                  — {d}
                </div>
              ))}
            </div>
          }
        />
      </Card>
    </div>
  );
}
