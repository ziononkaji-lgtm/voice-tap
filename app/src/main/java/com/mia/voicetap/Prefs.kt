package com.mia.voicetap

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 登録座標（画面サイズに対する割合 0.0〜1.0）を SharedPreferences に保存する。 */
object Prefs {
    private const val FILE = "voicetap_prefs"
    private const val KEY_BUTTONS = "buttons_json"
    private const val KEY_MULTIPLIERS_ADDED = "multiplier_buttons_added_v1"
    private const val KEY_ENGLISH_ALIASES_ADDED = "english_aliases_added_v1"
    private const val KEY_NUMBERED_BUTTONS = "numbered_buttons_v1"

    data class Pos(val x: Float, val y: Float)

    /** ユーザーが追加・削除できるタップボタン1件。 */
    data class TapButton(
        val id: String,
        val name: String,
        val commands: List<String>,
        val x: Float,
        val y: Float,
        val color: String
    )

    // デフォルトは画面下部の左・中・右（ゲームのアクションボタン想定）
    val DEFAULT_DOWN = Pos(0.22f, 0.90f)
    val DEFAULT_CALL = Pos(0.50f, 0.90f)
    val DEFAULT_RAISE = Pos(0.78f, 0.90f)

    // 新規ボタンに順に割り当てる色パレット
    private val PALETTE = listOf(
        "#B71C1C", "#1565C0", "#2E7D32", "#6A1B9A", "#EF6C00",
        "#00838F", "#4E342E", "#283593", "#AD1457", "#558B2F"
    )

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(ctx: Context, key: String, def: Pos): Pos {
        val p = prefs(ctx)
        return Pos(
            p.getFloat("${key}_x", def.x),
            p.getFloat("${key}_y", def.y)
        )
    }

    fun save(ctx: Context, key: String, pos: Pos) {
        prefs(ctx).edit()
            .putFloat("${key}_x", pos.x.coerceIn(0f, 1f))
            .putFloat("${key}_y", pos.y.coerceIn(0f, 1f))
            .apply()
    }

    fun down(ctx: Context) = load(ctx, "down", DEFAULT_DOWN)
    fun call(ctx: Context) = load(ctx, "call", DEFAULT_CALL)
    fun raise(ctx: Context) = load(ctx, "raise", DEFAULT_RAISE)

    fun isRegistered(ctx: Context): Boolean =
        prefs(ctx).contains("down_x")

    // ---------- ボタンリスト（v2） ----------

    /**
     * ボタンリストを読み込む。未保存なら v1 の固定3ボタン座標から自動移行する。
     */
    fun loadButtons(ctx: Context): MutableList<TapButton> {
        val raw = prefs(ctx).getString(KEY_BUTTONS, null)
        if (raw == null) {
            val migrated = migrateFromLegacy(ctx)
            saveButtons(ctx, migrated)
            return ensureMultiplierButtons(ctx, migrated)
        }
        val list = mutableListOf<TapButton>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val cmds = mutableListOf<String>()
                val ca = o.optJSONArray("commands")
                if (ca != null) {
                    for (j in 0 until ca.length()) cmds.add(ca.getString(j))
                }
                list.add(
                    TapButton(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        commands = cmds,
                        x = o.getDouble("x").toFloat(),
                        y = o.getDouble("y").toFloat(),
                        color = o.optString("color", PALETTE[i % PALETTE.size])
                    )
                )
            }
        }
        return ensureMultiplierButtons(ctx, list)
    }

    /**
     * 倍率ボタン（2倍/3倍/4倍）を一度だけ自動で追加する。
     * 同じ名前のボタンが既にある場合はその分は追加しない。
     * 座標は仮位置なので、ユーザーが位置登録モードで実際のボタンに合わせる前提。
     */
    private fun ensureMultiplierButtons(
        ctx: Context,
        list: MutableList<TapButton>
    ): MutableList<TapButton> {
        val p = prefs(ctx)
        if (p.getBoolean(KEY_MULTIPLIERS_ADDED, false)) return ensureEnglishAliases(ctx, list)
        val defs = listOf(
            TapButton(
                "mul2", "2倍", listOf("2倍", "ニバイ"),
                0.30f, 0.70f, PALETTE[3]
            ),
            TapButton(
                "mul3", "3倍", listOf("3倍", "サンバイ"),
                0.50f, 0.70f, PALETTE[5]
            ),
            TapButton(
                "mul4", "4倍", listOf("4倍", "ヨンバイ", "シバイ"),
                0.70f, 0.70f, PALETTE[4]
            )
        )
        var changed = false
        for (def in defs) {
            if (list.none { it.name == def.name }) {
                list.add(def)
                changed = true
            }
        }
        if (changed) saveButtons(ctx, list)
        p.edit().putBoolean(KEY_MULTIPLIERS_ADDED, true).apply()
        return ensureEnglishAliases(ctx, list)
    }

    /**
     * 倍率ボタンに英語の音声ワード（トゥー/スリー/フォー等）を一度だけ追加する。
     * 対象は名前に「2倍」「3倍」「4倍」（全角数字も可）を含むボタン。
     * 日本語の数字読みより英語のほうが認識が安定する場合があるため。
     */
    private fun ensureEnglishAliases(
        ctx: Context,
        list: MutableList<TapButton>
    ): MutableList<TapButton> {
        val p = prefs(ctx)
        if (p.getBoolean(KEY_ENGLISH_ALIASES_ADDED, false)) return ensureNumberedButtons(ctx, list)
        val aliases = mapOf(
            "2倍" to listOf("トゥー", "ツー", "two"),
            "3倍" to listOf("スリー", "three"),
            "4倍" to listOf("フォー", "four")
        )
        var changed = false
        for (i in list.indices) {
            val b = list[i]
            val normalizedName = b.name
                .replace('２', '2').replace('３', '3').replace('４', '4')
            val add = aliases.entries.firstOrNull { normalizedName.contains(it.key) }?.value
                ?: continue
            val merged = b.commands.toMutableList()
            for (a in add) {
                if (a !in merged) {
                    merged.add(a)
                    changed = true
                }
            }
            if (merged.size != b.commands.size) {
                list[i] = b.copy(commands = merged)
            }
        }
        if (changed) saveButtons(ctx, list)
        p.edit().putBoolean(KEY_ENGLISH_ALIASES_ADDED, true).apply()
        return ensureNumberedButtons(ctx, list)
    }

    /**
     * 倍率ボタン（2倍/3倍/4倍）を、左から順に「1番/2番/3番」へ一度だけ改名する。
     * エムホールデムのベット額ボタンは倍率ではなくポット割合（1/3ポット等）で並ぶため、
     * 位置の番号で呼ぶほうが実態に合う（ユーザー判断）。座標と色はそのまま引き継ぎ、
     * 同じ番号になる重複ボタンは先勝ちで1つにまとめる。
     */
    private fun ensureNumberedButtons(
        ctx: Context,
        list: MutableList<TapButton>
    ): MutableList<TapButton> {
        val p = prefs(ctx)
        if (p.getBoolean(KEY_NUMBERED_BUTTONS, false)) return list
        val commandsFor = mapOf(
            "1番" to listOf("1番", "イチバン", "ワン"),
            "2番" to listOf("2番", "ニバン", "トゥー", "ツー", "two"),
            "3番" to listOf("3番", "サンバン", "スリー", "three")
        )
        fun targetFor(name: String): String? {
            val n = name.replace('２', '2').replace('３', '3').replace('４', '4')
            return when {
                n.contains("2倍") -> "1番"
                n.contains("3倍") -> "2番"
                n.contains("4倍") -> "3番"
                else -> null
            }
        }
        val out = mutableListOf<TapButton>()
        val emitted = mutableSetOf<String>()
        var changed = false
        for (b in list) {
            val target = targetFor(b.name)
            if (target == null) {
                out.add(b)
            } else {
                changed = true
                if (emitted.add(target)) {
                    out.add(b.copy(name = target, commands = commandsFor.getValue(target)))
                }
                // 重複する倍率ボタンは落とす
            }
        }
        if (changed) saveButtons(ctx, out)
        p.edit().putBoolean(KEY_NUMBERED_BUTTONS, true).apply()
        return out
    }

    fun saveButtons(ctx: Context, buttons: List<TapButton>) {
        val arr = JSONArray()
        for (b in buttons) {
            val o = JSONObject()
            o.put("id", b.id)
            o.put("name", b.name)
            o.put("commands", JSONArray(b.commands))
            o.put("x", b.x.toDouble())
            o.put("y", b.y.toDouble())
            o.put("color", b.color)
            arr.put(o)
        }
        prefs(ctx).edit().putString(KEY_BUTTONS, arr.toString()).apply()
    }

    private fun migrateFromLegacy(ctx: Context): MutableList<TapButton> {
        val d = down(ctx)
        val c = call(ctx)
        val r = raise(ctx)
        return mutableListOf(
            TapButton(
                "down", "ダウン",
                listOf("ダウン", "タウン", "フォールド", "オリ"),
                d.x, d.y, PALETTE[0]
            ),
            TapButton(
                "call", "コール",
                listOf("コール", "チェック"),
                c.x, c.y, PALETTE[1]
            ),
            TapButton(
                "raise", "レイズ",
                listOf("レイズ", "ベット"),
                r.x, r.y, PALETTE[2]
            )
        )
    }

    /** 次の新規ボタン用カラー（既存と重なりにくい順）。 */
    fun nextColor(existing: List<TapButton>): String {
        val used = existing.map { it.color }.toSet()
        return PALETTE.firstOrNull { it !in used }
            ?: PALETTE[existing.size % PALETTE.size]
    }

    /** 新規ボタンの仮位置（画面下部中央付近。既存数に応じて少しずらす）。 */
    fun defaultPosForNew(existingCount: Int): Pos {
        val y = 0.82f + (existingCount % 4) * 0.04f
        return Pos(0.5f, y.coerceAtMost(0.95f))
    }
}
