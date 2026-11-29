package com.example.aicontrol.action

/**
 * 归一化后的动作指令。字段命名与 docs/03 §3.1 一致。
 */
sealed class ActionEnvelope {
    data class TapNode(val nodeId: Int) : ActionEnvelope()
    data class Tap(val x: Int, val y: Int) : ActionEnvelope()
    data class LongPress(val x: Int, val y: Int, val durationMs: Long = 600L) : ActionEnvelope()
    data class LongPressNode(val nodeId: Int, val durationMs: Long = 600L) : ActionEnvelope()
    data class Swipe(
        val points: List<Pair<Int, Int>>,
        val durationMs: Long = 300L
    ) : ActionEnvelope()

    data class SwipeDirection(val dir: String, val nodeId: Int? = null) : ActionEnvelope()
    data class Scroll(val dir: String, val nodeId: Int? = null) : ActionEnvelope()
    data class SetText(val nodeId: Int? = null, val text: String) : ActionEnvelope()
    data class ClearText(val nodeId: Int? = null) : ActionEnvelope()
    data class PressKey(val key: String) : ActionEnvelope()
    data class Global(val action: String) : ActionEnvelope()
    data class LaunchApp(val pkg: String) : ActionEnvelope()
    data class OpenUrl(val url: String) : ActionEnvelope()
    data class Wait(val ms: Long = 500L) : ActionEnvelope()
    object Observe : ActionEnvelope()
    data class AskUser(val question: String) : ActionEnvelope()
    data class Finish(val reason: String) : ActionEnvelope()
    data class Unknown(val raw: String) : ActionEnvelope()
}

/** 解析结果：成功给动作，失败给原因。 */
sealed class ParseResult {
    data class Ok(val envelope: ActionEnvelope) : ParseResult()
    data class Err(val reason: String) : ParseResult()
}

/** 从模型 JSON（Map）解析动作。纯逻辑，无 Android 依赖。 */
object ActionParser {

    fun parse(obj: Map<String, Any?>): ParseResult {
        val typeRaw = (obj["type"] ?: obj["action"] ?: obj["op"] ?: obj["kind"])?.toString()?.trim()
        if (typeRaw.isNullOrEmpty()) return ParseResult.Err("missing action type")
        val type = typeRaw.lowercase()
        val num: (String) -> Int? = { k -> (obj[k] as? Number)?.toInt() ?: (obj[k] as? String)?.toIntOrNull() }
        val lnum: (String) -> Long? = { k -> (obj[k] as? Number)?.toLong() ?: (obj[k] as? String)?.toLongOrNull() }
        val str: (String) -> String? = { k -> obj[k]?.toString()?.takeIf { it.isNotBlank() } }

        return when (type) {
            "tap_node", "click_node", "tapnode" -> (num("node_id") ?: num("nodeId"))?.let {
                if (it <= 0) err("node_id must be > 0") else ParseResult.Ok(ActionEnvelope.TapNode(it))
            } ?: err("tap_node needs node_id")

            "tap", "click" -> {
                val x = num("x") ?: return err("tap needs x")
                val y = num("y") ?: return err("tap needs y")
                ParseResult.Ok(ActionEnvelope.Tap(x, y))
            }

            "long_press", "longpress" -> {
                val ms = lnum("duration_ms") ?: lnum("duration") ?: 600L
                val nid = num("node_id") ?: num("nodeId")
                if (nid != null) ParseResult.Ok(ActionEnvelope.LongPressNode(nid, ms))
                else {
                    val x = num("x") ?: return err("long_press needs x")
                    val y = num("y") ?: return err("long_press needs y")
                    ParseResult.Ok(ActionEnvelope.LongPress(x, y, ms))
                }
            }

            "swipe" -> {
                val pts = parsePoints(obj) ?: parseFromTo(obj)
                if (pts == null || pts.size < 2) return err("swipe needs from/to")
                val ms = lnum("duration_ms") ?: lnum("duration") ?: 300L
                ParseResult.Ok(ActionEnvelope.Swipe(pts, ms))
            }

            "scroll" -> {
                val dir = (str("direction") ?: "down").lowercase()
                val nid = num("node_id") ?: num("nodeId")
                ParseResult.Ok(ActionEnvelope.Scroll(normalizeDir(dir), nid))
            }

            "fling", "swipe_direction" -> {
                val dir = (str("direction") ?: "down").lowercase()
                val nid = num("node_id") ?: num("nodeId")
                ParseResult.Ok(ActionEnvelope.SwipeDirection(normalizeDir(dir), nid))
            }

            "set_text", "type", "input_text" -> {
                val text = obj["text"]?.toString()
                if (text == null) return err("set_text needs text")
                ParseResult.Ok(ActionEnvelope.SetText(num("node_id") ?: num("nodeId"), text))
            }

            "clear_text" -> ParseResult.Ok(
                ActionEnvelope.ClearText(num("node_id") ?: num("nodeId"))
            )

            "press_key", "key" -> {
                val key = str("key") ?: return err("press_key needs key")
                ParseResult.Ok(ActionEnvelope.PressKey(key))
            }

            "global_action", "global" -> {
                val a = str("action") ?: return err("global_action needs action")
                ParseResult.Ok(ActionEnvelope.Global(a))
            }

            "launch_app", "launch", "open_app" -> {
                val pkg = str("package") ?: str("pkg") ?: str("app") ?: return err("launch_app needs package")
                ParseResult.Ok(ActionEnvelope.LaunchApp(pkg))
            }

            "open_url", "url" -> {
                val url = str("url") ?: return err("open_url needs url")
                ParseResult.Ok(ActionEnvelope.OpenUrl(url))
            }

            "wait", "sleep" -> ParseResult.Ok(
                ActionEnvelope.Wait(
                    (lnum("ms") ?: lnum("duration_ms") ?: 500L).coerceIn(0L, 5000L)
                )
            )

            "observe", "screenshot" -> ParseResult.Ok(ActionEnvelope.Observe)
            "ask_user", "ask" -> {
                val q = str("question") ?: "请人工确认下一步"
                ParseResult.Ok(ActionEnvelope.AskUser(q))
            }

            "finish", "done", "complete" -> ParseResult.Ok(
                ActionEnvelope.Finish(str("reason") ?: str("summary") ?: "任务完成")
            )

            else -> ParseResult.Ok(ActionEnvelope.Unknown(type))
        }
    }

    private fun err(msg: String) = ParseResult.Err(msg)

    fun normalizeDir(dir: String): String = when (dir) {
        "up", "上", "向上" -> "up"
        "down", "下", "向下" -> "down"
        "left", "左", "向左" -> "left"
        "right", "右", "向右" -> "right"
        else -> "down"
    }

    /** 归一化动作键，用于 LoopGuard：同名动作 + 同参数。 */
    fun actionKey(a: ActionEnvelope): String = when (a) {
        is ActionEnvelope.TapNode -> "tap_node:${a.nodeId}"
        is ActionEnvelope.Tap -> "tap:${a.x},${a.y}"
        is ActionEnvelope.LongPress -> "long_press:${a.x},${a.y}"
        is ActionEnvelope.LongPressNode -> "long_press_node:${a.nodeId}"
        is ActionEnvelope.Swipe -> "swipe:${a.points.size}:${a.points.first()}"
        is ActionEnvelope.SwipeDirection -> "swipe_dir:${a.dir}:${a.nodeId}"
        is ActionEnvelope.Scroll -> "scroll:${a.dir}:${a.nodeId}"
        is ActionEnvelope.SetText -> "set_text:${a.nodeId}:${a.text.length}"
        is ActionEnvelope.ClearText -> "clear_text:${a.nodeId}"
        is ActionEnvelope.PressKey -> "press_key:${a.key}"
        is ActionEnvelope.Global -> "global:${a.action}"
        is ActionEnvelope.LaunchApp -> "launch_app:${a.pkg}"
        is ActionEnvelope.OpenUrl -> "open_url"
        is ActionEnvelope.Wait -> "wait"
        is ActionEnvelope.Observe -> "observe"
        is ActionEnvelope.AskUser -> "ask_user"
        is ActionEnvelope.Finish -> "finish"
        is ActionEnvelope.Unknown -> "unknown"
    }

    private fun parsePoints(obj: Map<String, Any?>): List<Pair<Int, Int>>? {
        val raw = obj["points"] as? List<*> ?: return null
        val out = ArrayList<Pair<Int, Int>>()
        for (p in raw) {
            val pair = parsePoint(p) ?: continue
            out.add(pair)
        }
        return out
    }

    private fun parsePoint(p: Any?): Pair<Int, Int>? {
        when (p) {
            is List<*> -> {
                if (p.size >= 2) {
                    val x = (p[0] as? Number)?.toInt() ?: (p[0] as? String)?.toIntOrNull()
                    val y = (p[1] as? Number)?.toInt() ?: (p[1] as? String)?.toIntOrNull()
                    if (x != null && y != null) return x to y
                }
            }
            is Map<*, *> -> {
                val x = (p["x"] as? Number)?.toInt() ?: (p["x"] as? String)?.toIntOrNull()
                val y = (p["y"] as? Number)?.toInt() ?: (p["y"] as? String)?.toIntOrNull()
                if (x != null && y != null) return x to y
            }
        }
        return null
    }

    private fun parseFromTo(obj: Map<String, Any?>): List<Pair<Int, Int>>? {
        val from = parsePoint(obj["from"]) ?: parsePoint(obj["start"])
        val to = parsePoint(obj["to"]) ?: parsePoint(obj["end"])
        if (from == null || to == null) {
            val sx = (obj["from_x"] as? Number)?.toInt()
            val sy = (obj["from_y"] as? Number)?.toInt()
            val ex = (obj["to_x"] as? Number)?.toInt()
            val ey = (obj["to_y"] as? Number)?.toInt()
            if (sx != null && sy != null && ex != null && ey != null) return listOf(sx to sy, ex to ey)
            return null
        }
        return listOf(from, to)
    }
}
