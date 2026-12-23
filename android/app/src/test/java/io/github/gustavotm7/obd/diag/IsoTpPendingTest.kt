package io.github.gustavotm7.obd.diag

import org.junit.Assert.assertEquals
import org.junit.Test

class IsoTpPendingTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16) }

    @Test fun pendingIsSkippedWhenTheAnswerFollows() {
        assertEquals(hex("54"), IsoTp.reassemble(listOf("7F 14 78", "7F 14 78", "54")))
        assertEquals(hex("59 02 FF"), IsoTp.reassemble(listOf("7D9 03 7F 19 78 00 00 00 00", "7D9 03 59 02 FF 00 00 00 00")))
        assertEquals(hex("59 02 FF 50 12 00 2F"), IsoTp.reassemble(listOf("7F 19 78", "007", "0: 59 02 FF 50 12 00", "1: 2F 00 00 00 00 00 00")))
    }

    @Test fun onlyPendingIsReportedAsPending() {
        assertEquals(true, IsoTp.isPending(IsoTp.reassemble(listOf("7F 19 78"))))
        assertEquals(false, IsoTp.isPending(IsoTp.reassemble(listOf("7F 19 11"))))
    }

    /** Data that happens to contain 7F xx 78 inside a longer message must survive. */
    @Test fun dataThatLooksLikePendingIsKept() {
        assertEquals(
            hex("62 F1 87 41 42 43 44 45 7F 10 78"),
            IsoTp.reassemble(listOf("00B", "0: 62 F1 87 41 42 43", "1: 44 45 7F 10 78 00 00")),
        )
    }
}
