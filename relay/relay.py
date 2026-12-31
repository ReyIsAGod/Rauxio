#!/usr/bin/env python3
"""Rauxio relay. Forwards encrypted lines between phones; it never sees codes.

Run: python3 relay.py [port]
"""
import asyncio
import itertools
import sys

hosts = {}  # room -> (writer, pending replies)
ids = itertools.count()
LIMIT = 2_000_000


async def handle(reader, writer):
    rooms, pending = [], {}
    try:
        first = (await asyncio.wait_for(reader.readline(), 10)).decode().strip()
        kind, _, rest = first.partition(" ")
        if kind == "HOST":
            rooms = rest.split(",")[:2]
            for room in rooms:
                hosts[room] = (writer, pending)
            while line := await reader.readline():
                number, _, reply = line.decode().rstrip("\n").partition(" ")
                future = pending.pop(number, None)
                if future and not future.done():
                    future.set_result(reply)
        elif kind == "JOIN":
            room, _, payload = rest.partition(" ")
            if room in hosts:
                host, waiting = hosts[room]
                number = str(next(ids))
                future = waiting[number] = asyncio.get_running_loop().create_future()
                try:
                    host.write(f"{number} {payload}\n".encode())
                    await host.drain()
                    writer.write((await asyncio.wait_for(future, 8) + "\n").encode())
                    await writer.drain()
                finally:
                    waiting.pop(number, None)
    except (asyncio.TimeoutError, ConnectionError, ValueError):
        pass
    finally:
        for room in rooms:
            if hosts.get(room, (None,))[0] is writer:
                del hosts[room]
        writer.close()


async def main(port):
    server = await asyncio.start_server(handle, "0.0.0.0", port, limit=LIMIT)
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    asyncio.run(main(int(sys.argv[1]) if len(sys.argv) > 1 else 8765))
