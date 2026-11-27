#!/usr/bin/env python3
"""Shattered Pixel Dungeon co-op relay.

A dumb message forwarder keyed by room code. Two game clients connect,
one creates a room and gets a 6-character code, the other joins with
that code, and from then on every line either side sends is forwarded
verbatim to the other side. The relay understands nothing about the
game protocol; it only routes newline-delimited messages.

Protocol (one JSON object per line):
  -> {"type":"create"}            <- {"type":"created","room":"XXXXXX"}
  -> {"type":"join","room":"XX"}  <- {"type":"joined","room":"XXXXXX"}
                                     or {"type":"error","error":"..."}
  After joining, lines are forwarded verbatim. When a peer disconnects
  the other side receives {"type":"peer_left"} and when the second
  peer joins it receives {"type":"peer_joined"}.

Stdlib only. Run: python3 relay.py [port]   (default 9001)
"""

import json
import secrets
import socket
import sys
import threading

CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"  # no 0/O/1/I/L
MAX_PEERS_PER_ROOM = 2

rooms = {}  # room code -> list of Peer
rooms_lock = threading.Lock()


def gen_code():
    while True:
        code = "".join(secrets.choice(CODE_ALPHABET) for _ in range(6))
        with rooms_lock:
            if code not in rooms:
                rooms[code] = []
                return code


class Peer:
    def __init__(self, conn, addr):
        self.conn = conn
        self.addr = addr
        self.room = None
        self.send_lock = threading.Lock()

    def send_line(self, line):
        with self.send_lock:
            self.conn.sendall((line + "\n").encode("utf-8"))

    def send_obj(self, obj):
        self.send_line(json.dumps(obj))


def room_peers(code):
    with rooms_lock:
        return list(rooms.get(code, []))


def cleanup(peer):
    code = peer.room
    if code is None:
        return
    peer.room = None
    with rooms_lock:
        members = rooms.get(code)
        if members and peer in members:
            members.remove(peer)
        if members is not None and not members:
            del rooms[code]
    for other in room_peers(code):
        try:
            other.send_obj({"type": "peer_left"})
        except Exception:
            pass
    try:
        peer.conn.close()
    except Exception:
        pass


def handle(peer):
    try:
        stream = peer.conn.makefile("r", encoding="utf-8", newline="\n")
        for raw in stream:
            line = raw.strip()
            if not line:
                continue
            if peer.room is None:
                try:
                    msg = json.loads(line)
                except Exception:
                    peer.send_obj({"type": "error", "error": "bad_json"})
                    continue
                kind = msg.get("type")
                if kind == "create":
                    code = gen_code()
                    with rooms_lock:
                        rooms[code].append(peer)
                    peer.room = code
                    peer.send_obj({"type": "created", "room": code})
                elif kind == "join":
                    code = str(msg.get("room", "")).strip().upper()
                    error = None
                    with rooms_lock:
                        members = rooms.get(code)
                        if members is None:
                            error = "no_such_room"
                        elif len(members) >= MAX_PEERS_PER_ROOM:
                            error = "room_full"
                        else:
                            members.append(peer)
                    if error:
                        peer.send_obj({"type": "error", "error": error})
                        continue
                    peer.room = code
                    peer.send_obj({"type": "joined", "room": code})
                    for other in room_peers(code):
                        if other is not peer:
                            try:
                                other.send_obj({"type": "peer_joined"})
                            except Exception:
                                pass
                else:
                    peer.send_obj({"type": "error", "error": "expected_create_or_join"})
            else:
                for other in room_peers(peer.room):
                    if other is not peer:
                        try:
                            other.send_line(line)
                        except Exception:
                            pass
    except Exception:
        pass
    finally:
        cleanup(peer)


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 9001
    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind(("0.0.0.0", port))
    server.listen(64)
    print(f"spd relay listening on 0.0.0.0:{port}", flush=True)
    while True:
        conn, addr = server.accept()
        conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        threading.Thread(target=handle, args=(Peer(conn, addr),), daemon=True).start()


if __name__ == "__main__":
    main()
