package com.example.keyboard

import android.graphics.Color

/**
 * Color scheme for the keyboard surface and keys.
 *
 * The look is "Aero": soft, frosted, borderless. Depth comes from the panel
 * sitting one step darker than the keys plus a real drop shadow (see
 * KeyboardService.KEY_ELEVATION_DP) — never from a 1px outline, which is what
 * made the old palette read like a keypad. `keyBorder`/`wideKeyBorder` are kept
 * transparent on purpose: [KeyView] only draws a stroke when one of them is
 * set, so a theme that *wants* outlines can still ask for one.
 */
data class Palette(
    val background: Int,
    val key: Int,
    val keyPressed: Int,
    val wideKey: Int,
    val wideKeyPressed: Int,
    val keyText: Int,
    val superColor: Int,
    /** Transparent by default — see the class doc. */
    val keyBorder: Int,
    val wideKeyBorder: Int,
    val accent: Int,
    val accentPressed: Int,
    val onAccent: Int,
    /** 1px line along the top edge of the panel: the "glass rim". */
    val topEdge: Int
) {
    companion object {
        val light = Palette(
            background = Color.parseColor("#F4F6FA"),
            key = Color.parseColor("#FFFFFF"),
            keyPressed = Color.parseColor("#DCE3EE"),
            wideKey = Color.parseColor("#E9EDF5"),
            wideKeyPressed = Color.parseColor("#C9D2E1"),
            keyText = Color.parseColor("#101623"),
            superColor = Color.parseColor("#8A97AC"),
            keyBorder = Color.TRANSPARENT,
            wideKeyBorder = Color.TRANSPARENT,
            accent = Color.parseColor("#0A84FF"),
            accentPressed = Color.parseColor("#0069D9"),
            onAccent = Color.parseColor("#FFFFFF"),
            topEdge = Color.parseColor("#B3FFFFFF")
        )

        val dark = Palette(
            background = Color.parseColor("#12161E"),
            key = Color.parseColor("#2C3442"),
            keyPressed = Color.parseColor("#61708A"),
            wideKey = Color.parseColor("#3A4454"),
            wideKeyPressed = Color.parseColor("#7385A0"),
            keyText = Color.parseColor("#F4F7FB"),
            superColor = Color.parseColor("#8D9AB0"),
            keyBorder = Color.TRANSPARENT,
            wideKeyBorder = Color.TRANSPARENT,
            accent = Color.parseColor("#0A84FF"),
            accentPressed = Color.parseColor("#409CFF"),
            onAccent = Color.parseColor("#FFFFFF"),
            topEdge = Color.parseColor("#14FFFFFF")
        )
    }
}
