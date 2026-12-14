import { useEffect, useState } from 'react';
import { Alert, Button, Empty, Input, Modal, Space, Spin, Tabs } from 'antd';
import { diagApi } from '../../api/endpoints';
import JsonView from '../../components/JsonView';

const SECTION_NAMES: Record<string, string> = {
  inputs: 'Входные данные',
  constants: 'Константы',
  intermediate: 'Промежуточные величины',
  results: 'Результаты',
  formulas: 'Формулы',
  standard: 'Нормативный документ',
};

export default function ExplainModal({ code, ts, onClose }: { code: string | null; ts?: string | null; onClose: () => void }) {
  const [tsInput, setTsInput] = useState<string>('');
  const [data, setData] = useState<Record<string, unknown> | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = async (t?: string) => {
    if (!code) return;
    setLoading(true);
    setError(null);
    try {
      setData(await diagApi.explain(code, t || undefined));
    } catch (e) {
      setData(null);
      setError((e as Error).message);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (!code) return;
    setTsInput(ts ?? '');
    void load(ts ?? undefined);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [code, ts]);

  const entries = data ? Object.entries(data) : [];
  const known = Object.keys(SECTION_NAMES);
  const header = entries.filter(([k, v]) => !known.includes(k) && (v === null || typeof v !== 'object'));
  const sections = [
    ...known.filter((k) => data && k in data).map((k) => [k, data![k]] as [string, unknown]),
    ...entries.filter(([k, v]) => !known.includes(k) && v !== null && typeof v === 'object'),
  ];

  return (
    <Modal open={!!code} title={`Полный расчёт по МЭК 60076-7 — ${code ?? ''}`} onCancel={onClose} footer={null} width={1000}>
      <Space style={{ marginBottom: 12 }}>
        <span>Момент (время модели, ISO UTC):</span>
        <Input style={{ width: 260 }} value={tsInput} onChange={(e) => setTsInput(e.target.value)} placeholder="последний расчёт" />
        <Button onClick={() => load(tsInput)}>Показать</Button>
      </Space>
      {error && <Alert type="error" message={error} showIcon />}
      <Spin spinning={loading}>
        {!data && !loading && !error && <Empty />}
        {header.length > 0 && <JsonView data={Object.fromEntries(header)} />}
        {sections.length > 0 && (
          <Tabs
            items={sections.map(([k, v]) => ({
              key: k,
              label: SECTION_NAMES[k] ?? k,
              children: <JsonView data={v} />,
            }))}
          />
        )}
      </Spin>
    </Modal>
  );
}
