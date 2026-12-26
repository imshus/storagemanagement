package com.sift.clean

import java.util.Locale

/** Which category a file or an app belongs to. Plain Kotlin so it can be tested on a PC. */
object FileGroups {

    /** On a memory card: not part of the phone's own storage, and the trash (on the phone) cannot take it. */
    fun onCard(path: String) = path.startsWith("/storage/") && !path.startsWith("/storage/emulated/") && !path.startsWith("/storage/self/")

    private val APP_FOLDER = Regex("/Android/(?:media|data)/([^/]+)/", RegexOption.IGNORE_CASE)
    private val APPS = listOf(
        "instagram" to "Instagram", "snapchat" to "Snapchat", "telegram" to "Telegram", "facebook" to "Facebook",
        "youtube" to "YouTube", "snaptube" to "SnapTube", "sharechat" to "ShareChat", "inshot" to "InShot", "capcut" to "CapCut",
    )

    /** Photos and videos by where they came from: Camera, Screen recordings, Downloads, an app, or the folder's own name. */
    fun folder(path: String, camera: Boolean): String {
        if (camera) return "Camera"
        val dirs = path.split('/').filter { it.isNotEmpty() }.dropLast(1)
        val low = dirs.map { it.lowercase(Locale.ROOT) }
        if (low.any { it.replace(" ", "").replace("_", "").contains("screenrecord") }) return "Screen recordings"
        val app = APP_FOLDER.find(path)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        APPS.firstOrNull { (k, _) -> app?.contains(k) == true || low.any { k in it } }?.let { return it.second }
        if (low.any { it == "download" || it == "downloads" }) return "Downloads"
        // /storage/emulated/0/<folder>: files that lie in no folder have only those three.
        return if (dirs.size <= 3) "Main folder" else dirs.last()
    }

    val DOC_TYPES = listOf("PDF", "Word", "Excel", "PowerPoint", "Text and web")

    fun docType(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "pdf" -> "PDF"
        "doc", "docx", "odt", "rtf" -> "Word"
        "xls", "xlsx", "ods", "csv", "tsv" -> "Excel"
        "ppt", "pptx", "odp" -> "PowerPoint"
        "txt", "md", "htm", "html", "epub" -> "Text and web"
        else -> UNTAGGED.getValue(sentAs(ext))
    }

    /** Files the AI never reads, by what can be told without it. */
    const val SENT_PHOTO = "sent_photo"
    const val HIDDEN_PHOTO = "hidden_photo"
    val UNTAGGED = linkedMapOf(
        SENT_PHOTO to "Sent by you", HIDDEN_PHOTO to "Hidden from the gallery",
        "f_apk" to "Installer files (APK)", "f_zip" to "Zip and RAR files", "f_video" to "Videos",
        "f_photo" to "Photos", "f_audio" to "Audio", "f_other" to "Other file types",
    )

    /** WhatsApp sends any file as a "document". */
    private fun sentAs(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "apk", "xapk", "apks", "apkm", "aab" -> "f_apk"
        "zip", "rar", "7z", "tar", "gz" -> "f_zip"
        "mp4", "mkv", "mov", "avi", "3gp", "3g2", "webm", "m4v", "mpg", "mpeg", "ts", "mts", "m2ts", "flv", "wmv" -> "f_video"
        "jpg", "jpeg", "png", "webp", "gif", "heic", "bmp" -> "f_photo"
        "mp3", "wav", "m4a", "opus", "aac", "ogg", "amr", "flac" -> "f_audio"
        else -> "f_other"
    }

    /**
     * The category of a WhatsApp photo or document that has no AI kind. Empty = the AI can still read it.
     * WhatsApp hides its Sent and Private folders from the gallery, so the AI never gets those photos.
     */
    fun untagged(kind: String, path: String, isDoc: Boolean): String = when (kind) {
        "image" -> if ("/Sent/" in path) SENT_PHOTO else if ("/Private/" in path) HIDDEN_PHOTO else ""
        "document" -> if (isDoc) "" else sentAs(path.substringAfterLast('/').substringAfterLast('.', ""))
        else -> ""
    }

    /** What the phone keeps besides photos, videos, audio and documents. */
    fun other(path: String): String {
        val low = path.lowercase(Locale.ROOT)
        return when {
            low.substringAfterLast('.') in setOf("apk", "xapk", "apks", "apkm") -> INSTALLERS
            "/.thumbnails/" in low || low.substringAfterLast('/').startsWith(".thumbdata") -> THUMBS
            else -> OTHER
        }
    }

    const val INSTALLERS = "apk"
    const val THUMBS = "thumbs"
    const val OTHER = "otherfiles"

    // ---------------------------------------------- inside one WhatsApp chat

    const val BY_TYPE = "t"
    const val BY_KIND = "k"
    const val BY_SENDER = "s"
    const val ALL = "all"
    const val UNKNOWN = "?"
    const val ME = "me"

    /**
     * How the files at [path] are split next; null = they are listed. A chat is split by file type (a group
     * by sender first, if chosen), and its photos and documents again by what the AI says they are.
     */
    fun chatSplit(path: List<String>, bySender: Boolean): String? = when {
        path.isEmpty() -> if (bySender) BY_SENDER else BY_TYPE
        path.last().startsWith("$BY_SENDER:") -> BY_TYPE
        path.last() == "$BY_TYPE:image" || path.last() == "$BY_TYPE:document" -> BY_KIND
        else -> null
    }

    fun chatValue(split: String, kind: String, tag: String?, sender: String?, mine: Boolean): String = when (split) {
        BY_TYPE -> kind
        BY_KIND -> tag?.takeIf { it.isNotEmpty() } ?: UNKNOWN
        else -> if (mine) ME else sender?.takeIf { it.isNotBlank() } ?: UNKNOWN
    }

    /** Whether a file belongs to every category on the [path] that is open. */
    fun inPath(path: List<String>, kind: String, tag: String?, sender: String?, mine: Boolean): Boolean =
        path.all { it == ALL || it.substringAfter(':') == chatValue(it.substringBefore(':'), kind, tag, sender, mine) }

    /** App categories in the order they are listed when the sizes are equal. */
    const val PHONE_APPS = "Phone's own apps"
    const val REST = "Other apps"

    // Android has no category for these two, and they are the ones people look for.
    private val MONEY = listOf("paytm", "one97", "phonepe", "balancehero", "dreamplug", "imoney", "loan", "bank", "axis.mobile", ".upi.", "upiapp", "wallet", "bhim", "mobikwik", "zerodha", "groww", "nbu.paisa")
    private val SHOPS = listOf("flipkart", "mshop", "myntra", "meesho", "ajio", "snapdeal", "shopping", "blinkit", "zepto", "swiggy", "zomato", "bigbasket", "jiomart")
    private val CHAT = listOf("whatsapp", "telegram", "truecaller", "instagram", "facebook", "snapchat", "linkedin", "tinder", "messenger", "twitter", "discord", "signal", "sharechat")
    private val WEB = listOf("chrome", "browser", "firefox", "opera", "quicksearch")
    private fun List<String>.fits(pkg: String) = any { it in pkg }

    /**
     * [category] is Android's own (ApplicationInfo.category, -1 = the app does not say).
     * [system]: came with the phone.
     */
    fun app(pkg: String, category: Int, game: Boolean, system: Boolean): String {
        val p = pkg.lowercase(Locale.ROOT)
        return when {
            game || category == 0 -> "Games"
            CHAT.fits(p) -> "Chat and social"
            MONEY.fits(p) -> "Money"
            SHOPS.fits(p) -> "Shopping"
            WEB.fits(p) -> "Browsers"
            category == 1 -> "Music and audio"
            category == 2 -> "Video"
            category == 3 -> "Photos and camera"
            category == 4 -> "Chat and social"
            category == 5 -> "News"
            category == 6 -> "Maps and travel"
            category == 7 -> "Work and tools"
            system -> PHONE_APPS
            else -> REST
        }
    }
}
