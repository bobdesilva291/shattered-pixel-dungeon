/*
 * Pixel Dungeon
 * Copyright (C) 2012-2015 Oleg Dolya
 *
 * Shattered Pixel Dungeon
 * Copyright (C) 2014-2026 Evan Debenham
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>
 */

package com.shatteredpixel.shatteredpixeldungeon.coop;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

//multiplayer fork (phase 3): a minimal line-based TCP client for the
//co-op relay. One daemon reader thread delivers each newline-delimited
//message to the listener; sends are synchronized and may come from any
//thread. Knows nothing about the relay protocol or the session.
public class CoopNet {

	public interface Listener {
		void onLine(String line);
		void onDisconnect();
	}

	private final Socket socket;
	private final BufferedWriter out;
	private final Listener listener;
	private volatile boolean closed = false;
	private boolean disconnectFired = false;

	private CoopNet(Socket socket, Listener listener) throws IOException {
		this.socket = socket;
		this.listener = listener;
		this.out = new BufferedWriter(new OutputStreamWriter(
				socket.getOutputStream(), StandardCharsets.UTF_8));
	}

	public static CoopNet connect(String host, int port, Listener listener) throws IOException {
		Socket socket = new Socket(host, port);
		socket.setTcpNoDelay(true);
		//coop33 (W8): OS-level keepalive, so a dead peer link is eventually
		//noticed even without a FIN
		socket.setKeepAlive(true);
		CoopNet net = new CoopNet(socket, listener);

		Thread reader = new Thread(() -> {
			try {
				BufferedReader in = new BufferedReader(new InputStreamReader(
						socket.getInputStream(), StandardCharsets.UTF_8));
				String line;
				while ((line = in.readLine()) != null) {
					//coop33 (W8): a malformed or unexpected message
					//must never kill this thread with an uncaught
					//exception (fatal to the whole app on Android):
					//drop the line and keep reading
					try {
						listener.onLine(line);
					} catch (RuntimeException e) {
						//ignored: one bad line is not a disconnect
					}
				}
			} catch (IOException ignored) {
				//a failed read is a disconnect, handled below
			} finally {
				net.fireDisconnect();
			}
		}, "CoopNetReader");
		reader.setDaemon(true);
		reader.start();
		return net;
	}

	//writes one message (without its newline) and flushes. A failed
	//send is treated as a disconnect.
	public synchronized void send(String line) {
		if (closed) return;
		try {
			out.write(line);
			out.write("\n");
			out.flush();
		} catch (IOException e) {
			fireDisconnect();
			close();
		}
	}

	public void close() {
		closed = true;
		try {
			socket.close();
		} catch (IOException ignored) {
		}
	}

	private synchronized void fireDisconnect() {
		if (disconnectFired) return;
		disconnectFired = true;
		listener.onDisconnect();
	}
}
