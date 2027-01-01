package com.hermesvox.avatar

import android.app.AlertDialog
import android.content.SharedPreferences
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.hermesvox.R
import com.hermesvox.avatar.AvatarControls.Preset
import com.hermesvox.avatar.AvatarControls.Slider
import kotlin.math.roundToInt

/**
 * The avatar's rows in Settings → Appearance. They are built from [AvatarControls] and from what the
 * chosen avatar can do, so a new avatar needs no work here. Each change is written at once, and the
 * live preview above follows it. [onAvatar] hears which avatar the rows are for.
 */
class AvatarSettingsPanel(
    private val activity: AppCompatActivity,
    private val prefs: SharedPreferences,
    private val panel: LinearLayout,
    private val onAvatar: (String) -> Unit,
) {
    private var fine = false

    fun show() {
        panel.removeAllViews()
        val id = AvatarControls.avatar(prefs)
        val form = AvatarForms.of(id)
        choice(R.string.hv_av_avatar, AvatarForms.CHOICES.map { it to nameOf(it) }, id, aboutOf(id)) { put(AvatarControls.KEY_AVATAR, it) }
        if (form != null) body(form)
        onAvatar(id)
    }

    private fun body(form: AvatarForm) {
        val work = WorkStyle.of(prefs.getString(AvatarControls.KEY_WORK, null))
        choice(R.string.hv_av_work, WorkStyle.values().map { it.token to text(WORK.getValue(it).first) }, work.token,
            text(WORK.getValue(work).second)) { put(AvatarControls.KEY_WORK, it) }
        if (work == WorkStyle.AUTO) slider(AvatarControls.AFTER, R.string.hv_av_after) { activity.getString(R.string.hv_av_seconds, it.roundToInt().toString()) }

        val preset = Preset.of(prefs)
        val mixed = text(R.string.hv_av_own_mix)
        val options = Preset.values().map { it.name to text(PRESETS.getValue(it)) }
        choice(R.string.hv_av_movement, if (preset == null) options + (OWN to mixed) else options, preset?.name ?: OWN, text(R.string.hv_av_movement_hint)) { name ->
            Preset.values().firstOrNull { it.name == name }?.let { p ->
                val e = prefs.edit()
                for ((s, v) in p.values) e.putFloat(s.key, v)
                e.apply()
            }
        }
        row(R.layout.avatar_row_choice).apply {
            title(this, R.string.hv_av_fine)
            findViewById<TextView>(R.id.avatar_row_value).text = text(if (fine) R.string.hv_av_hide else R.string.hv_av_show)
            findViewById<View>(R.id.avatar_row_hint).visibility = View.GONE
            setOnClickListener { fine = !fine; show() }
        }
        if (fine) for (s in AvatarControls.movementFor(form)) slider(s, MOVES.getValue(s))

        switch(AvatarControls.KEY_NOTICE, R.string.hv_av_notice, R.string.hv_av_notice_hint)
        switch(AvatarControls.KEY_HELPERS, R.string.hv_av_helpers, R.string.hv_av_helpers_hint)
        val colour = BodyColour.of(prefs.getString(AvatarControls.KEY_BODY, null))
        choice(R.string.hv_av_body, BodyColour.values().map { it.token to text(BODIES.getValue(it)) }, colour.token, null) { put(AvatarControls.KEY_BODY, it) }
        val accent = AccentColour.of(prefs.getString(AvatarControls.KEY_ACCENT, null))
        choice(R.string.hv_av_accent, AccentColour.values().map { it.token to text(ACCENTS.getValue(it)) }, accent.token, null) { put(AvatarControls.KEY_ACCENT, it) }
        slider(AvatarControls.GLOW, R.string.hv_av_glow)
        slider(AvatarControls.SIZE, R.string.hv_av_size)
        slider(AvatarControls.DETAIL, R.string.hv_av_detail)
    }

    // ---- rows -------------------------------------------------------------------------------------
    private fun text(id: Int) = activity.getString(id)
    private fun put(key: String, v: String) = prefs.edit().putString(key, v).apply()
    private fun row(layout: Int): View = LayoutInflater.from(activity).inflate(layout, panel, false).also { panel.addView(it) }
    private fun title(v: View, id: Int) { v.findViewById<TextView>(R.id.avatar_row_title).text = text(id) }

    private fun choice(titleId: Int, options: List<Pair<String, String>>, current: String, hint: String?, chosen: (String) -> Unit) {
        val at = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
        row(R.layout.avatar_row_choice).apply {
            title(this, titleId)
            findViewById<TextView>(R.id.avatar_row_value).text = options[at].second
            findViewById<TextView>(R.id.avatar_row_hint).let { if (hint == null) it.visibility = View.GONE else it.text = hint }
            setOnClickListener {
                AlertDialog.Builder(activity).setTitle(titleId)
                    .setSingleChoiceItems(options.map { it.second }.toTypedArray(), at) { d, which ->
                        chosen(options[which].first)
                        d.dismiss()
                        show()
                    }.show()
            }
        }
    }

    private fun switch(key: String, titleId: Int, hintId: Int) {
        row(R.layout.avatar_row_switch).apply {
            title(this, titleId)
            findViewById<TextView>(R.id.avatar_row_hint).text = text(hintId)
            val s = findViewById<SwitchCompat>(R.id.avatar_row_switch)
            s.contentDescription = text(titleId)
            s.isChecked = prefs.getBoolean(key, true)
            s.setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply() }
            setOnClickListener { s.toggle() }
        }
    }

    private fun slider(s: Slider, titleId: Int, say: (Float) -> String = { activity.getString(R.string.hv_av_percent, (it * 100).roundToInt().toString()) }) {
        row(R.layout.avatar_row_slider).apply {
            title(this, titleId)
            val value = findViewById<TextView>(R.id.avatar_row_value)
            val reset = findViewById<TextView>(R.id.avatar_row_reset)
            val seek = findViewById<SeekBar>(R.id.avatar_row_seek)
            fun shown(p: Int) {
                value.text = say(s.at(p))
                val same = p == s.progressOf(s.default)
                reset.alpha = if (same) 0.35f else 1f
                reset.isClickable = !same
            }
            seek.contentDescription = text(titleId)
            seek.max = s.steps
            seek.progress = s.progressOf(prefs.getFloat(s.key, s.default))
            reset.setOnClickListener {
                prefs.edit().putFloat(s.key, s.default).apply()
                seek.progress = s.progressOf(s.default)
                shown(seek.progress)
            }
            shown(seek.progress)
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    prefs.edit().putFloat(s.key, s.at(p)).apply()
                    shown(p)
                }
                override fun onStartTrackingTouch(b: SeekBar) {}
                override fun onStopTrackingTouch(b: SeekBar) {}
            })
        }
    }

    /** What people read about a choice: `hv_avatar_<id>_name` and `_about`, held by `AvatarControlsTest`. */
    private fun translated(id: String, part: String): String? =
        activity.resources.getIdentifier("hv_avatar_${id}_$part", "string", activity.packageName).takeIf { it != 0 }?.let { text(it) }
    private fun nameOf(id: String) = translated(id, "name") ?: id
    private fun aboutOf(id: String) = translated(id, "about")

    private companion object {
        const val OWN = "own"
        val WORK = mapOf(
            WorkStyle.AUTO to (R.string.hv_av_work_auto to R.string.hv_av_work_auto_hint),
            WorkStyle.BECOME to (R.string.hv_av_work_become to R.string.hv_av_work_become_hint),
            WorkStyle.PLAY to (R.string.hv_av_work_play to R.string.hv_av_work_play_hint),
        )
        val PRESETS = mapOf(Preset.STILL to R.string.hv_av_still, Preset.CALM to R.string.hv_av_calm,
            Preset.NATURAL to R.string.hv_av_natural, Preset.WILD to R.string.hv_av_wild)
        val MOVES = mapOf(
            AvatarControls.LOOSENESS to R.string.hv_av_looseness, AvatarControls.VOICE to R.string.hv_av_voice,
            AvatarControls.HANDS to R.string.hv_av_hands, AvatarControls.HEAD to R.string.hv_av_head,
            AvatarControls.SMELL to R.string.hv_av_smell, AvatarControls.TAIL to R.string.hv_av_tail,
            AvatarControls.PACE to R.string.hv_av_pace, AvatarControls.HABITS to R.string.hv_av_habits,
        )
        val BODIES = mapOf(BodyColour.CYAN to R.string.hv_av_cyan, BodyColour.ROSE to R.string.hv_av_rose,
            BodyColour.GOLD to R.string.hv_av_gold, BodyColour.MOSS to R.string.hv_av_moss)
        val ACCENTS = mapOf(AccentColour.CORAL to R.string.hv_av_coral, AccentColour.VIOLET to R.string.hv_av_violet,
            AccentColour.MATCHING to R.string.hv_av_matching)
    }
}
