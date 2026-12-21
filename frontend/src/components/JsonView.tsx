// Renderer for API objects of variable shape: scalars -> Descriptions, arrays of objects -> Table,
// nested objects -> sections. Keys and values go through the label dictionary, so no raw field names,
// codes or ISO timestamps reach the screen; technical fields (ids, foreign keys) are hidden.
import { Descriptions, Table, Typography } from 'antd';
import { fieldLabel, fmtField } from '../utils/labels';

const HIDDEN = /^(id|.*Id|__rowKey|.*Ids|userId|uid|hash|passwordHash)$/;
const KEEP = new Set(['equipmentId']);

function isScalar(v: unknown) {
  return v === null || v === undefined || typeof v !== 'object' || isPerson(v);
}
function isPerson(v: unknown) {
  return !!v && typeof v === 'object' && !Array.isArray(v) && ('fullName' in (v as object) || 'login' in (v as object));
}
const visible = (k: string, hide?: string[]) => !hide?.includes(k) && (KEEP.has(k) || !HIDDEN.test(k));

export interface JsonViewProps {
  data: unknown;
  title?: string;
  depth?: number;
  /** extra field names to hide */
  hide?: string[];
  /** field labels that override the dictionary */
  labels?: Record<string, string>;
  /** nested object/array titles */
  sectionTitles?: Record<string, string>;
}

export default function JsonView({ data, title, depth = 0, hide, labels, sectionTitles }: JsonViewProps) {
  const label = (k: string) => labels?.[k] ?? fieldLabel(k);
  const heading = title && <Typography.Title level={depth > 0 ? 5 : 4}>{title}</Typography.Title>;
  if (isScalar(data)) return <Typography.Text>{fmtField('', data)}</Typography.Text>;
  if (Array.isArray(data)) {
    if (data.length === 0)
      return (
        <>
          {heading}
          <Typography.Text type="secondary">нет записей</Typography.Text>
        </>
      );
    if (data.every(isScalar))
      return (
        <>
          {heading}
          <ul style={{ margin: 0 }}>
            {data.map((v, i) => (
              <li key={i}>{fmtField(title ?? '', v)}</li>
            ))}
          </ul>
        </>
      );
    const cols = Array.from(
      new Set(data.flatMap((r) => (r && typeof r === 'object' ? Object.keys(r) : []))),
    ).filter((c) => visible(c, hide));
    return (
      <>
        {heading}
        <Table
          size="small"
          pagination={data.length > 20 ? { pageSize: 20 } : false}
          rowKey="__rowKey"
          dataSource={(data as Record<string, unknown>[]).map((r, i) => ({ ...r, __rowKey: i }))}
          columns={cols.map((c) => ({
            title: label(c),
            dataIndex: c,
            render: (v: unknown) => fmtField(c, v),
          }))}
          scroll={{ x: true }}
        />
      </>
    );
  }
  const obj = data as Record<string, unknown>;
  const entries = Object.entries(obj).filter(([k]) => visible(k, hide));
  const scalars = entries.filter(([, v]) => isScalar(v));
  const nested = entries.filter(([, v]) => !isScalar(v));
  return (
    <div style={{ marginBottom: 12 }}>
      {heading}
      {scalars.length > 0 && (
        <Descriptions size="small" bordered column={{ xs: 1, md: 2, xl: 3 }}>
          {scalars.map(([k, v]) => (
            <Descriptions.Item key={k} label={label(k)}>
              {fmtField(k, v)}
            </Descriptions.Item>
          ))}
        </Descriptions>
      )}
      {nested.map(([k, v]) => (
        <div key={k} style={{ marginTop: 8, marginLeft: depth > 1 ? 12 : 0 }}>
          <JsonView
            data={v}
            title={sectionTitles?.[k] ?? label(k)}
            depth={depth + 1}
            hide={hide}
            labels={labels}
            sectionTitles={sectionTitles}
          />
        </div>
      ))}
    </div>
  );
}
