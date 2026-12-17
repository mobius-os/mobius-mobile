package you.mobius.app.widgets

/**
 * The colors every widget renderer draws for each [ColorToken], in light and dark mode, as ARGB:
 * the runtime's PALETTE (files/widgets/runtime.js), so a widget looks the same in the chat preview
 * and on the phone. WidgetLookParityTest checks they still match the runtime's.
 */
internal object WidgetPalette {
    val light: Map<ColorToken, Long> = mapOf(
        ColorToken.Text to 0xFF1B1B1F,
        ColorToken.Muted to 0xFF5E6168,
        ColorToken.Accent to 0xFF3B5BDB,
        ColorToken.OnAccent to 0xFFFFFFFF,
        ColorToken.Surface to 0xFFF7F7FA,
        ColorToken.SurfaceVariant to 0xFFE3E5EC,
        ColorToken.Outline to 0xFFC4C7CF,
        ColorToken.Danger to 0xFFC62828,
        ColorToken.Success to 0xFF2E7D32,
        ColorToken.Warning to 0xFFB26A00,
        ColorToken.Transparent to 0x00000000L,
    )

    val dark: Map<ColorToken, Long> = mapOf(
        ColorToken.Text to 0xFFE6E6EA,
        ColorToken.Muted to 0xFFA0A4AB,
        ColorToken.Accent to 0xFF8EA6FF,
        ColorToken.OnAccent to 0xFF0B1640,
        ColorToken.Surface to 0xFF1E1F23,
        ColorToken.SurfaceVariant to 0xFF2F3137,
        ColorToken.Outline to 0xFF4A4D55,
        ColorToken.Danger to 0xFFFF8A80,
        ColorToken.Success to 0xFF81C784,
        ColorToken.Warning to 0xFFFFB74D,
        ColorToken.Transparent to 0x00000000L,
    )

    /**
     * [token]'s color in light ([dark] false) or dark mode. A widget's `theme.accent` ([accent], as
     * ARGB) replaces the accent in both, as in the chat preview.
     */
    fun argb(token: ColorToken, dark: Boolean, accent: Long? = null): Long {
        if (token == ColorToken.Accent && accent != null) return accent
        return (if (dark) this.dark else light).getValue(token)
    }
}

/** A `#RRGGBB` color (a spec's `theme.accent`) as opaque ARGB, or null if it isn't one. */
internal fun parseHexColor(hex: String?): Long? {
    if (hex == null || hex.length != 7 || hex[0] != '#') return null
    val rgb = hex.substring(1).toLongOrNull(16) ?: return null
    return 0xFF000000 or rgb
}

/** The size classes a widget has layouts for; the runtime's SIZE_ORDER. */
internal enum class WidgetSize(val key: String) {
    Small("small"),
    Medium("medium"),
    Large("large"),
    ;

    companion object {
        fun fromKey(key: String?): WidgetSize? = entries.firstOrNull { it.key == key }

        /**
         * The class of a widget [widthDp] by [heightDp] on the home screen: large from about 4×4
         * cells, medium from about 4×2, else small.
         */
        fun of(widthDp: Float, heightDp: Float): WidgetSize = when {
            widthDp >= WIDE_DP && heightDp >= WIDE_DP -> Large
            widthDp >= WIDE_DP -> Medium
            else -> Small
        }

        private const val WIDE_DP = 250f
    }
}

/** The runtime's LIMITS that the host enforces around each call. */
internal object WidgetLimits {
    /** Memory for one runtime call (LIMITS.callMemoryBytes). */
    const val CALL_MEMORY_BYTES = 16L * 1024 * 1024

    /** Time a host allows one runtime call (LIMITS.callMillis). */
    const val CALL_MILLIS = 1_000L

    /** The largest spec the runtime takes (LIMITS.specBytes). */
    const val SPEC_BYTES = 65536
}
