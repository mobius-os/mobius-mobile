package you.mobius.app

/** The name of the message channel between the page script and the app. */
internal const val BRIDGE_NAME = "mobiusNative"

/** The `registerPush` message the page script sends. */
internal const val REGISTER_PUSH = "registerPush"

/** The `startLocation` message; its data has the page's `background`, `interval` and `distance`. */
internal const val START_LOCATION = "startLocation"

/** The `stopLocation` message. */
internal const val STOP_LOCATION = "stopLocation"

/** The `signOut` message: the page signed out, so the app signs out too and shows its start screen. */
internal const val SIGN_OUT = "signOut"

/** Home-screen widget messages (spike, Android only): see `MobiusNative.widgets` in [bridgeScript]. */
internal const val SAVE_WIDGET = "saveWidget"
internal const val LIST_WIDGETS = "listWidgets"
internal const val REMOVE_WIDGET = "removeWidget"
internal const val PIN_WIDGET = "pinWidget"
internal val WIDGET_MESSAGES = setOf(SAVE_WIDGET, LIST_WIDGETS, REMOVE_WIDGET, PIN_WIDGET)

/** The page function [locationDeliveryScript] calls; it's only there while the page listens. */
private const val DELIVER_LOCATION = "__mobiusDeliverLocation"

/**
 * Defines `window.MobiusNative` in pages from [origin] only, at document start:
 *
 * ```js
 * await MobiusNative.registerPush()  // { token, platform: "android" | "ios" }, or null
 * addEventListener("mobius:push-token", e => e.detail)  // { token, platform } when the token changes
 *
 * // Resolves with "started", "denied", "disabled" (location is off; iOS says "denied" then) or
 * // "unavailable" (Android: a background start while the app isn't on screen). Calling it
 * // again changes the options. With background: true, tracking goes on while the app is in the
 * // background, with a notification on Android and the location indicator on iOS. interval (ms,
 * // default 10000) and distance (m, default 0) are the least time and distance between positions.
 * await MobiusNative.startLocation({ background, interval, distance })
 * await MobiusNative.stopLocation()  // "stopped"
 * // Positions arrive in batches, oldest first: { latitude, longitude, accuracy, altitude, speed,
 * // heading, timestamp }, with null for what the device doesn't know. Positions taken while the
 * // page can't run (the app is in the background on iOS, or the page is reloading or closed) come
 * // once the page is back and has called startLocation again, which a reloaded page must do.
 * addEventListener("mobius:location", e => e.detail.positions)
 *
 * // Call when the user signs out: the app signs out too and closes the workspace for its start screen.
 * await MobiusNative.signOut()
 *
 * // Shared folders. pickFolder shows the system folder picker and resolves with { id, name, mode },
 * // or null if cancelled; the app can open the folder again by its id, also after a restart, until
 * // forgetFolder. mode is "edit" only if asked for and the folder's provider allows changes; else
 * // "read", and the app refuses changes. path is "" for the folder itself, or "a/b.txt" inside it.
 * // Each resolves with an { error: { code, message } } instead when it fails; code is
 * // "not_found", "wrong_kind", "needs_permission" (pick the folder again) or "device_error", and
 * // for changes also "exists", "read_only", "no_space", "too_large", "changed_during_move" (a move
 * // by copying: the copy is made, the original kept), "changed_during_write" (the file to replace
 * // isn't the expected version: nothing written) or "original_kept" (both are there).
 * await MobiusNative.pickFolder({ mode: "read" | "edit" })  // mode defaults to "read"
 * await MobiusNative.listFolder(id, path)  // { entries: [{ name, kind: "file" | "folder", size, modified, type }] }
 * await MobiusNative.folderEntry(id, path)  // { name, kind, size, modified, type }; files only have the last three
 * // { size, data }: data is base64, of at most length bytes (default and most: 4 MB); fewer at the end.
 * await MobiusNative.readFolderFile(id, path, offset, length)
 * await MobiusNative.forgetFolder(id)  // null
 * // Changes, in a folder picked with mode "edit". data is base64, of at most 4 MB; an existing file
 * // is replaced only with overwrite: true, and with expected: { size, modified } (as folderEntry
 * // gave them) only if it still has them. The folder a file or folder goes in must be there.
 * await MobiusNative.writeFolderFile(id, path, data, { overwrite, expected })  // { size, created }
 * await MobiusNative.makeFolder(id, path)  // { created }: false if it was there already
 * // Files only; nothing may be at `to` yet.
 * await MobiusNative.copyFolderFile(id, path, to)  // null
 * await MobiusNative.moveFolderFile(id, path, to)  // null
 *
 * // Home-screen widgets made at runtime ([widgets] only; spike, Android), in the WIDGET_FORMAT
 * // format (WidgetSpec). save checks the spec, runs
 * // its script once and keeps it: { id }, or { error: { code, message } } with code "invalid_spec",
 * // "script_failed" or "unsupported". Saving an id again changes the widget everywhere it's shown.
 * // For a spec with data, dataKey is the key the app fetches its live data with, from this page's
 * // origin only (GET /api/widget-data/<id>, X-Widget-Key); saving again without one keeps the key.
 * // Any placed copy of the Möbius widget can show any saved widget; pin asks the launcher to add one:
 * // "requested", or "unsupported" (the user adds the Möbius widget and picks it). size ("small",
 * // "medium" or "large", optional) must be one the widget has, else { error: { code: "invalid_size" } };
 * // Android lets the launcher pick the new copy's size, and the copy shows the layout that fits it.
 * await MobiusNative.widgets.save(spec, { dataKey })
 * await MobiusNative.widgets.list()    // [{ id, title, sizes }]
 * await MobiusNative.widgets.remove(id) // true if it was there
 * await MobiusNative.widgets.pin(id, size)
 * ```
 *
 * The user stopping location in the app (by leaving the workspace) ends tracking too.
 *
 * [post] is a JS expression for a function that sends a message type, with optional data, to the
 * app and returns a promise of the reply.
 */
internal fun bridgeScript(origin: String, post: String, widgets: Boolean = false): String =
    """
    (() => {
      if (location.origin !== ${jsString(origin)} || window.MobiusNative) return;
      const post = $post;
      const number = (value) => (typeof value === "number" && isFinite(value) ? value : null);
      let listening = false;
      Object.defineProperty(window, "$DELIVER_LOCATION", {
        value: (positions) => {
          if (!listening) return false;
          window.dispatchEvent(new CustomEvent("mobius:location", { detail: { positions } }));
          return true;
        },
      });
      window.MobiusNative = Object.freeze({
        registerPush: () => post(${jsString(REGISTER_PUSH)}),
        startLocation: (options = {}) => {
          listening = true;
          return post(${jsString(START_LOCATION)}, {
            background: options.background === true,
            interval: number(options.interval),
            distance: number(options.distance),
          });
        },
        stopLocation: () => post(${jsString(STOP_LOCATION)}),
        signOut: () => post(${jsString(SIGN_OUT)}),
        pickFolder: (options = {}) => post(${jsString(PICK_FOLDER)}, {
          mode: options?.mode === ${jsString(EDIT_MODE)} ? ${jsString(EDIT_MODE)} : "read",
        }),
        listFolder: (id, path = "") => post(${jsString(LIST_FOLDER)}, { id: String(id), path: String(path) }),
        folderEntry: (id, path = "") => post(${jsString(FOLDER_ENTRY)}, { id: String(id), path: String(path) }),
        readFolderFile: (id, path, offset = 0, length) => post(${jsString(READ_FOLDER_FILE)}, {
          id: String(id), path: String(path), offset: number(offset), length: number(length),
        }),
        forgetFolder: (id) => post(${jsString(FORGET_FOLDER)}, { id: String(id) }),
        writeFolderFile: (id, path, data, options = {}) => post(${jsString(WRITE_FOLDER_FILE)}, {
          id: String(id), path: String(path), data: String(data), overwrite: options?.overwrite === true,
          ...(options?.expected ? {
            ifUnchanged: true, size: number(options.expected.size), modified: number(options.expected.modified),
          } : {}),
        }),
        makeFolder: (id, path) => post(${jsString(MAKE_FOLDER)}, { id: String(id), path: String(path) }),
        copyFolderFile: (id, path, to) => post(${jsString(COPY_FOLDER_FILE)}, {
          id: String(id), path: String(path), to: String(to),
        }),
        moveFolderFile: (id, path, to) => post(${jsString(MOVE_FOLDER_FILE)}, {
          id: String(id), path: String(path), to: String(to),
        }),
        ${if (widgets) WIDGETS_API else ""}
      });
    })();
    """.trimIndent()

private val WIDGETS_API =
    """
    widgets: Object.freeze({
      save: (spec, options = {}) => post(${jsString(SAVE_WIDGET)}, {
        spec: JSON.stringify(spec),
        ...(typeof options?.dataKey === "string" ? { dataKey: options.dataKey } : {}),
      }),
      list: () => post(${jsString(LIST_WIDGETS)}),
      remove: (id) => post(${jsString(REMOVE_WIDGET)}, { id: String(id) }),
      pin: (id, size) => post(${jsString(
        PIN_WIDGET,
    )}, size == null ? { id: String(id) } : { id: String(id), size: String(size) }),
    }),
    """.trimIndent()

/** The reply to [REGISTER_PUSH], as a JS/JSON expression. */
internal fun pushRegistrationJs(token: String?, platform: String): String =
    if (token == null) "null" else """{"token":${jsString(token)},"platform":${jsString(platform)}}"""

/** Fires `mobius:push-token` in the page. */
internal fun tokenRefreshScript(token: String, platform: String): String =
    "window.dispatchEvent(new CustomEvent(\"mobius:push-token\", { detail: ${pushRegistrationJs(token, platform)} }));"

/** Hands [positions] to the page; the script returns `true` if the page took them. */
internal fun locationDeliveryScript(positions: List<Position>): String =
    "window.$DELIVER_LOCATION?.([${positions.joinToString(",", transform = ::positionJs)}]) === true"

private fun positionJs(position: Position): String = with(position) {
    """{"latitude":${jsNumber(latitude)},"longitude":${jsNumber(longitude)},"accuracy":${jsNumber(accuracy)},""" +
        """"altitude":${jsNumber(altitude)},"speed":${jsNumber(speed)},"heading":${jsNumber(heading)},""" +
        """"timestamp":$timestamp}"""
}

/** [value] as a JS (and JSON) number, or null. */
internal fun jsNumber(value: Double?): String = value?.takeIf { it.isFinite() }?.toString() ?: "null"

/** [value] as a JS (and JSON) string literal. */
internal fun jsString(value: String): String = buildString {
    append('"')
    value.forEach { c ->
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' || c == ' ' || c == ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> append(c)
        }
    }
    append('"')
}
