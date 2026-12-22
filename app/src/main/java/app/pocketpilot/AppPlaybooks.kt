package app.pocketpilot

object AppPlaybooks {
    data class StandaloneNavIntent(val section: String, val goBackFirst: Boolean)
    data class LocalChatIntent(
        val appName: String?,
        val contactName: String,
        val messageText: String?,
        val wantsSend: Boolean,
    )

    private data class PlaybookEntry(
        val name: String,
        val hint: String,
        val aliases: List<Set<String>> = emptyList(),
    )

    private val books = mapOf(
        "com.instagram.android" to PlaybookEntry(
            "Instagram", "Nav: bottom tabs Home, Search, Create, Reels(clips_tab), Profile; top right Messages/DM.",
            listOf(
                setOf("reels", "reel", "reel section", "reels section", "clips", "clips_tab", "reels_tab", "reels_tray"),
                setOf("explore", "search", "search_tab", "menuitem_search"),
                setOf("home", "feed", "feed_tab"),
                setOf("messages", "dm", "dms", "direct", "inbox", "message", "chat", "chats",
                    "direct_inbox", "action_bar_inbox_button"),
                setOf("profile", "profile_tab"),
                setOf("create", "post", "new post", "creation_tab"),
            ),
        ),
        "com.whatsapp" to PlaybookEntry(
            "WhatsApp", "Nav: bottom tabs Chats/Updates/Communities/Calls; top Search; in chat bottom entry + Send.",
            listOf(
                setOf("chats", "chat"), setOf("updates", "status"), setOf("communities"), setOf("calls"),
                setOf("search", "search_icon", "menuitem_search"),
                setOf("message", "type a message", "entry"), setOf("send", "send_button"),
            ),
        ),
        "com.google.android.youtube" to PlaybookEntry(
            "YouTube", "Nav: bottom Home/Shorts/Create/Subs/You; top Search.",
            listOf(
                setOf("home"), setOf("shorts", "reel_tab", "shorts_tab"), setOf("subscriptions", "subs"),
                setOf("library", "you", "account"), setOf("search", "menu_item_search"),
            ),
        ),
        "com.android.settings" to PlaybookEntry(
            "Settings", "Use top Search to jump directly to settings.",
            listOf(
                setOf("search"), setOf("wifi", "wi-fi", "connections", "network", "internet"),
                setOf("bluetooth"), setOf("display", "dark mode", "theme"), setOf("battery"), setOf("sound"), setOf("apps"),
            ),
        ),
        "com.sec.android.app.clockpackage" to PlaybookEntry(
            "Clock", "Bottom tabs: Alarm, World Clock, Stopwatch, Timer.",
            listOf(
                setOf("alarm", "alarms"),
                setOf("world clock", "clock", "worldclock"),
                setOf("stopwatch", "stop watch"),
                setOf("timer", "timers"),
            ),
        ),
        "com.google.android.deskclock" to PlaybookEntry(
            "Clock", "Bottom tabs: Alarm, Clock, Timer, Stopwatch.",
            listOf(
                setOf("alarm", "alarms"),
                setOf("clock", "world clock"),
                setOf("stopwatch", "stop watch"),
                setOf("timer", "timers"),
            ),
        ),
        "com.sec.android.app.popupcalculator" to PlaybookEntry(
            "Calculator", "Use keypad buttons for digits and operators; inspect top formula/result display.",
        ),
        "com.android.chrome" to PlaybookEntry("Chrome", "Top address bar for URL/search; menu top right."),
        "com.google.android.apps.maps" to PlaybookEntry("Maps", "Top search bar; bottom Explore/You/Contribute."),
        "com.spotify.music" to PlaybookEntry("Spotify", "Bottom Home/Search/Your Library."),
        "com.google.android.gm" to PlaybookEntry("Gmail", "Top Search in mail; bottom Compose button."),
    )
    private val packages = books.entries.associate { it.value.name.lowercase() to it.key } + mapOf(
        "google maps" to "com.google.android.apps.maps",
        "google chrome" to "com.android.chrome",
        "clock" to "com.sec.android.app.clockpackage",
        "calculator" to "com.sec.android.app.popupcalculator",
    )
    private val navigation = Regex(
        """^(?:open|go to|launch) (${packages.keys.joinToString("|")}) (?:and (?:open|go to|navigate to|switch to|tap|click) )?(.+)$"""
    )
    private val complex = Regex("""\b(?:type|write|message|enter|then|send|calculate|compute) |scroll|chat""")
    private val noise = Regex("""(?: (?:section|tab|page|screen|please))+$""")
    private val whitespace = Regex("""\s+""")
    private val standalone = Regex("""^(?:(go back to|back to|return to)|open|go to|navigate to|switch to) (.+)$""")
    private val generalSections = setOf(
        "reels", "reel", "messages", "message", "dm", "dms", "chats", "chat", "home", "feed", "search",
        "explore", "profile", "shorts", "subscriptions", "library", "updates", "status", "calls",
        "communities", "notifications", "settings", "create", "post", "stopwatch", "alarm", "timer",
    )
    private val chatApps = mapOf(
        "whatsapp" to "WhatsApp", "instagram" to "Instagram", "telegram" to "Telegram", "messages" to "Messages",
    )
    private val chatPrefix = Regex("""(?i)^open\s+(whatsapp|instagram|telegram|messages)(?:\s*,\s*|\s+(?:and\s+)?)""")
    private val openChat = Regex(
        """(?i)^open\s+([^,]+?)\s+chat(?:[.!?]|(?:\s*,\s*|\s+)(?:and\s+)?(say|send)\s+(.+))?$"""
    )
    private val directMessage = Regex("""(?i)^message\s+([^\s,]+)[,\s]+(.+)$""")

    fun forPackage(packageName: String): String? = books[packageName]?.name

    fun parseStandaloneNav(goal: String, screen: ScreenSnapshot? = null): StandaloneNavIntent? {
        val clean = goal.trim().lowercase().replace(whitespace, " ").trimEnd { it in ".,!?;: " }
        val (back, raw) = standalone.matchEntire(clean)?.destructured ?: return null
        val section = raw.replace(noise, "").trimEnd { it in ".,!?;: " }
        // Prevent "open settings" from hijacking the Android Settings app launch when no in-app Settings control is visible
        if (section == "settings" && clean.startsWith("open ") &&
            (screen == null || resolveLocalNavigationTarget("settings", screen) == null)
        ) {
            return null
        }
        val current = books[screen?.packageName]
        fun PlaybookEntry.recognizesSection() = aliases.any { section in it }
        if (section !in generalSections && current?.recognizesSection() != true &&
            books.values.none { it.recognizesSection() }
        ) return null
        return StandaloneNavIntent(section, back.isNotEmpty())
    }

    fun parseLocalChatIntent(goal: String): LocalChatIntent? {
        val clean = goal.trim()
        val prefix = chatPrefix.find(clean)
        val app = prefix?.let { chatApps[it.groupValues[1].lowercase()] }
        val command = clean.drop(prefix?.value?.length ?: 0)
        directMessage.matchEntire(command)?.let {
            val (name, text) = it.destructured
            return LocalChatIntent(app, name, text.trim(), false)
        }
        val (name, verb, text) = openChat.matchEntire(command)?.destructured ?: return null
        if (name.isBlank()) return null
        return LocalChatIntent(app, name.trim(), text.trim().ifEmpty { null }, verb.equals("send", true))
    }

    fun playbookHintFor(packageName: String): String = books[packageName]?.hint.orEmpty()

    fun appPackageHint(appName: String): String = when (val name = appName.trim().lowercase()) {
        "telegram" -> "org.telegram.messenger"
        "messages" -> "com.google.android.apps.messaging"
        else -> packages[name].orEmpty()
    }

    fun parseCompoundAppNav(goal: String): Pair<String, String>? {
        val clean = goal.trim().trimEnd('.', '!', '?').lowercase().replace(whitespace, " ")
        if (complex.containsMatchIn(clean)) return null
        val (name, target) = navigation.matchEntire(clean.replace(noise, ""))?.destructured ?: return null
        if (" and " in " $target " || target.isBlank()) return null
        return books.getValue(appPackageHint(name)).name to target
    }

    private fun UiNodeSnapshot.isInput() = editable || className.endsWith("EditText", true)

    private fun UiNodeSnapshot.controls() =
        "$text $contentDesc " + resourceId.substringAfterLast('/').replace('_', ' ')

    private val messageField = Regex("""(?i)message|entry|type|chat|reply|send""")
    private val sendButton = Regex("""(?i)\bsend\b""")

    fun resolveMessageInputNode(screen: ScreenSnapshot) = screen.nodes.firstOrNull {
        it.bounds.isValid() && it.isInput() && !it.controls().contains("search", true) &&
            messageField.containsMatchIn(it.controls())
    }

    fun resolveSendButtonNode(screen: ScreenSnapshot) = screen.nodes.firstOrNull {
        it.bounds.isValid() && it.clickable && !it.isInput() && sendButton.containsMatchIn(it.controls())
    }

    fun resolveSearchInputNode(screen: ScreenSnapshot) = screen.nodes.firstOrNull {
        it.bounds.isValid() && it.isInput() && it.controls().contains("search", true)
    }

    fun resolveSearchButtonNode(screen: ScreenSnapshot) = screen.nodes.firstOrNull {
        it.bounds.isValid() && it.clickable && !it.isInput() && it.controls().contains("search", true)
    }

    fun resolveContactNode(contactName: String, screen: ScreenSnapshot): UiNodeSnapshot? {
        val name = contactName.trim().lowercase()
        if (name.isEmpty()) return null
        val word = Regex("""\b${Regex.escape(name)}\b""")
        val matches = screen.nodes.mapNotNull { node ->
            if (!node.bounds.isValid() || node.isInput()) return@mapNotNull null
            val score = listOf(node.text, node.contentDesc).maxOf {
                val label = it.trim().lowercase()
                when {
                    label == name -> 4
                    label.substringBefore(',').trim() == name -> 3
                    label.startsWith(name) -> 2
                    word.containsMatchIn(label) -> 1
                    else -> 0
                }
            }
            // A TextView can be tapped through its clickable ancestor in performClick.
            if (score == 0) null else node to (score * 2 + if (node.clickable) 1 else 0)
        }
        val best = matches.maxOfOrNull { it.second } ?: return null
        return matches.singleOrNull { it.second == best }?.first
    }

    fun resolveLocalNavigationTarget(targetQuery: String, screen: ScreenSnapshot): UiNodeSnapshot? {
        val query = targetQuery.trim().lowercase()
        if (query.isEmpty()) return null
        val book = books[screen.packageName] ?: books[appPackageHint(screen.appLabel)]
        val aliases = book?.aliases?.firstOrNull { query in it } ?: setOf(query)
        val matches = screen.nodes.mapNotNull { node ->
            if (!node.bounds.isValid()) return@mapNotNull null
            val labels = listOf(node.text, node.contentDesc, node.resourceId.substringAfterLast('/'))
                .map { it.trim().lowercase() }
            val exact = labels.any { it in aliases }
            // Accessibility descriptions often include a tab position after the name.
            if (!exact && labels.none { it.substringBefore(',').trim() in aliases }) return@mapNotNull null
            var score = if (node.clickable) 100 else 0
            if (node.region == "B" || node.region == "T") score += 60
            if (exact) score += 20
            if (query in labels) score += 5
            node to score
        }
        val best = matches.maxOfOrNull { it.second } ?: return null
        return matches.singleOrNull { it.second == best }?.first
    }
}
