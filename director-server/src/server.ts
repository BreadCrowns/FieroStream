import express from 'express';
import fs from 'fs';
import http from 'http';
import path from 'path';
import { WebSocketServer, WebSocket } from 'ws';

const PORT = Number(process.env.PORT ?? 8080);
const AUTH_TOKEN = process.env.DIRECTOR_TOKEN ?? '';

interface RoomClients {
  streamer: WebSocket | null;
  directors: Set<WebSocket>;
  lastState: string | null;
}

const rooms = new Map<string, RoomClients>();

function getRoom(roomId: string): RoomClients {
  let room = rooms.get(roomId);
  if (!room) {
    room = { streamer: null, directors: new Set(), lastState: null };
    rooms.set(roomId, room);
  }
  return room;
}

function sendJson(ws: WebSocket | null, payload: unknown) {
  if (ws && ws.readyState === WebSocket.OPEN) {
    ws.send(typeof payload === 'string' ? payload : JSON.stringify(payload));
  }
}

function broadcastDirectors(room: RoomClients, payload: unknown) {
  const msg = typeof payload === 'string' ? payload : JSON.stringify(payload);
  for (const dir of room.directors) {
    if (dir.readyState === WebSocket.OPEN) {
      dir.send(msg);
    }
  }
}

const app = express();
app.use(express.json({ limit: '1mb' }));
app.use(express.static(path.join(__dirname, '..', 'public')));

const LOG_DIR = path.join(__dirname, '..', 'logs');
const LOG_FILE = path.join(LOG_DIR, 'device-logs.jsonl');
const CRASH_FILE = path.join(LOG_DIR, 'last-crash.txt');
fs.mkdirSync(LOG_DIR, { recursive: true });

app.post('/api/logs', (req, res) => {
  const body = req.body ?? {};
  const entries = Array.isArray(body.entries) ? body.entries : [body];
  const roomId = String(body.room || 'fiero-1');
  const room = rooms.get(roomId);

  const lines: string[] = [];
  for (const e of entries) {
    const entry = {
      ts: e.ts ?? Date.now(),
      iso: new Date(e.ts ?? Date.now()).toISOString(),
      level: String(e.level ?? 'INFO'),
      tag: String(e.tag ?? 'App'),
      message: String(e.message ?? ''),
      device: String(body.device ?? e.device ?? 'pixel10')
    };
    lines.push(JSON.stringify(entry));
    if (entry.level === 'CRASH') {
      fs.writeFileSync(CRASH_FILE, `[${entry.iso}] ${entry.tag}\n${entry.message}\n`, 'utf8');
    }
    if (room) {
      broadcastDirectors(room, { type: 'device_log', entry });
    }
  }
  if (lines.length > 0) {
    fs.appendFileSync(LOG_FILE, lines.join('\n') + '\n', 'utf8');
  }
  res.json({ ok: true, count: lines.length });
});

app.get('/api/logs', (_req, res) => {
  let entries: unknown[] = [];
  if (fs.existsSync(LOG_FILE)) {
    const raw = fs.readFileSync(LOG_FILE, 'utf8').trim().split('\n').filter(Boolean);
    entries = raw.slice(-200).map((line) => {
      try { return JSON.parse(line); } catch { return { message: line }; }
    });
  }
  const lastCrash = fs.existsSync(CRASH_FILE) ? fs.readFileSync(CRASH_FILE, 'utf8') : null;
  res.json({ entries, lastCrash });
});

app.get('/health', (_req, res) => {
  res.json({ ok: true, rooms: rooms.size });
});

const server = http.createServer(app);
const wss = new WebSocketServer({ server, path: '/ws' });

wss.on('connection', (ws, req) => {
  const url = new URL(req.url ?? '/', `http://${req.headers.host ?? 'localhost'}`);
  const role = url.searchParams.get('role');
  const roomId = url.searchParams.get('room') || 'fiero-1';
  const token = url.searchParams.get('token') || '';

  if (AUTH_TOKEN && token !== AUTH_TOKEN) {
    ws.close(4001, 'Unauthorized');
    return;
  }

  if (role !== 'streamer' && role !== 'director') {
    ws.close(4000, 'Invalid role');
    return;
  }

  const room = getRoom(roomId);

  if (role === 'streamer') {
    if (room.streamer && room.streamer.readyState === WebSocket.OPEN) {
      room.streamer.close(4002, 'Replaced by new streamer');
    }
    room.streamer = ws;
    broadcastDirectors(room, { type: 'streamer_presence', online: true });

    ws.on('message', (data) => {
      const text = data.toString();
      try {
        const parsed = JSON.parse(text);
        if (parsed.type === 'state_update') {
          room.lastState = text;
        }
      } catch {
        // forward raw if non-JSON
      }
      broadcastDirectors(room, text);
    });

    ws.on('close', () => {
      if (room.streamer === ws) {
        room.streamer = null;
        broadcastDirectors(room, { type: 'streamer_presence', online: false });
      }
    });
  } else {
    room.directors.add(ws);
    sendJson(ws, {
      type: 'streamer_presence',
      online: Boolean(room.streamer && room.streamer.readyState === WebSocket.OPEN),
    });
    if (room.lastState) {
      sendJson(ws, room.lastState);
    }

    ws.on('message', (data) => {
      const text = data.toString();
      if (!room.streamer || room.streamer.readyState !== WebSocket.OPEN) {
        sendJson(ws, { type: 'error', message: 'Streamer is offline' });
        return;
      }
      sendJson(room.streamer, text);
    });

    ws.on('close', () => {
      room.directors.delete(ws);
    });
  }
});

server.listen(PORT, () => {
  console.log(`FieroStream Director listening on http://localhost:${PORT}`);
});
