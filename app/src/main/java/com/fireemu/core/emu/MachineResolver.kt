package com.fireemu.core.emu

/**
 * Resolves the QEMU machine name to actually request from a backend.
 *
 * The firmware-derived "requested" machine is a device codename hint
 * (e.g. "flame", "emulator"), not necessarily a machine the linked
 * core implements. The native adapter, for example, implements only
 * the generic ARM `virt` machine. Honoring the codename blindly would
 * make every boot attempt fail with "unsupported machine" even when
 * the core could at least try the generic machine — and silently
 * substituting a different machine for a retail device would be
 * dishonest.
 *
 * Rules (first match wins):
 *  1. The requested machine itself, if the backend advertises it
 *     (case-insensitive; the backend's own spelling is returned).
 *  2. The backend's generic `virt` machine, if advertised.
 *  3. The backend's first advertised machine.
 *  4. The requested machine unchanged, when the backend advertises
 *     nothing (stub/unlinked core) — the start then fails honestly
 *     at the backend layer instead of pretending a machine exists.
 *
 * Note this only picks a machine *name*. Whether a given firmware
 * may be boot-tested on that machine is the compatibility checker's
 * decision (retail codenames stay blocked without an exact machine
 * model); this resolver never upgrades a verdict.
 */
object MachineResolver {

    fun resolve(requested: String, supportedMachines: List<String>): String {
        if (supportedMachines.isEmpty()) return requested
        supportedMachines.firstOrNull { it.equals(requested, ignoreCase = true) }?.let { return it }
        supportedMachines.firstOrNull { it.equals("virt", ignoreCase = true) }?.let { return it }
        return supportedMachines.first()
    }
}
