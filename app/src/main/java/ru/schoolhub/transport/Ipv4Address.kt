package ru.schoolhub.transport

internal fun normalizeIpv4Address(input: String): String? {
    val parts = input.trim().split('.')
    if (parts.size != 4) return null

    val octets = mutableListOf<Int>()
    for (part in parts) {
        if (part.isEmpty() || part.any { it !in '0'..'9' }) return null
        val octet = part.toIntOrNull() ?: return null
        if (octet !in 0..255) return null
        octets += octet
    }
    return octets.joinToString(".")
}
