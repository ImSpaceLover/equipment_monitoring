import React from 'react';
import ReactDOM from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { App as AntApp, ConfigProvider } from 'antd';
import ruRU from 'antd/locale/ru_RU';
import { AuthProvider } from './auth';
import { initStomp } from './api/stomp';
import App from './App';
import '@fontsource/ibm-plex-sans/400.css';
import '@fontsource/ibm-plex-sans/500.css';
import '@fontsource/ibm-plex-sans/600.css';
import '@fontsource/ibm-plex-sans/700.css';
import '@fontsource/ibm-plex-mono/400.css';
import '@fontsource/ibm-plex-mono/500.css';
import './styles.css';

initStomp();

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <ConfigProvider locale={ruRU} theme={{
      token: {
        colorPrimary: '#135da5', colorText: '#14283e', colorTextSecondary: '#50657a', colorTextDescription: '#50657a', colorTextTertiary: '#50657a', colorBgLayout: '#f1f5f9',
        colorBorderSecondary: '#dce4ec', borderRadius: 6, fontFamily: 'Inter, "Segoe UI", Arial, sans-serif',
      },
      components: {
        Card: { bodyPadding: 20, headerHeight: 52 },
        Table: { headerBg: '#f1f5f9', headerColor: '#40566f', cellPaddingBlockSM: 10 },
        Tabs: { horizontalMargin: '0 0 16px 0' },
      },
    }}>
      <AntApp>
        <BrowserRouter>
          <AuthProvider>
            <App />
          </AuthProvider>
        </BrowserRouter>
      </AntApp>
    </ConfigProvider>
  </React.StrictMode>,
);
