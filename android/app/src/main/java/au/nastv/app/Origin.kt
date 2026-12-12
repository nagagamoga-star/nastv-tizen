package au.nastv.app

/**
 * Where a playable row came from. [Phone] is a MediaStore id on this handset.
 * [Files] is an opaque share id that only the NasTV server may open.
 * [Dlna] is an address the NAS media server already published.
 *
 * [LocalHttp] serves a byte stream only for [Phone]. A Files id never becomes one.
 */
sealed class Origin {
    data class Phone(val id: String) : Origin()
    data class Files(val id: String) : Origin()
    data class Dlna(val url: String) : Origin()
}

object OriginGate {
    /** Phone tokens are hashes of `local:` MediaStore ids. Anything else is refused. */
    fun isPhoneItemId(id: String): Boolean = id.startsWith("local:")

    /**
     * Resolve a request token. A registered phone item comes back as [Origin.Phone].
     * Every other token, including a NAS Files id, comes back as [Origin.Files]
     * so the HTTP server cannot stream it.
     */
    fun classify(token: String, phones: Map<String, Origin.Phone>): Origin {
        val phone = phones[token]
        if (phone != null && isPhoneItemId(phone.id)) return phone
        return Origin.Files(token)
    }

    /** The only origin [LocalHttp] may turn into a body. */
    fun serve(origin: Origin?, openPhone: (Origin.Phone) -> LocalSource?): LocalSource? {
        val phone = origin as? Origin.Phone ?: return null
        if (!isPhoneItemId(phone.id)) return null
        return openPhone(phone)
    }

    /** Files playback is a command to the server. This phone is never a target. */
    fun thisPhoneEnabled(source: String): Boolean = source != "files"

    /** Movies and Shows are the same share as Files. This phone stays off for all three. */
    fun phoneChoiceDisabled(mode: String): Boolean =
        mode == "files" || mode == "movies" || mode == "shows"
}
