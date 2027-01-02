package ru.r3x.websdr

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.Switch

class SettingsActivity : Activity() {
    private var look = ""

    override fun onStart() { super.onStart(); if (look != Look.key(this)) recreate() }

    override fun onCreate(s: Bundle?) {
        Look.apply(this)
        look = Look.key(this)
        super.onCreate(s)
        setContentView(R.layout.settings)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        val p = Prefs(this)
        val auto = findViewById<Switch>(R.id.autoplay)
        if (s == null) auto.isChecked = p.autoplay
        findViewById<Button>(R.id.sources).setOnClickListener { startActivity(Intent(this, SourcesActivity::class.java)) }
        auto.setOnCheckedChangeListener { _, on -> p.autoplay = on }
        findViewById<Button>(R.id.look).setOnClickListener { startActivity(Intent(this, InterfaceActivity::class.java)) }
        val p0 = findViewById<Switch>(R.id.awake); val p1 = findViewById<Switch>(R.id.even)
        if (s == null) { p0.isChecked = p.awake; p1.isChecked = p.even }
        p0.setOnCheckedChangeListener { _, on -> p.awake = on }
        p1.setOnCheckedChangeListener { _, on -> p.even = on; Radio.loadSound(this) }
        val vol = findViewById<android.widget.SeekBar>(R.id.vol); val volText = findViewById<android.widget.TextView>(R.id.volText)
        vol.progress = p.vol / 5; volText.text = "${p.vol}%"
        vol.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(b: android.widget.SeekBar, v: Int, user: Boolean) { volText.text = "${v * 5}%"; if (user) { p.vol = v * 5; Radio.muted = false; Radio.loadSound(this@SettingsActivity) } }
            override fun onStartTrackingTouch(b: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(b: android.widget.SeekBar) {}
        })
        choice(R.id.reserve, listOf(Reserve.AUTO, Reserve.LOW, Reserve.HIGH), p.reserve, { listOf(tr("сам"), tr("меньше задержка"), tr("устойчивее"))[it] }) { p.reserve = it; AudioSink.reserve = Reserve(it) }
        choice(R.id.hang, listOf(1, 2, 3, 5, 10, 15), p.hang, { tr("{} с", it) }) { p.hang = it }
        choice(R.id.stay, listOf(0, 30, 60, 120, 300), p.stay, { if (it == 0) tr("без лимита") else if (it < 60) tr("{} с", it) else tr("{} мин", it / 60) }) { p.stay = it }

        val langs = listOf("", "ru", "en")
        findViewById<Spinner>(R.id.lang).run {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, listOf(tr("Как в системе"), "Русский", "English"))
            setSelection(langs.indexOf(p.lang).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, i: Int, l: Long) { if (langs[i] != p.lang) { p.lang = langs[i]; Tr.restart(this@SettingsActivity) } }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
        }

        Look.paint(this)
    }

    private fun choice(id: Int, values: List<Int>, now: Int, label: (Int) -> String, set: (Int) -> Unit) = findViewById<Spinner>(id).run {
        adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, values.map(label))
        setSelection(values.indexOf(now).coerceAtLeast(0))
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, i: Int, l: Long) {
                if (values[i] == now && tag == null) return // начальная установка
                tag = i; set(values[i]); if (Scanner.on) Scanner.start(this@SettingsActivity)
            }
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }
    }
}
