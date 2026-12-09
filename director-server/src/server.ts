import express from 'express';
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
app.use(express.static(path.join(__dirname, '..', 'public')));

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
