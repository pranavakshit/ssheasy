package `in`.pranavakshit.easyssh

import `in`.pranavakshit.easyssh.ops.OpsParsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpsParsersTest {
    @Test
    fun parsesNetworkRatesPortsMemoryAndDockerStats() {
        val netRaw = """
            Inter-|   Receive                                                |  Transmit
             face |bytes    packets errs drop fifo frame compressed multicast|bytes    packets errs drop fifo colls carrier compressed
                lo: 1000 10 0 0 0 0 0 0 1000 10 0 0 0 0 0 0
            enp0s6: 10240 20 0 0 0 0 0 0 20480 30 0 0 0 0 0 0
            veth1a: 500 5 0 0 0 0 0 0 500 5 0 0 0 0 0 0
        """.trimIndent()
        val prev = mapOf("enp0s6" to (0L to 0L), "veth1a" to (500L to 500L))
        val (rows, curr) = OpsParsers.parseProcNetDev(netRaw, prev, 2.0)
        assertEquals(2, curr.size)
        assertEquals("enp0s6", rows.first().name)
        assertEquals(5120.0, rows.first().rxRateBps, 0.1)
        assertEquals(10240.0, rows.first().txRateBps, 0.1)

        val ssRaw = """
            Netid State Recv-Q Send-Q Local Address:Port Peer Address:Port Process
            tcp LISTEN 0 128 0.0.0.0:22 0.0.0.0:* users:(("sshd",pid=901,fd=3))
            tcp LISTEN 0 511 127.0.0.1:8088 0.0.0.0:* users:(("easyssh-server",pid=12,fd=4))
        """.trimIndent()
        val ports = OpsParsers.parseSsTulpn(ssRaw)
        assertEquals(2, ports.size)
        assertEquals(22, ports[0].port)
        assertEquals("sshd", ports[0].process)
        assertEquals(8088, ports[1].port)

        val memRaw = """
            MemTotal:       24576000 kB
            MemAvailable:   19200000 kB
            Cached:          2000000 kB
            Buffers:          500000 kB
            SwapTotal:       4096000 kB
            SwapFree:        4096000 kB
        """.trimIndent()
        val mem = OpsParsers.parseMemDetail(memRaw)
        assertEquals(24576000L * 1024L, mem.total)
        assertEquals((24576000L - 19200000L) * 1024L, mem.used)
        assertEquals(2000000L * 1024L, mem.cached)
        assertEquals(0L, mem.swapUsed)

        val ps = OpsParsers.parseDockerPs("""{"ID":"abc123def","Names":"/easyssh","Image":"easyssh:1.1","State":"running","Status":"Up 2h","Ports":"127.0.0.1:8088->8088/tcp","Labels":""}""")
        val merged = OpsParsers.mergeDockerStats(ps, """{"ID":"abc123def","CPUPerc":"1.25%","MemUsage":"42MiB / 12GiB"}""")
        assertTrue(merged.size == 1)
        assertEquals("1.25%", merged[0].cpuPct)
        assertEquals("42MiB / 12GiB", merged[0].memUsage)
    }
}
