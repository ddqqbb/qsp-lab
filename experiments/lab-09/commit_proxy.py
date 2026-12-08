#!/usr/bin/env python3
"""One-connection LAB-09 PostgreSQL COMMIT fault injector, loopback only.

Use JDBC sslmode=disable&preferQueryMode=simple. Startup and SCRAM messages
pass through without inspection or logging of their payloads. Only a standalone
simple-query COMMIT is recognized; this is not a general PostgreSQL proxy.
"""
import argparse
import collections
import json
import os
from pathlib import Path
import socket
import struct
import threading
import time


MAX_FRAME = 16 * 1024 * 1024


def atomic_json(path, value):
    temporary = path.with_name(path.name + ".tmp")
    with temporary.open("w", encoding="utf-8") as stream:
        json.dump(value, stream, indent=2, sort_keys=True)
        stream.write("\n")
    temporary.replace(path)


def read_exact(stream, length):
    chunks = []
    remaining = length
    while remaining:
        part = stream.recv(remaining)
        if not part:
            raise EOFError
        chunks.append(part)
        remaining -= len(part)
    return b"".join(chunks)


def read_frame(stream):
    header = read_exact(stream, 5)
    length = struct.unpack("!I", header[1:])[0]
    if not 4 <= length <= MAX_FRAME:
        raise ValueError("invalid frame length")
    payload = read_exact(stream, length - 4)
    return header[:1], payload, header + payload


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--target-port", required=True, type=int)
    parser.add_argument("--mode", required=True, choices=("drop-response", "drop-request"))
    parser.add_argument("--evidence", required=True, type=Path)
    parser.add_argument("--ready", required=True, type=Path)
    args = parser.parse_args()
    if not 1 <= args.target_port <= 65535:
        parser.error("target port must be a TCP port")
    # Refuse stale output files; each injection has its own evidence identity.
    if args.evidence.exists() or args.ready.exists():
        parser.error("evidence and ready paths must not already exist")
    os.umask(0o077)
    state = {
        "mode": args.mode,
        "target": {"host": "127.0.0.1", "port": args.target_port},
        "proxy_pid": os.getpid(),
        "startup_forwarded": False,
        "commit_seen": False,
        "commit_forwarded": False,
        "commit_command_complete_seen": False,
        "commit_success_response_forwarded": False,
        "injection_hit": False,
        "events": [],
        "message_tags": {"frontend": {}, "backend": {}},
        "errors": [],
    }
    lock = threading.Lock()
    stop = threading.Event()
    sockets = []
    counts = {"frontend": collections.Counter(), "backend": collections.Counter()}

    def event(name, **changes):
        with lock:
            state.update(changes)
            state["events"].append({"event": name, "monotonic_ns": time.monotonic_ns()})
            atomic_json(args.evidence, state)

    def tag(direction, value):
        # PostgreSQL protocol tags only; never query/authentication payloads.
        with lock:
            label = value.decode("ascii", errors="replace")
            counts[direction][label] += 1
            state["message_tags"][direction] = dict(counts[direction])

    def close_pair():
        stop.set()
        for stream in sockets:
            try:
                stream.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass

    def relay_error(direction, error):
        if not stop.is_set():
            with lock:
                # Exception class only, so server error text cannot expose data.
                state["errors"].append({"direction": direction, "type": type(error).__name__})
            event("relay_ended_before_injection")
            close_pair()

    def frontend(client, server):
        try:
            while not stop.is_set():
                kind, payload, frame = read_frame(client)
                tag("frontend", kind)
                is_commit = kind == b"Q" and payload.rstrip(b"\0").strip().rstrip(b";").strip().upper() == b"COMMIT"
                if is_commit:
                    event("frontend_COMMIT_observed", commit_seen=True)
                    if args.mode == "drop-request":
                        event("COMMIT_request_not_forwarded", injection_hit=True)
                        close_pair()
                        return
                    event("COMMIT_request_forwarding")
                server.sendall(frame)
                if is_commit:
                    # sendall returning alone does not prove database commit;
                    # that independent evidence is the backend COMMIT tag.
                    event("COMMIT_request_sent", commit_forwarded=True)
        except (EOFError, OSError, ValueError) as error:
            relay_error("frontend", error)

    def backend(server, client):
        try:
            while not stop.is_set():
                kind, payload, frame = read_frame(server)
                tag("backend", kind)
                # Consume the actual backend success tag, then discard it. The
                # client receives neither this CommandComplete nor ReadyForQuery.
                if kind == b"C" and payload == b"COMMIT\0" and state["commit_seen"]:
                    event("backend_COMMIT_CommandComplete_observed", commit_command_complete_seen=True)
                    if args.mode == "drop-response":
                        event("COMMIT_success_response_discarded", injection_hit=True)
                        close_pair()
                        return
                    event("COMMIT_success_response_forwarding", commit_success_response_forwarded=True)
                client.sendall(frame)
        except (EOFError, OSError, ValueError) as error:
            relay_error("backend", error)

    try:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
            listener.bind(("127.0.0.1", 0))
            listener.listen(1)
            listener.settimeout(60)
            address, port = listener.getsockname()
            event("listening")
            atomic_json(args.ready, {"host": address, "port": port, "pid": os.getpid(), "mode": args.mode})
            client, peer = listener.accept()
            if peer[0] != "127.0.0.1":
                client.close()
                raise ValueError("non-loopback client")
        with client, socket.create_connection(("127.0.0.1", args.target_port), timeout=30) as server:
            sockets.extend((client, server))
            client.settimeout(30)
            server.settimeout(30)
            # Protocol 3 startup packet has no message tag. SSLRequest is refused:
            # callers must explicitly disable SSL on this loopback-only test path.
            header = read_exact(client, 4)
            length = struct.unpack("!I", header)[0]
            if not 8 <= length <= MAX_FRAME:
                raise ValueError("invalid startup length")
            startup = read_exact(client, length - 4)
            if startup[:4] != struct.pack("!I", 196608):
                raise ValueError("only plaintext protocol-3 startup supported")
            server.sendall(header + startup)
            event("startup_forwarded", startup_forwarded=True)
            workers = [threading.Thread(target=frontend, args=(client, server)),
                       threading.Thread(target=backend, args=(server, client))]
            for worker in workers:
                worker.start()
            for worker in workers:
                worker.join(35)
            if any(worker.is_alive() for worker in workers):
                event("relay_timeout")
                close_pair()
                for worker in workers:
                    worker.join(2)
    except (EOFError, OSError, ValueError) as error:
        with lock:
            state["errors"].append({"direction": "setup", "type": type(error).__name__})
        close_pair()
    finally:
        event("proxy_finished")
    print(json.dumps({"mode": args.mode, "injection_hit": state["injection_hit"]}))
    return 0 if state["injection_hit"] else 2


if __name__ == "__main__":
    raise SystemExit(main())
