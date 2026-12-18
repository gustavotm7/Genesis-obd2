package io.github.gustavotm7.obd.safety

import io.github.gustavotm7.obd.elm.ElmParser

/** What the terminal may do with a typed command. */
sealed interface GuardDecision {
    /** The command as it will be sent (upper case, spaces kept between hex bytes). */
    val command: String

    data class Allowed(override val command: String) : GuardDecision

    /** Allowed only after the user confirms [warning]. */
    data class NeedsConfirm(override val command: String, val title: String, val warning: String) : GuardDecision

    data class Blocked(override val command: String, val reason: String) : GuardDecision
}

/**
 * Read-only by design: anything that could change a module, other than clearing codes after a
 * confirm dialog, is refused. Unknown services are refused too (default deny).
 */
object CommandGuard {

    private val HEX = Regex("^[0-9A-F]+$")

    /** Services that write, reset, unlock or reprogram a module, with the reason shown to the user. */
    private val BLOCKED_SERVICES: Map<Int, String> = mapOf(
        0x11 to "ECUReset (11) restarts a module, which can drop it off the bus while driving.",
        0x27 to "SecurityAccess (27) unlocks protected functions such as coding and flashing.",
        0x28 to "CommunicationControl (28) can silence a module's messages on the bus.",
        0x2E to "WriteDataByIdentifier (2E) writes values into a module.",
        0x2F to "InputOutputControl (2F) drives actuators (valves, pumps, lamps).",
        0x31 to "RoutineControl (31) starts routines such as bleeding or calibration.",
        0x34 to "RequestDownload (34) starts reprogramming a module.",
        0x35 to "RequestUpload (35) is part of memory transfer used for reprogramming.",
        0x36 to "TransferData (36) moves data for reprogramming.",
        0x37 to "RequestTransferExit (37) ends a reprogramming transfer.",
        0x3B to "WriteDataByLocalIdentifier (3B, KWP) writes values into a module.",
        0x3D to "WriteMemoryByAddress (3D) writes module memory directly.",
        0x85 to "ControlDTCSetting (85) stops a module from storing fault codes.",
        0x08 to "OBD mode 08 controls on-board systems (actuator test).",
    )

    /** Read-only services allowed with any arguments. */
    private val ALLOWED_SERVICES: Map<Int, String> = mapOf(
        0x01 to "OBD current data",
        0x02 to "OBD freeze frame",
        0x03 to "OBD stored codes",
        0x07 to "OBD pending codes",
        0x09 to "OBD vehicle information",
        0x0A to "OBD permanent codes",
        0x18 to "KWP read DTCs by status",
        0x1A to "KWP read ECU identification",
        0x21 to "KWP read data by local ID",
        0x19 to "UDS read DTC information",
        0x22 to "UDS read data by identifier",
        0x3E to "Tester present",
    )

    fun check(input: String): GuardDecision {
        val trimmed = input.trim()
        val norm = ElmParser.normalise(trimmed)

        if (norm.isEmpty()) {
            return GuardDecision.Blocked(
                "",
                "Empty command. On an ELM327 a bare return repeats the previous command, " +
                    "which could resend something you did not mean to repeat.",
            )
        }
        if (norm.startsWith("AT")) return checkAt(norm)
        if (norm.startsWith("ST")) {
            return GuardDecision.Blocked(norm, "ST commands are for STN chips; this adapter is an ELM327 clone.")
        }
        if (!HEX.matches(norm)) {
            return GuardDecision.Blocked(norm, "Not an AT command or hex bytes.")
        }
        if (norm.length % 2 != 0) {
            return GuardDecision.Blocked(norm, "Hex requests need whole bytes (an even number of digits).")
        }
        return checkService(norm)
    }

    private fun checkAt(norm: String): GuardDecision {
        val body = norm.removePrefix("AT")
        return when {
            body.startsWith("CM") || body.startsWith("CF") -> GuardDecision.Blocked(
                norm,
                "ATCM/ATCF lock up this Veepeak clone (it stops answering until power-cycled). " +
                    "Use ATCRA to filter by ID instead.",
            )
            body.startsWith("MA") || body.startsWith("MR") || body.startsWith("MT") -> GuardDecision.Blocked(
                norm,
                "Monitoring floods the adapter (BUFFER FULL) and must be stopped correctly. " +
                    "It runs only from the wheel monitor and CAN explorer, which filter to one ID.",
            )
            body == "CRA" -> GuardDecision.Blocked(
                norm,
                "This adapter rejects ATCRA without an ID. To clear filters, send ATD and re-initialise.",
            )
            body.startsWith("PP") -> GuardDecision.NeedsConfirm(
                norm,
                "Change adapter memory?",
                "ATPP commands change the adapter's stored settings and survive power-off. " +
                    "A wrong value can stop the adapter from connecting.",
            )
            body.startsWith("BRD") || body.startsWith("BRT") -> GuardDecision.Blocked(
                norm,
                "Changing the adapter's serial baud rate can make it unreachable over Bluetooth.",
            )
            else -> GuardDecision.Allowed(norm)
        }
    }

    private fun checkService(norm: String): GuardDecision {
        val bytes = norm.chunked(2).map { it.toInt(16) }
        val spaced = norm.chunked(2).joinToString(" ")
        val sid = bytes[0]
        val args = bytes.drop(1)

        BLOCKED_SERVICES[sid]?.let {
            return GuardDecision.Blocked(spaced, "$it This app is read-only, so it never sends it.")
        }

        return when (sid) {
            0x04 -> if (args.isEmpty()) {
                GuardDecision.NeedsConfirm(
                    spaced,
                    "Clear engine codes?",
                    "Mode 04 erases engine fault codes, freeze frame data and readiness monitors. " +
                        "Readiness will show 'not complete' until the car has done its drive cycles.",
                )
            } else {
                GuardDecision.Blocked(spaced, "Mode 04 takes no arguments.")
            }
            0x14 -> when (args) {
                listOf(0xFF, 0x00) -> GuardDecision.NeedsConfirm(
                    spaced,
                    "Clear module codes (KWP)?",
                    "KWP 14 FF 00 erases all stored fault codes in the addressed module. " +
                        "Read and save them first.",
                )
                listOf(0xFF, 0xFF, 0xFF) -> GuardDecision.NeedsConfirm(
                    spaced,
                    "Clear module codes (UDS)?",
                    "UDS 14 FF FF FF erases all stored fault codes in the addressed module. " +
                        "Read and save them first.",
                )
                else -> GuardDecision.Blocked(
                    spaced,
                    "Only the full clears 14 FF 00 (KWP) and 14 FF FF FF (UDS) are allowed.",
                )
            }
            0x10 -> when (args) {
                listOf(0x01), listOf(0x03) -> GuardDecision.Allowed(spaced)
                else -> GuardDecision.Blocked(
                    spaced,
                    "Only the default (10 01) and extended (10 03) sessions are allowed; " +
                        "other sessions are used for programming.",
                )
            }
            in ALLOWED_SERVICES -> GuardDecision.Allowed(spaced)
            else -> GuardDecision.Blocked(
                spaced,
                "Service %02X is not on the read-only allow list.".format(sid),
            )
        }
    }
}
