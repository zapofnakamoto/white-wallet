"""
A SOCKS5 proxy for the regtest stack, standing in for Tor: it resolves the name it is asked for through the stack's own
DNS, where the fourth mint answers to an onion name (a network alias), so the app reaches that mint the way it reaches
an onion service through Tor: by name, through SOCKS, never resolving it itself. No Tor network is involved: the
`tor` profile runs a real Tor publishing the same name, for walks with the app's own Tor.

The stack's own public names (localhost:8110-8113, as a phone sees them over adb reverse) lead to those services, so
"Connect through Tor" can send everything through here as well.

CONNECT only, no authentication (RFC 1928). Listens on 0.0.0.0:8119 inside the stack.
"""

import asyncio
import ipaddress
import socket
import struct

PORT = 8119
# localhost:<port> as a phone sees the stack, to the service inside it.
LOCAL = {8110: "faucet", 8111: "mint", 8112: "mint2", 8113: "mint3"}


async def pipe(reader, writer):
    try:
        while data := await reader.read(65536):
            writer.write(data)
            await writer.drain()
    except (ConnectionError, asyncio.CancelledError):
        pass
    finally:
        writer.close()


async def reply(writer, code):
    # The bound address is not used by clients: zeros.
    writer.write(struct.pack("!BBBB4sH", 5, code, 0, 1, b"\0\0\0\0", 0))
    await writer.drain()


async def serve(reader, writer):
    try:
        version, count = await reader.readexactly(2)
        methods = await reader.readexactly(count)
        if version != 5 or 0 not in methods:
            writer.write(b"\x05\xff")
            return writer.close()
        writer.write(b"\x05\x00")
        version, command, _, kind = await reader.readexactly(4)
        if kind == 1:
            host = str(ipaddress.IPv4Address(await reader.readexactly(4)))
        elif kind == 3:
            host = (await reader.readexactly((await reader.readexactly(1))[0])).decode()
        elif kind == 4:
            host = str(ipaddress.IPv6Address(await reader.readexactly(16)))
        else:
            return await reply(writer, 8)
        (port,) = struct.unpack("!H", await reader.readexactly(2))
        if command != 1:
            return await reply(writer, 7)
        if host in ("localhost", "127.0.0.1") and port in LOCAL:
            host = LOCAL[port]
        try:
            upstream_reader, upstream_writer = await asyncio.open_connection(host, port, family=socket.AF_INET)
        except OSError as e:
            print(f"no route to {host}:{port}: {e}", flush=True)
            return await reply(writer, 4)
        print(f"{host}:{port}", flush=True)
        await reply(writer, 0)
        await asyncio.gather(pipe(reader, upstream_writer), pipe(upstream_reader, writer))
    except (asyncio.IncompleteReadError, ConnectionError):
        writer.close()


async def main():
    server = await asyncio.start_server(serve, "0.0.0.0", PORT)
    print(f"SOCKS5 on :{PORT}", flush=True)
    async with server:
        await server.serve_forever()


asyncio.run(main())
