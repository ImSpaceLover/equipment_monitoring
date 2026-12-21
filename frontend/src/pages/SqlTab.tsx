import { useState } from 'react';
import { Alert, Button, Input, Select, Space, Spin, Table, Tag, Typography } from 'antd';
import { DatabaseOutlined, ExportOutlined, PlayCircleOutlined } from '@ant-design/icons';
import { ApiError } from '../api/client';
import { authApi, SqlResult, SqlTable } from '../api/endpoints';
import { usePolling } from '../hooks/usePolling';

function pgAdminLink(configured: string) {
  try {
    const url = new URL(configured || window.location.origin);
    if (!configured) url.port = '5050';
    if (['http:', 'https:'].includes(url.protocol) && !url.username && !url.password) return url.href;
  } catch {
    // Invalid deployment setting. The embedded browser remains available.
  }
}

function template(table: SqlTable) {
  const sort = ['ts', 'raised_at', 'created_at', 'id'].find((name) => table.columns.some((c) => c.name === name));
  return `SELECT * FROM monitoring.${table.name}\n${sort ? 'ORDER BY ' + sort + ' DESC\n' : ''}LIMIT 50;`;
}

export default function SqlTab() {
  const catalog = usePolling(authApi.sqlCatalog, null);
  const [selected, setSelected] = useState('equipment');
  const [draft, setDraft] = useState<string>();
  const [result, setResult] = useState<SqlResult>();
  const [error, setError] = useState<string>();
  const [busy, setBusy] = useState(false);
  const tables = catalog.data?.tables ?? [];
  const table = tables.find((t) => t.name === selected) ?? tables[0];
  const sql = draft ?? (table ? template(table) : '');
  const pgAdmin = pgAdminLink(catalog.data?.pgAdminUrl ?? '');

  function edit(value?: string) {
    setDraft(value);
    setResult(undefined);
    setError(undefined);
  }
  async function run() {
    if (busy || !sql.trim()) return;
    setBusy(true);
    setResult(undefined);
    setError(undefined);
    try {
      const response = await authApi.sqlQuery(sql);
      setSelected(response.table);
      setResult(response);
    } catch (e) {
      const body = e instanceof ApiError && e.status === 400 ? e.body as { message?: string } : null;
      setError(body?.message ?? 'Запрос не выполнен. Проверьте соединение и права доступа.');
    } finally {
      setBusy(false);
    }
  }

  if (catalog.loading) return <Spin />;
  if (!table || catalog.error) return <Alert type="warning" showIcon message="Не удалось получить список таблиц"
    action={<Button onClick={() => void catalog.reload()}>Повторить</Button>} />;

  return (
    <section className="sql-browser">
      <div className="sql-header">
        <Space wrap>
          <DatabaseOutlined />
          <strong>PostgreSQL · {catalog.data?.database}</strong>
          <Tag color="blue">Только чтение</Tag>
        </Space>
        {pgAdmin ? (
          <Button href={pgAdmin} target="_blank" rel="noopener noreferrer" icon={<ExportOutlined />}>Открыть pgAdmin</Button>
        ) : <span>Проверьте адрес pgAdmin в настройках сервера</span>}
      </div>
      <div className="sql-workspace">
        <div className="sql-catalog">
          <label htmlFor="sql-table">Таблица</label>
          <Select
            id="sql-table" showSearch value={table.name} disabled={busy}
            style={{ width: '100%' }} optionFilterProp="search"
            options={tables.map((t) => ({ value: t.name, label: t.name, search: t.name + ' ' + t.description }))}
            onChange={(name) => { setSelected(name); edit(); }}
          />
          <p className="hint">{table.description}</p>
          <div className="sql-fields" tabIndex={0} aria-label="Столбцы таблицы">
            {table.columns.map((c) => (
              <div key={c.name}><code>{c.name}</code><span className="hint">{c.type}</span></div>
            ))}
          </div>
        </div>
        <div className="sql-editor">
          <label htmlFor="sql-input">SQL-запрос</label>
          <Input.TextArea id="sql-input" className="mono" rows={5} value={sql} disabled={busy}
            maxLength={2000} spellCheck={false} onChange={(e) => edit(e.target.value)}
            onKeyDown={(e) => {
              if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') { e.preventDefault(); void run(); }
            }} />
          <Space wrap>
            <Button type="primary" icon={<PlayCircleOutlined />} disabled={!sql.trim()} loading={busy} onClick={() => void run()}>
              Выполнить
            </Button>
            <Button disabled={busy} onClick={() => edit()}>Вернуть шаблон</Button>
            <Typography.Text type="secondary">Ctrl + Enter · до 200 строк · 5 с</Typography.Text>
          </Space>
          <p className="hint">Один SELECT из одной таблицы. Укажите столбцы, * или COUNT(*). Можно добавить одно сравнение WHERE, сортировку ORDER BY и LIMIT.</p>
          <p className="hint">Для сложных запросов и изменения данных откройте pgAdmin. Понадобится отдельный вход.</p>
        </div>
      </div>
      {error && <Alert showIcon type="error" message={error} />}
      {result && (
        <div className="sql-results">
          <p role="status"><strong>Результат · {result.table}</strong> · Строк показано {result.rows.length}
            {result.truncated && ' · Достигнут лимит. Уточните условие WHERE для отбора данных.'}</p>
          <Table size="small" scroll={{ x: 'max-content' }}
            pagination={{ pageSize: 10, hideOnSinglePage: true, showSizeChanger: false }}
            locale={{ emptyText: 'Запрос выполнен. Строк по этому условию нет.' }}
            dataSource={result.rows.map((cells, key) => ({ key, cells }))}
            columns={result.columns.map((name, i) => ({
              title: name, key: i, render: (_, r) => r.cells[i] == null
                ? <Typography.Text type="secondary" italic>NULL</Typography.Text>
                : <div className="sql-cell">{r.cells[i]}</div>,
            }))}
          />
        </div>
      )}
    </section>
  );
}
