package top.wkbin.taixu.runtime.gui.selfcheck

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import top.wkbin.taixu.runtime.R

/**
 * 零外部副作用的本地 GUI 链路自检靶场 Activity（主屏/分身虚拟屏共用）。
 * 仅在存在有效活跃 [PhoneSelfCheckTargetRegistry.Ticket] 时展示，用于验证截屏、无障碍读树、点击与中文输入闭环。
 */
class PhoneSelfCheckTargetActivity : Activity() {
    private var ticket: PhoneSelfCheckTargetRegistry.Ticket? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val runId = intent?.getStringExtra(PhoneSelfCheckContract.EXTRA_RUN_ID)
        val matched = PhoneSelfCheckTargetRegistry.findActive(runId)
        val displayId = runCatching { display?.displayId ?: 0 }.getOrDefault(0)
        if (matched == null || !matched.attachActivity(this, displayId, taskId)) {
            finish()
            return
        }
        ticket = matched

        val dp = resources.displayMetrics.density
        val pad = (24 * dp).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(pad, pad * 2, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "太墟操控链路自检靶场"
            setTextColor(Color.BLACK)
            textSize = 20f
        })

        root.addView(View(this).apply {
            id = R.id.taixu_selfcheck_marker
            contentDescription = PhoneSelfCheckContract.markerToken(matched.runId)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            setBackgroundColor(Color.rgb(45, 118, 210))
        }, LinearLayout.LayoutParams((72 * dp).toInt(), (24 * dp).toInt()).apply {
            topMargin = (12 * dp).toInt()
        })

        val counterView = TextView(this).apply {
            id = R.id.taixu_selfcheck_counter
            text = "0"
            setTextColor(Color.BLACK)
            textSize = 26f
        }
        root.addView(counterView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = (16 * dp).toInt()
        })

        root.addView(Button(this).apply {
            id = R.id.taixu_selfcheck_button
            text = "点击自检按钮"
            setOnClickListener {
                val count = matched.onButtonTapped()
                counterView.text = count.toString()
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = (16 * dp).toInt()
        })

        if (matched.fullMode) {
            root.addView(EditText(this).apply {
                id = R.id.taixu_selfcheck_edit
                hint = "自检输入框"
                inputType = InputType.TYPE_CLASS_TEXT
                setTextColor(Color.BLACK)
                setHintTextColor(Color.GRAY)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) {
                        matched.onTextChanged(s?.toString().orEmpty())
                    }
                })
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (16 * dp).toInt()
            })
        }

        setContentView(root)
    }

    override fun onDestroy() {
        ticket?.detachActivity(this)
        ticket = null
        super.onDestroy()
    }
}
