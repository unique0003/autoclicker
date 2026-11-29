package com.example.autoclicker

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private companion object {
        val BG = Color.rgb(10, 10, 14)
        val CARD = Color.rgb(22, 22, 28)
        val FIELD = Color.rgb(32, 32, 40)
        val LINE = Color.rgb(48, 48, 58)
        val ACCENT = Color.rgb(236, 236, 245)
        val TEXT = Color.rgb(240, 240, 246)
        val SUB = Color.rgb(150, 150, 165)
        val OK = Color.rgb(61, 214, 140)
        val BAD = Color.rgb(229, 72, 77)
        val PRESETS = listOf(
            "ช้า" to 1000L, "กลาง" to 300L, "เร็ว" to 100L, "สุดเร็ว" to 50L
        )
    }

    private lateinit var status: TextView
    private lateinit var primary: Button
    private lateinit var unlimitedSw: Switch
    private lateinit var lockSw: Switch
    private lateinit var awakeSw: Switch
    private val fields = LinkedHashMap<String, EditText>()
    private val chips = mutableListOf<Pair<TextView, Long>>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, r: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(r).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun label(s: String, size: Float = 14f, color: Int = TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun card(parent: LinearLayout): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, 18, LINE)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        parent.addView(this)
    }

    private fun toggleRow(parent: LinearLayout, title: String, sub: String, on: Boolean): Switch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(label(title, 15f, TEXT, true))
        texts.addView(label(sub, 12f, SUB))
        val sw = Switch(this).apply { isChecked = on }
        row.addView(texts)
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun field(parent: LinearLayout, key: String, title: String, value: Long) {
        parent.addView(label(title, 12f, SUB).apply { setPadding(0, dp(10), 0, dp(4)) })
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(value.toString())
            setTextColor(TEXT); setHintTextColor(SUB)
            background = rounded(FIELD, 12, LINE)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        fields[key] = e
        parent.addView(e)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val cfg = Prefs.load(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(32))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(col)
        })

        // ---------- header: โลโก้ + ชื่อ
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(20).toFloat()) }
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)).apply { marginEnd = dp(16) }
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("Auto Clicker", 26f, ACCENT, true))
        titles.addView(label("คลิกอัตโนมัติ • วิ่งต่อเนื่องจนกว่าคุณจะกดหยุด", 12f, SUB))
        header.addView(logo)
        header.addView(titles)
        col.addView(header)

        // ---------- สถานะ + ปุ่มหลักปุ่มเดียว
        val statusCard = card(col)
        status = label("", 14f, SUB, true)
        statusCard.addView(status)
        primary = Button(this).apply {
            isAllCaps = false
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(10, 10, 14))
            stateListAnimator = null
            background = rounded(ACCENT, 16)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { topMargin = dp(12) }
            setOnClickListener { onPrimary() }
        }
        statusCard.addView(primary)
        statusCard.addView(
            label(
                "วิธีใช้: เปิดแผงลอย → ไปที่แอปที่ต้องการ → กด ＋ แล้วลากวงกลมไปวางบนปุ่ม → กด ▶",
                12f, SUB
            ).apply { setPadding(0, dp(10), 0, 0) }
        )

        // ---------- ความเร็ว (พรีเซ็ต)
        val speedCard = card(col)
        speedCard.addView(label("ความเร็วการคลิก", 15f, TEXT, true))
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        for ((name, ms) in PRESETS) {
            val sec = if (ms >= 1000) "1 วิ" else "${ms / 1000.0} วิ"
            val chip = TextView(this).apply {
                text = "$name\n$sec"
                gravity = Gravity.CENTER
                textSize = 13f
                setPadding(0, dp(10), 0, dp(10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = dp(6) }
                setOnClickListener {
                    fields["interval"]?.setText(ms.toString())
                    saveAll(); highlightChips()
                }
            }
            chips.add(chip to ms)
            chipRow.addView(chip)
        }
        speedCard.addView(chipRow)

        // ---------- ตัวเลือกหลัก
        val optCard = card(col)
        unlimitedSw = toggleRow(optCard, "ไม่จำกัดเวลา", "ทำงานต่อเนื่องจนกว่าจะกด ⏹ เอง", cfg.unlimited)
        awakeSw = toggleRow(optCard, "กันหน้าจอดับขณะทำงาน", "ไม่งั้นจอล็อกแล้วการคลิกหยุด", cfg.keepAwake)
        lockSw = toggleRow(optCard, "หยุดเมื่อสลับแอป", "เปิดไว้เพื่อความปลอดภัย / ปิดไว้ถ้าอยากให้ไม่หยุดเอง", cfg.lockToApp)
        for (sw in listOf(unlimitedSw, awakeSw, lockSw)) sw.setOnCheckedChangeListener { _, _ -> saveAll() }

        // ---------- กันระบบปิดแอป
        col.addView(Button(this).apply {
            isAllCaps = false
            text = "ป้องกันระบบปิดแอปเอง (แนะนำ)"
            setTextColor(TEXT)
            stateListAnimator = null
            background = rounded(CARD, 16, LINE)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50)
            ).apply { topMargin = dp(12) }
            setOnClickListener {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                catch (_: Exception) { toast("เปิดหน้านี้ไม่ได้ ไปที่ ตั้งค่า > แบตเตอรี่ > ไม่จำกัดการใช้งานแบตของแอปนี้") }
            }
        })
        col.addView(
            label("เลือก Auto Clicker แล้วตั้งเป็น \"ไม่จำกัด / ไม่เพิ่มประสิทธิภาพ\" เพื่อไม่ให้ระบบปิดบริการระหว่างใช้งานนานๆ", 12f, SUB)
                .apply { setPadding(dp(4), dp(8), dp(4), 0) }
        )

        // ---------- ขั้นสูง (พับได้)
        val advCard = card(col)
        val advBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val advTitle = label("ตั้งค่าขั้นสูง  ▾", 15f, TEXT, true)
        advTitle.setOnClickListener {
            val open = advBody.visibility == View.VISIBLE
            advBody.visibility = if (open) View.GONE else View.VISIBLE
            advTitle.text = if (open) "ตั้งค่าขั้นสูง  ▾" else "ตั้งค่าขั้นสูง  ▴"
        }
        advCard.addView(advTitle)
        advCard.addView(advBody)
        field(advBody, "interval", "ช่วงเวลาระหว่างการคลิก (มิลลิวินาที, ขั้นต่ำ 50)", cfg.intervalMs)
        field(advBody, "jitter", "สุ่มเวลา ± (มิลลิวินาที)", cfg.jitterMs)
        field(advBody, "posJitter", "สุ่มตำแหน่ง ± (พิกเซล)", cfg.posJitterPx.toLong())
        field(advBody, "hold", "กดค้างต่อการแตะ (มิลลิวินาที)", cfg.holdMs)
        field(advBody, "swipe", "ระยะเวลาการปัด (มิลลิวินาที)", cfg.swipeMs)
        field(advBody, "repeat", "จำนวนรอบ (0 = ไม่จำกัด)", cfg.repeat.toLong())
        field(advBody, "maxRuntime", "จำกัดเวลา (วินาที) — ใช้เมื่อปิด \"ไม่จำกัดเวลา\"", cfg.maxRuntimeSec.toLong())
        field(advBody, "delay", "หน่วงก่อนเริ่ม (วินาที)", cfg.startDelaySec.toLong())

        // ---------- ความปลอดภัย
        col.addView(
            label(
                "ความปลอดภัย: ไม่อ่านเนื้อหาหน้าจอ • ไม่มีสิทธิ์อินเทอร์เน็ต • ไม่เก็บ/ส่งข้อมูล • หยุดอัตโนมัติเมื่อปิดจอหรือเข้าหน้า Settings/ขอสิทธิ์/ติดตั้งแอป\n" +
                    "อย่าใช้กับหน้าชำระเงิน/โอนเงิน/ยืนยันตัวตน และเช็กกฎของเกมก่อนใช้",
                11f, SUB
            ).apply { setPadding(dp(4), dp(16), dp(4), 0) }
        )

        highlightChips()
    }

    private fun onPrimary() {
        val s = ClickService.instance
        when {
            s == null -> try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                toast("เลือก Auto Clicker แล้วกดเปิดใช้งาน")
            } catch (_: Exception) { toast("เปิดหน้า Accessibility ไม่ได้") }
            !s.isPanelShown() -> { saveAll(); s.showPanel(); moveTaskToBack(true) }
            else -> { s.hidePanel(); refresh() }
        }
    }

    private fun refresh() {
        val s = ClickService.instance
        when {
            s == null -> {
                status.text = "● ยังไม่ได้เปิดบริการ Accessibility"; status.setTextColor(BAD)
                primary.text = "① เปิดบริการ Accessibility"
            }
            !s.isPanelShown() -> {
                status.text = "● พร้อมใช้งาน"; status.setTextColor(OK)
                primary.text = "② เปิดแผงควบคุมลอย"
            }
            else -> {
                status.text = "● แผงควบคุมกำลังแสดงอยู่"; status.setTextColor(OK)
                primary.text = "ซ่อนแผงควบคุม"
            }
        }
    }

    private fun highlightChips() {
        val cur = fields["interval"]?.text?.toString()?.trim()?.toLongOrNull()
        for ((chip, ms) in chips) {
            val on = cur == ms
            chip.background = if (on) rounded(ACCENT, 12) else rounded(FIELD, 12, LINE)
            chip.setTextColor(if (on) Color.rgb(10, 10, 14) else TEXT)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onPause() {
        saveAll()
        super.onPause()
    }

    private fun saveAll() {
        fun l(k: String, d: Long) = fields[k]?.text?.toString()?.trim()?.toLongOrNull() ?: d
        val d = Prefs.Config()
        Prefs.save(
            this, Prefs.Config(
                intervalMs = l("interval", d.intervalMs),
                jitterMs = l("jitter", d.jitterMs),
                posJitterPx = l("posJitter", d.posJitterPx.toLong()).toInt(),
                holdMs = l("hold", d.holdMs),
                swipeMs = l("swipe", d.swipeMs),
                repeat = l("repeat", d.repeat.toLong()).toInt(),
                unlimited = unlimitedSw.isChecked,
                maxRuntimeSec = l("maxRuntime", d.maxRuntimeSec.toLong()).toInt(),
                startDelaySec = l("delay", d.startDelaySec.toLong()).toInt(),
                lockToApp = lockSw.isChecked,
                keepAwake = awakeSw.isChecked
            )
        )
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
