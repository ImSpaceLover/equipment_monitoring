// One shared STOMP client for the whole app.
import { Client, IMessage, StompSubscription } from '@stomp/stompjs';
import { getToken, onAuthChange } from './client';

export type StompStatus = 'disconnected' | 'connecting' | 'connected';
type Handler = (body: unknown, msg: IMessage) => void;

let client: Client | null = null;
let status: StompStatus = 'disconnected';
let clientToken: string | null = null;
const statusListeners = new Set<(s: StompStatus) => void>();
// topic -> handlers; subscriptions are re-created on every (re)connect
const handlers = new Map<string, Set<Handler>>();
const subs = new Map<string, StompSubscription>();

function setStatus(s: StompStatus) {
  status = s;
  statusListeners.forEach((l) => l(s));
}

function brokerUrl(token: string) {
  const proto = location.protocol === 'https:' ? 'wss' : 'ws';
  return `${proto}://${location.host}/ws?token=${encodeURIComponent(token)}`;
}

function subscribeTopic(topic: string) {
  if (!client || !client.connected || subs.has(topic)) return;
  const sub = client.subscribe(topic, (msg) => {
    let body: unknown = msg.body;
    try {
      body = JSON.parse(msg.body);
    } catch {
      /* plain text */
    }
    handlers.get(topic)?.forEach((h) => {
      try {
        h(body, msg);
      } catch (e) {
        console.error('STOMP handler error', topic, e);
      }
    });
  });
  subs.set(topic, sub);
}

function start() {
  const token = getToken();
  if (!token) return;
  clientToken = token;
  client = new Client({
    brokerURL: brokerUrl(token),
    connectHeaders: { Authorization: `Bearer ${token}` },
    reconnectDelay: 3000,
    heartbeatIncoming: 10000,
    heartbeatOutgoing: 10000,
    debug: () => {},
    beforeConnect: async () => {
      // always use the latest token (it may have been refreshed)
      const t = getToken();
      if (t && client) {
        client.brokerURL = brokerUrl(t);
        client.connectHeaders = { Authorization: `Bearer ${t}` };
        clientToken = t;
      }
      setStatus('connecting');
    },
    onConnect: () => {
      subs.clear();
      setStatus('connected');
      handlers.forEach((_, topic) => subscribeTopic(topic));
    },
    onWebSocketClose: () => {
      subs.clear();
      setStatus(client?.active ? 'connecting' : 'disconnected');
    },
    onStompError: (f) => console.warn('STOMP error', f.headers?.message),
  });
  setStatus('connecting');
  client.activate();
}

async function stop() {
  const c = client;
  client = null;
  clientToken = null;
  subs.clear();
  if (c) await c.deactivate();
  setStatus('disconnected');
}

/** Start/stop according to the auth state. Called once from main. */
export function initStomp() {
  const sync = () => {
    const t = getToken();
    if (!t) void stop();
    // a refreshed token is picked up by beforeConnect on the next reconnect
    else if (!client) start();
  };
  sync();
  onAuthChange(sync);
}

export function subscribe(topic: string, h: Handler): () => void {
  let set = handlers.get(topic);
  if (!set) handlers.set(topic, (set = new Set()));
  set.add(h);
  subscribeTopic(topic);
  return () => {
    const s = handlers.get(topic);
    if (!s) return;
    s.delete(h);
    if (s.size === 0) {
      handlers.delete(topic);
      const sub = subs.get(topic);
      subs.delete(topic);
      try {
        if (client?.connected) sub?.unsubscribe();
      } catch {
        /* ignore */
      }
    }
  };
}

export function getStompStatus() {
  return status;
}

export function onStompStatus(l: (s: StompStatus) => void): () => void {
  statusListeners.add(l);
  return () => statusListeners.delete(l);
}
