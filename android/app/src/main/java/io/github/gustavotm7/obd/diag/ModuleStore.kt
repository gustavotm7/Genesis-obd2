package io.github.gustavotm7.obd.diag

/**

 * The modules found on each car, by VIN, and which ones the user wants in routine scans. After
 * the first full scan, later scans read only the chosen modules (seconds instead of a minute).
 * Storage is a plain key/value pair (SharedPreferences in the app, a map in tests).
 */
class ModuleStore(private val get: (String) -> String?, private val put: (String, String?) -> Unit) {
    data class Saved(val address: Address, val name: String, val protocol: String?, val selected: Boolean)

    data class Car(val modules: List<Saved>, val fullScanDone: Boolean)

    private fun key(vin: String) = "modules_" + vin.uppercase().filter { it.isLetterOrDigit() }

    fun load(vin: String?): Car? {
        if (vin.isNullOrBlank()) return null
        val text = get(key(vin)) ?: return null
        val lines = text.lines().filter { it.isNotBlank() }
        val full = lines.firstOrNull() == "#full"
        val mods = lines.filter { !it.startsWith("#") }.mapNotNull { l ->
            val f = l.split("\t")
            if (f.size < 5) null else Saved(Address(f[0], f[1]), f[2], f[3].ifEmpty { null }, f[4] == "1")
        }
        return Car(mods, full)
    }

    fun save(vin: String?, car: Car) {
        if (vin.isNullOrBlank()) return
        val body = (if (car.fullScanDone) "#full\n" else "") + car.modules.joinToString("\n") { m ->
            listOf(m.address.req, m.address.resp, m.name.replace("\t", " "), m.protocol.orEmpty(), if (m.selected) "1" else "0").joinToString("\t")
        }
        put(key(vin), body)
    }

    /**
     * Adds what a scan found. New modules are selected; known ones keep the user's choice and get
     * the newer name. A full scan marks the car as fully scanned.
     */
    fun merge(vin: String?, found: List<ModuleInfo>, full: Boolean): Car? {
        if (vin.isNullOrBlank()) return null
        val old = load(vin)
        val byReq = old?.modules?.associateBy { it.address }.orEmpty().toMutableMap()
        for (m in found) {
            val a = Address(m.req, m.resp)
            byReq[a] = Saved(a, m.name, m.protocol, byReq[a]?.selected ?: true)
        }
        val car = Car(byReq.values.sortedBy { it.address.req }, full || old?.fullScanDone == true)
        save(vin, car)
        return car
    }

    fun setSelected(vin: String?, address: Address, selected: Boolean): Car? {
        val car = load(vin) ?: return null
        val updated = car.copy(modules = car.modules.map { if (it.address == address) it.copy(selected = selected) else it })
        save(vin, updated)
        return updated
    }

    fun forget(vin: String?) {
        if (!vin.isNullOrBlank()) put(key(vin), null)
    }
}
