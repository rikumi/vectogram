package com.vectogram.feature.chat

/**
 * Default quick-reaction emojis shown in the long-press message overlay.
 */
val DefaultQuickReactionEmojis: List<String> = listOf(
    "😁",
    "🤣",
    "😅",
    "😇",
    "🤬",
    "🥰",
    "👍",
)

/**
 * Telegram-supported reaction emojis ("建议使用" / Suggested), ordered with the default set first
 * followed by the complete standard Telegram reaction emoji catalog.
 */
val TelegramSupportedReactionEmojis: List<String> = listOf(
    // User default quick reactions first
    "😁", "🤣", "😅", "😇", "🤬", "🥰", "👍",
    // Full official Telegram reaction set (deduplicated)
    "❤️", "🔥", "👎", "👏", "🤔", "🤯", "😱", "😢",
    "🎉", "🤩", "🤮", "💩", "🙏", "👌", "🕊️", "🤡",
    "🥱", "🥴", "😍", "🐳", "❤️‍🔥", "🌚", "🌭", "💯",
    "⚡", "🍌", "🏆", "💔", "🤨", "😐", "🍓", "🍾",
    "💋", "🖕", "😈", "😴", "😭", "🤓", "👻", "👨‍💻",
    "👀", "🎃", "🙈", "😨", "🤝", "✍️", "🤗", "🫡",
    "🎅", "🎄", "☃️", "💅", "🤪", "🗿", "🆒", "💘",
    "🙉", "🦄", "😘", "💊", "🙊", "😎", "👾", "🤷‍♂️",
    "🤷", "🤷‍♀️", "😡",
).distinct()

private val TelegramSupportedReactionSet: Set<String> = TelegramSupportedReactionEmojis.toSet()

/**
 * Comprehensive catalog of other emojis ("所有表情" / All Emojis), excluding items already present
 * in [TelegramSupportedReactionEmojis].
 */
val AllOtherReactionEmojis: List<String> = listOf(
    // Smileys & Emotion
    "😀", "😃", "😄", "😆", "😂", "😊", "🙂", "🙃",
    "😉", "😌", "😗", "😙", "😚", "😋", "😛", "😝",
    "😜", "🧐", "🥳", "😏", "😒", "😞", "😔", "😟",
    "😕", "🙁", "☹️", "😣", "😖", "😫", "😩", "🥺",
    "😤", "😠", "😳", "🥵", "🥶", "😰", "😥", "😓",
    "🫣", "🤭", "🫢", "🤫", "🤥", "😶", "🫥", "😑",
    "😬", "🫠", "🙄", "😯", "😦", "😧", "😮", "😲",
    "🤤", "😪", "😵", "😵‍💫", "🤐", "🤢", "🤧", "😷",
    "🤒", "🤕", "🤑", "🤠", "🥸", "👿", "👹", "👺",
    "💀", "☠️", "👽", "🤖", "😺", "😸", "😹", "😻",
    "😼", "😽", "🙀", "😿", "😾", "🥹", "😮‍💨", "😶‍🌫️",
    // Gestures & Body
    "🤌", "🤏", "✌️", "🤞", "🫰", "🤟", "🤘", "🤙",
    "👈", "👉", "👆", "👇", "☝️", "👋", "🤚", "🖐️",
    "✋", "🖖", "🫱", "🫲", "🫳", "🫴", "🙌", "🫶",
    "👐", "🤲", "💪", "🦾", "🦵", "🦶", "👂", "👃",
    "🧠", "🫀", "🫁", "🦷", "🦴", "👁️", "👅", "👄",
    "🫦", "🤦", "🤦‍♂️", "🤦‍♀️", "🙇", "🙇‍♂️", "🙇‍♀️", "🙋",
    // Hearts & Symbols
    "🧡", "💛", "💚", "💙", "🩵", "💜", "🤎", "🖤",
    "🩶", "🤍", "❤️‍🩹", "💕", "💞", "💓", "💗", "💖",
    "💝", "💟", "💌", "💢", "💥", "💫", "💦", "💨",
    "🕳️", "💬", "💭", "🗯️", "💤", "✨", "⭐", "🌟",
    "☑️", "✅", "❌", "⭕", "❗", "❓", "‼️", "⁉️",
    "🔴", "🟠", "🟡", "🟢", "🔵", "🟣", "⚫", "⚪",
    "➕", "➖", "♾️", "♻️", "🔱", "📛", "🔰", "🆗",
    "🆙", "🆕", "🆓", "🔞", "⚠️", "🚫", "🔇", "🔔",
    // Animals & Nature
    "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼",
    "🐻‍❄️", "🐨", "🐯", "🦁", "🐮", "🐷", "🐽", "🐸",
    "🐵", "🐔", "🐧", "🐦", "🐤", "🐣", "🦆", "🦅",
    "🦉", "🦇", "🐺", "🐗", "🐴", "🐝", "🪱", "🐛",
    "🦋", "🐌", "🐞", "🐜", "🐢", "🐍", "🦎", "🦖",
    "🦕", "🐙", "🦑", "🦐", "🦞", "🦀", "🐡", "🐠",
    "🐟", "🐬", "🦈", "🐊", "🐅", "🐆", "🦓", "🦍",
    "🐘", "🦛", "🦏", "🐪", "🦒", "🦘", "🐕", "🐈",
    "🐈‍⬛", "🦚", "🦜", "🦢", "🦩", "🐉", "🐲", "🌵",
    "🌲", "🌳", "🌴", "🌱", "🌿", "☘️", "🍀", "🍁",
    "🍂", "🍃", "🍄", "💐", "🌷", "🌹", "🥀", "🌺",
    "🌸", "🌼", "🌻", "🌞", "🌝", "🌛", "🌜", "🌕",
    "🌙", "🌍", "🌎", "🌏", "🪐", "☄️", "☀️", "🌤️",
    "⛅", "☁️", "🌧️", "⛈️", "🌩️", "❄️", "☃️", "🌈",
    "🌊", "💧",
    // Food & Drink
    "🍏", "🍎", "🍐", "🍊", "🍋", "🍉", "🍇", "🫐",
    "🍈", "🍒", "🍑", "🥭", "🍍", "🥥", "🥝", "🍅",
    "🥑", "🥦", "🥬", "🥒", "🌶️", "🌽", "🥕", "🧄",
    "🧅", "🥔", "🍠", "🥐", "🥯", "🍞", "🥖", "🥨",
    "🧀", "🥚", "🍳", "🥞", "🧇", "🥓", "🥩", "🍗",
    "🍖", "🍔", "🍟", "🍕", "🥪", "🌮", "🌯", "🥗",
    "🍝", "🍜", "🍲", "🍛", "🍣", "🍱", "🥟", "🍤",
    "🍙", "🍚", "🍘", "🍥", "🥮", "🍢", "🍡", "🍧",
    "🍨", "🍦", "🥧", "🧁", "🍰", "🎂", "🍮", "🍭",
    "🍬", "🍫", "🍿", "🍩", "🍪", "🌰", "🥜", "🍯",
    "🥛", "☕", "🫖", "🍵", "🧋", "🧃", "🥤", "🍺",
    "🍻", "🥂", "🍷", "🥃", "🍸", "🍹", "🧉", "🧊",
    // Activities, Objects & Travel
    "⚽", "🏀", "🏈", "⚾", "🥎", "🎾", "🏐", "🏉",
    "🥏", "🎱", "🏓", "🏸", "🏒", "🥊", "🥋", "⛳",
    "⛸️", "🎣", "🎽", "🎿", "🛷", "🎯", "🪀", "🪁",
    "🎮", "🕹️", "🎰", "🎲", "🧩", "♟️", "🎭", "🎨",
    "🧵", "🧶", "🎼", "🎤", "🎧", "🎷", "🎸", "🎹",
    "🎺", "🎻", "🥁", "🎬", "🎫", "🎗️", "🥇", "🥈",
    "🥉", "🏅", "🎖️", "🎊", "🎈", "🎁", "🎀", "🪅",
    "🪩", "🧨", "🎇", "🎆", "🔮", "🪄", "🧸", "👑",
    "💎", "💍", "🕶️", "👓", "🧳", "🎒", "☂️", "🌂",
    "📱", "💻", "⌨️", "🖥️", "🖨️", "🖱️", "💾", "💿",
    "📷", "📸", "📹", "🎥", "📞", "☎️", "📺", "📻",
    "⏰", "⌛", "⏳", "🔋", "🔌", "💡", "🔦", "🕯️",
    "💸", "💵", "💰", "💳", "🪙", "⚖️", "🔧", "🔨",
    "🛠️", "⚙️", "🧲", "🔫", "💣", "🪓", "🗡️", "⚔️",
    "🛡️", "🧪", "🧬", "🔬", "🔭", "📡", "💉", "🩹",
    "🩺", "🚪", "🛋️", "🛏️", "🛁", "🧹", "🧺", "🧻",
    "🧼", "🔑", "🗝️", "🔒", "🔓", "📌", "📍", "📎",
    "✂️", "📝", "📖", "📚", "📰", "🔖", "🏷️", "✉️",
    "📦", "📫", "🗓️", "📊", "📈", "📉", "🗑️", "🚀",
    "✈️", "🛸", "🚁", "🛶", "⛵", "🚤", "🚢", "🚗",
    "🚕", "🚙", "🚌", "🏎️", "🚓", "🚑", "🚒", "🚐",
    "🚚", "🚜", "🏍️", "🛵", "🚲", "🛴", "🚂", "🚆",
    "🚇", "🚊", "🏠", "🏡", "🏢", "🏥", "🏦", "🏨",
    "🏰", "🏯", "🗼", "🗽", "⛪", "🕌", "⛩️", "⛲",
    "⛺", "🌁", "🌃", "🏙️", "🌄", "🌅", "🌆", "🌇",
    "🌉", "🎡", "🎢", "🎠",
).distinct().filterNot { it in TelegramSupportedReactionSet }

/**
 * Builds the long-press quick reaction list:
 * recently used reaction emojis (sorted by usage count descending) are prepended to the leftmost
 * side, followed by any remaining emojis from [DefaultQuickReactionEmojis] without duplicates.
 */
fun buildQuickReactionEmojis(
    reactionEmojiCounts: Map<String, Int>,
): List<String> {
    val defaultIndex = DefaultQuickReactionEmojis.withIndex().associate { (i, e) -> e to i }
    val telegramIndex = TelegramSupportedReactionEmojis.withIndex().associate { (i, e) -> e to i }

    val frequent = reactionEmojiCounts.entries
        .filter { (emoji, count) -> emoji.isNotBlank() && count > 0 }
        .sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { defaultIndex[it.key] ?: Int.MAX_VALUE }
                .thenBy { telegramIndex[it.key] ?: Int.MAX_VALUE }
                .thenBy { it.key },
        )
        .map { it.key }

    val result = LinkedHashSet<String>(frequent.size + DefaultQuickReactionEmojis.size)
    result.addAll(frequent)
    result.addAll(DefaultQuickReactionEmojis)
    return result.toList()
}

/**
 * Builds the "建议使用" (Suggested) section for the expanded reaction picker:
 * Telegram-supported emojis that the user frequently uses appear first (by usage count desc),
 * followed by all remaining [TelegramSupportedReactionEmojis].
 */
fun buildRecommendedReactionEmojis(
    reactionEmojiCounts: Map<String, Int>,
): List<String> {
    val telegramIndex = TelegramSupportedReactionEmojis.withIndex().associate { (i, e) -> e to i }
    val frequentTelegram = reactionEmojiCounts.entries
        .filter { (emoji, count) -> emoji in TelegramSupportedReactionSet && count > 0 }
        .sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { telegramIndex[it.key] ?: Int.MAX_VALUE },
        )
        .map { it.key }

    val result = LinkedHashSet<String>(TelegramSupportedReactionEmojis.size)
    result.addAll(frequentTelegram)
    result.addAll(TelegramSupportedReactionEmojis)
    return result.toList()
}
