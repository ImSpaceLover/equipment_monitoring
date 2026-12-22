import { useState } from 'react';
import { Button, Dropdown } from 'antd';
import type { MenuProps } from 'antd';
import { DownOutlined, SwapOutlined } from '@ant-design/icons';
import type { Range } from '../format';
import type { CompareSpec } from '../state';
import { Bounds, COMPARE_LABELS } from '../time';
import { CompareStartDialog } from './PeriodDialog';
import { useLayer } from './layers';

/** «Сравнить» (CMP-01): B presets, «Выбрать начало B…» and «Убрать сравнение». */
export default function CompareMenu({ value, A, bounds, onChange, testId = 'compare-menu', compact = false, disabled }: {
  value: CompareSpec | null;
  A: Range | null;
  bounds: Bounds;
  onChange: (spec: CompareSpec | null) => boolean | void;
  testId?: string;
  compact?: boolean;
  disabled?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const [custom, setCustom] = useState(false);
  useLayer(open);
  const items: MenuProps['items'] = [
    ...(['previous', 'day', 'week'] as const).map((p) => ({ key: p, label: COMPARE_LABELS[p], onClick: () => onChange({ preset: p }) })),
    { key: 'custom', label: 'Выбрать начало B…', onClick: () => setCustom(true) },
    ...(value ? [{ type: 'divider' as const }, { key: 'off', label: 'Убрать сравнение', onClick: () => onChange(null) }] : []),
  ];
  return (
    <>
      <Dropdown trigger={['click']} open={open} onOpenChange={setOpen} disabled={disabled || !A}
        menu={{ items, selectable: true, selectedKeys: value ? [value.preset] : [] }}>
        <Button className={`cb-compare-btn${value ? ' on' : ''}`} icon={<SwapOutlined aria-hidden />} aria-haspopup="menu" data-testid={testId}>
          {value ? <><span className="b">B</span> {COMPARE_LABELS[value.preset]}</> : (compact ? 'B' : 'Сравнить')} <DownOutlined aria-hidden />
        </Button>
      </Dropdown>
      <CompareStartDialog open={custom} A={A} initial={value} bounds={bounds} onCancel={() => setCustom(false)}
        onApply={(spec) => { if (onChange(spec) !== false) setCustom(false); }} />
    </>
  );
}
