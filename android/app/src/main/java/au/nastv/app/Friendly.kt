package au.nastv.app

/**
 * Plain-language messages for the status line. Raw exception names and
 * Media3 error codes never reach the screen.
 */
object Friendly {
    fun browseError(e: Throwable?): String {
        var cur: Throwable? = e
        var depth = 0
        while (cur != null && depth < 5) {
            when (cur) {
                is java.net.SocketTimeoutException ->
                    return "The NAS took too long to answer. Check it is on and DLNA is enabled."
                is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException ->
                    return "Could not reach the NAS. Check it is on and on the same Wi-Fi."
            }
            cur = cur.cause
            depth++
        }
        val msg = e?.message.orEmpty()
        // Messages the app wrote itself (not exception names) are already readable.
        if (msg.isNotBlank() && e is IllegalStateException) return msg
        if (e is java.io.IOException) return "Couldn't open that folder. Check the NAS is on and DLNA is enabled."
        return "Couldn't open that folder."
    }

    fun playbackError(codeName: String): String {
        val c = codeName.uppercase()
        return when {
            "NETWORK" in c || "TIMEOUT" in c ->
                "Couldn't reach the file. Check the NAS and Wi-Fi."
            "FILE_NOT_FOUND" in c || "BAD_HTTP_STATUS" in c ->
                "The file isn't there any more. Refresh the folder and try again."
            "DECODER" in c || "DECODING" in c || "CONTAINER" in c || "UNSUPPORTED" in c || "MALFORMED" in c ->
                "This phone can't play that file's format (video or audio codec)."
            else -> "Couldn't play that file."
        }
    }
}
