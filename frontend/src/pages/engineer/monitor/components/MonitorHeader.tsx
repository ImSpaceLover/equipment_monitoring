import { cloneElement, ReactElement, useState } from 'react';
import { Button, Checkbox, Dropdown, Form, Input, Modal, Tooltip } from 'antd';
import type { MenuProps } from 'antd';
import { CheckOutlined, DownOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { CLASSIC_ENGINEER_PATH } from '../../../../featureFlags';
import { mskStamp } from '../format';
import { BUILTIN_VIEWS, BuiltinId, MAX_NAME, MAX_VIEWS, validateName, ViewRef, ViewStore } from '../views';
import { useLayer } from './layers';

export type ConnectionState = 'live' | 'polling' | 'offline' | 'connecting' | 'reconciling' | 'degraded';
const CONN: Record<ConnectionState, { text: string; tip: string }> = {
  live: { text: 'На связи', tip: 'Данные обновляются в реальном времени' },
  polling: { text: 'Обновление по запросу', tip: 'Нет соединения реального времени. Данные обновляются каждые 15 секунд' },
  offline: { text: 'Нет связи', tip: 'Сервер не отвечает. Показаны последние полученные данные с их временем' },
  connecting: { text: 'Подключение…', tip: 'Устанавливается соединение' },
  reconciling: { text: 'Синхронизация…', tip: 'Связь восстановлена. Таблица, предупреждения и графики обновляются' },
  degraded: { text: 'Данные не обновляются', tip: 'Соединение реального времени есть, но сервер не отвечает на запросы данных' },
};

/** Transport states in which the last successful refresh time is shown next to the status. */
export const TRANSPORT_FAILED: ConnectionState[] = ['offline', 'degraded'];

export interface ViewActions {
  applyBuiltin: (id: BuiltinId) => void;
  applyPersonal: (id: string) => void;
  saveAs: (name: string, startup: boolean) => void;
  update: (id: string) => void;
  rename: (id: string, name: string) => void;
  remove: (id: string) => void;
  setStartup: (id: string | null) => void;
  reset: () => void;
}

export default function MonitorHeader({ connection, lastSuccess, modelTo, viewRef, viewName, modified, store, storageAvailable, actions }: {
  connection: ConnectionState;
  lastSuccess: number | null;
  modelTo: string | null;
  viewRef: ViewRef;
  viewName: string;
  modified: boolean;
  store: ViewStore;
  storageAvailable: boolean;
  actions: ViewActions;
}) {
  const nav = useNavigate();
  const [menuOpen, setMenuOpen] = useState(false);
  const [dialog, setDialog] = useState<null | { kind: 'save' } | { kind: 'rename'; id: string }>(null);
  const [name, setName] = useState('');
  const [startup, setStartup] = useState(false);
  const [touched, setTouched] = useState(false);
  useLayer(menuOpen);
  const personal = viewRef.startsWith('user:') ? store.views.find((v) => `user:${v.id}` === viewRef) ?? null : null;
  const error = dialog ? validateName(name, store.views, dialog.kind === 'rename' ? dialog.id : undefined)
    ?? (dialog.kind === 'save' && store.views.length >= MAX_VIEWS ? `Можно сохранить не более ${MAX_VIEWS} видов` : null) : null;

  const openSave = () => {
    setName(personal ? `${personal.name} (копия)`.slice(0, MAX_NAME) : '');
    setStartup(false);
    setTouched(false);
    setDialog({ kind: 'save' });
  };
  const openRename = (id: string, current: string) => {
    setName(current);
    setTouched(false);
    setDialog({ kind: 'rename', id });
  };
  const submit = () => {
    setTouched(true);
    if (error || !dialog) return;
    if (dialog.kind === 'save') actions.saveAs(name, startup);
    else actions.rename(dialog.id, name);
    setDialog(null);
  };
  const confirmDelete = (id: string, viewNameText: string) => Modal.confirm({
    title: `Удалить вид «${viewNameText}»?`,
    content: store.startupViewId === id ? 'Это вид при входе. После удаления при входе откроется «Обзор».' : 'Действие нельзя отменить.',
    okText: 'Удалить', okButtonProps: { danger: true }, cancelText: 'Отмена',
    onOk: () => actions.remove(id),
  });

  const check = (on: boolean) => (on ? <CheckOutlined aria-hidden /> : <span style={{ display: 'inline-block', width: 14 }} />);
  const items: MenuProps['items'] = [
    {
      type: 'group', label: 'Встроенные виды',
      children: BUILTIN_VIEWS.map((b) => ({
        key: `builtin:${b.id}`, icon: check(viewRef === `builtin:${b.id}`),
        label: b.plotsOnly ? `${b.name} · только графики` : b.name, onClick: () => actions.applyBuiltin(b.id),
      })),
    },
    ...(store.views.length ? [{
      type: 'group' as const, label: 'Мои виды',
      children: store.views.map((v) => ({
        key: `user:${v.id}`, icon: check(viewRef === `user:${v.id}`),
        label: `${v.name}${store.startupViewId === v.id ? ' · при входе' : ''}`, onClick: () => actions.applyPersonal(v.id),
      })),
    }] : []),
    { type: 'divider' },
    { key: 'save', label: 'Сохранить как…', onClick: openSave, disabled: store.views.length >= MAX_VIEWS && storageAvailable },
    ...(personal ? [
      { key: 'update', label: `Обновить «${personal.name}»`, disabled: !modified, onClick: () => actions.update(personal.id) },
      { key: 'rename', label: 'Переименовать…', onClick: () => openRename(personal.id, personal.name) },
      {
        key: 'startup', label: store.startupViewId === personal.id ? 'Не использовать при входе' : 'Использовать при входе',
        onClick: () => actions.setStartup(store.startupViewId === personal.id ? null : personal.id),
      },
      { key: 'delete', label: 'Удалить…', danger: true, onClick: () => confirmDelete(personal.id, personal.name) },
    ] : []),
    { key: 'reset', label: 'Сбросить вид', onClick: actions.reset },
    { type: 'divider' },
    { key: 'classic', label: 'Открыть прежний экран', onClick: () => nav(CLASSIC_ENGINEER_PATH) },
  ];

  return (
    <header className="cb-header">
      <h1 className="cb-title">Мониторинг ТСН</h1>
      <div className="cb-header-right">
        <Tooltip title={`${CONN[connection].tip}${lastSuccess && TRANSPORT_FAILED.includes(connection) ? `. Последнее успешное обновление ${new Date(lastSuccess).toLocaleTimeString('ru-RU')} (время компьютера)` : ''}`}>
          <span className={`cb-conn ${connection}`} role="status" data-testid="connection" tabIndex={0}>
            <span className="dot" aria-hidden="true" />{CONN[connection].text}
          </span>
        </Tooltip>
        {TRANSPORT_FAILED.includes(connection) && (
          <span className="cb-lastok" data-testid="last-success">
            {lastSuccess ? <>Обновлено в <span className="mono">{new Date(lastSuccess).toLocaleTimeString('ru-RU')}</span></> : 'Данные ещё не получены'}
          </span>
        )}
        <span className="cb-modeltime"><span>Время модели</span><time className="mono" dateTime={modelTo ?? undefined} data-testid="model-time">{mskStamp(modelTo)}</time></span>
        <Dropdown trigger={['click']} open={menuOpen} onOpenChange={setMenuOpen} placement="bottomRight"
          overlayClassName="cb-view-menu"
          dropdownRender={(menu) => (
            <div className="cb-view-pop">
              {cloneElement(menu as ReactElement<{ style?: object }>, { style: { boxShadow: 'none' } })}
              <div className="cb-view-note">{storageAvailable ? 'Сохранено в этом браузере' : 'Настройки действуют до закрытия страницы'}</div>
            </div>
          )}
          menu={{ items }}>
          <Button className="cb-view-btn" aria-haspopup="menu" aria-expanded={menuOpen} data-testid="view-menu">
            Вид · {viewName}{modified && <span className="badge">Изменён</span>} <DownOutlined aria-hidden />
          </Button>
        </Dropdown>
      </div>
      <Modal open={!!dialog} title={dialog?.kind === 'rename' ? 'Переименовать вид' : 'Сохранить вид'} okText="Сохранить" cancelText="Отмена"
        onOk={submit} onCancel={() => setDialog(null)} destroyOnClose okButtonProps={{ disabled: touched && !!error }}>
        <Form layout="vertical" onFinish={submit}>
          <Form.Item label="Название" validateStatus={touched && error ? 'error' : undefined} help={touched && error ? error : `До ${MAX_NAME} символов`}>
            <Input autoFocus value={name} maxLength={MAX_NAME + 10} onChange={(e) => { setName(e.target.value); setTouched(true); }} onPressEnter={submit} />
          </Form.Item>
          {dialog?.kind === 'save' && <Checkbox checked={startup} onChange={(e) => setStartup(e.target.checked)}>Использовать при входе</Checkbox>}
          <p className="hint" style={{ marginTop: 12 }}>
            {storageAvailable ? 'Сохранено в этом браузере: столбцы, графики, их порядок, сортировка, число строк и длительность. Показания, поиск и периоды не сохраняются.'
              : 'Хранилище браузера недоступно. Настройки действуют до закрытия страницы.'}
          </p>
        </Form>
      </Modal>
    </header>
  );
}
