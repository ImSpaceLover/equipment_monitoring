// Generic renderer for JSON objects of unknown shape: scalars -> Descriptions,
// arrays of objects -> Table, nested objects -> recursive sections.
import { Descriptions, Table, Typography } from 'antd';
import { fmtNum } from '../utils/format';

function scalar(v: unknown): string {
  if (v === null || v === undefined) return '—';
  if (typeof v === 'number') return fmtNum(v, 4);
  if (typeof v === 'boolean') return v ? 'да' : 'нет';
  return String(v);
}

function isScalar(v: unknown) {
  return v === null || v === undefined || typeof v !== 'object';
}

export default function JsonView({ data, title, depth = 0 }: { data: unknown; title?: string; depth?: number }) {
  if (isScalar(data)) return <Typography.Text>{scalar(data)}</Typography.Text>;
  if (Array.isArray(data)) {
    if (data.length === 0) return <Typography.Text type="secondary">нет данных</Typography.Text>;
    if (data.every(isScalar))
      return (
        <>
          {title && <Typography.Title level={depth > 0 ? 5 : 4}>{title}</Typography.Title>}
          <ul style={{ margin: 0 }}>
            {data.map((v, i) => (
              <li key={i} className="mono">{scalar(v)}</li>
            ))}
          </ul>
        </>
      );
    const cols = Array.from(new Set(data.flatMap((r) => (r && typeof r === 'object' ? Object.keys(r) : []))));
    return (
      <>
        {title && <Typography.Title level={depth > 0 ? 5 : 4}>{title}</Typography.Title>}
        <Table
          size="small"
          pagination={data.length > 20 ? { pageSize: 20 } : false}
          rowKey="__rowKey"
          dataSource={(data as Record<string, unknown>[]).map((r, i) => ({ ...r, __rowKey: i }))}
          columns={cols.map((c) => ({
            title: c,
            dataIndex: c,
            render: (v: unknown) => (isScalar(v) ? scalar(v) : <span className="mono">{JSON.stringify(v)}</span>),
          }))}
          scroll={{ x: true }}
        />
      </>
    );
  }
  const obj = data as Record<string, unknown>;
  const scalars = Object.entries(obj).filter(([, v]) => isScalar(v));
  const nested = Object.entries(obj).filter(([, v]) => !isScalar(v));
  return (
    <div style={{ marginBottom: 12 }}>
      {title && <Typography.Title level={depth > 0 ? 5 : 4}>{title}</Typography.Title>}
      {scalars.length > 0 && (
        <Descriptions size="small" bordered column={{ xs: 1, md: 2, xl: 3 }}>
          {scalars.map(([k, v]) => (
            <Descriptions.Item key={k} label={k}>
              <span className="mono">{scalar(v)}</span>
            </Descriptions.Item>
          ))}
        </Descriptions>
      )}
      {nested.map(([k, v]) => (
        <div key={k} style={{ marginTop: 8, marginLeft: depth > 1 ? 12 : 0 }}>
          <JsonView data={v} title={k} depth={depth + 1} />
        </div>
      ))}
    </div>
  );
}
