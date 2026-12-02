package whitewallet.lnurlcash.client

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A SOCKS5 server on a loopback port, as Tor's SOCKS port is to the app: it records each CONNECT (address type and name) and pipes the
 * connection to [targetPort] on loopback, whatever name was asked for.
 */
class FakeSocks5(private val targetPort: Int) : AutoCloseable {
    /** One CONNECT: [type] 0x03 for a name the proxy resolves, 0x01/0x04 for an address the client resolved. */
    data class Connect(val type: Int, val name: String, val port: Int)

    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int = server.localPort
    val connects: MutableList<Connect> = CopyOnWriteArrayList()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { client.use(::serve) }
            }
        }
    }

    private fun serve(client: Socket) {
        val input = DataInputStream(client.getInputStream())
        val output = client.getOutputStream()
        check(input.readUnsignedByte() == 5)
        input.readFully(ByteArray(input.readUnsignedByte()))
        output.write(byteArrayOf(5, 0))
        check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 1)
        input.readUnsignedByte()
        val type = input.readUnsignedByte()
        val name =
            when (type) {
                3 -> String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress
                else -> InetAddress.getByAddress(ByteArray(16).also(input::readFully)).hostAddress
            }
        val port = input.readUnsignedShort()
        connects += Connect(type, name, port)
        Socket(InetAddress.getLoopbackAddress(), targetPort).use { target ->
            output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
            val back = thread(isDaemon = true) { pipe(target.getInputStream(), output) }
            pipe(input, target.getOutputStream())
            back.join(1000)
        }
    }

    private fun pipe(from: InputStream, to: OutputStream) {
        runCatching { from.copyTo(to) }
        runCatching { to.flush() }
    }

    override fun close() = server.close()
}
