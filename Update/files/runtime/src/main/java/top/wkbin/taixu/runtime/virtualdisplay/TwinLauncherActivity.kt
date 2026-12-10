package top.wkbin.taixu.runtime.virtualdisplay

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 分身副屏独立桌面（完全隔离于宿主 `com.android.launcher` 数据库）：
 * - 实时过滤本机可启动应用并支持搜索，绝不触发系统 `SecondaryDisplayLauncher`；
 * - 点击通过 [ActivityOptions.setLaunchDisplayId] 直接在当前虚拟屏打开目标应用。
 */
class TwinLauncherActivity : Activity() {
    private var allApps: List<LaunchApp> = emptyList()
    private lateinit var grid: GridLayout
    private lateinit var emptyView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (windowManager.defaultDisplay.displayId == 0) {
            finish()
            return
        }
        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF12141A.toInt())
            setPadding(pad, pad, pad, pad)
        }
        root.addView(
            TextView(this).apply {
                text = "分身桌面"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setPadding(0, 0, 0, dp(4))
            },
        )
        root.addView(
            TextView(this).apply {
                text = "点选应用在此虚拟屏打开（已隔离系统桌面布局）"
                setTextColor(0x99FFFFFF.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, 0, 0, dp(12))
            },
        )
        val searchBox = EditText(this).apply {
            hint = "搜索应用名或包名…"
            setHintTextColor(0x66FFFFFF)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(0xFF1D202A.toInt())
                cornerRadius = dp(14).toFloat()
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    renderApps(s?.toString().orEmpty())
                }
            })
        }
        root.addView(
            searchBox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) },
        )

        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF12141A.toInt())
        }
        val listHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        grid = GridLayout(this).apply {
            columnCount = COLUMNS
        }
        emptyView = TextView(this).apply {
            text = "未找到匹配应用"
            setTextColor(0x99FFFFFF.toInt())
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(24), 0, dp(24))
        }
        listHost.addView(grid)
        listHost.addView(emptyView)
        scroll.addView(listHost)
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        setContentView(root)

        allApps = launchableApps()
        renderApps("")
    }

    override fun onResume() {
        super.onResume()
        if (allApps.isEmpty()) {
            allApps = launchableApps()
            renderApps("")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 副屏桌面吞掉返回，避免误关或退到黑屏。
    }

    private fun renderApps(query: String) {
        val q = query.trim().lowercase()
        val filtered = if (q.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.label.toString().lowercase().contains(q) ||
                    it.packageName.lowercase().contains(q)
            }
        }
        grid.removeAllViews()
        if (filtered.isEmpty()) {
            grid.visibility = android.view.View.GONE
            emptyView.visibility = android.view.View.VISIBLE
            return
        }
        grid.visibility = android.view.View.VISIBLE
        emptyView.visibility = android.view.View.GONE
        filtered.forEachIndexed { idx, app ->
            val params = GridLayout.LayoutParams(
                GridLayout.spec(idx / COLUMNS),
                GridLayout.spec(idx % COLUMNS, 1f),
            ).apply {
                width = 0
            }
            grid.addView(appTile(app), params)
        }
    }

    private data class LaunchApp(val label: CharSequence, val packageName: String, val activityName: String)

    private fun launchableApps(): List<LaunchApp> {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolve = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val self = packageName
        return resolve
            .asSequence()
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val act = info.activityInfo?.name ?: return@mapNotNull null
                if (pkg == self) return@mapNotNull null
                LaunchApp(info.loadLabel(pm), pkg, act)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.toString().lowercase() }
            .toList()
    }

    private fun appTile(app: LaunchApp): LinearLayout {
        val iconSize = dp(56)
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
            setOnClickListener { launchOnThisDisplay(app) }
        }
        val icon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            setImageDrawable(
                runCatching { packageManager.getApplicationIcon(app.packageName) }.getOrNull(),
            )
        }
        val label = TextView(this).apply {
            text = app.label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, 0)
        }
        tile.addView(icon)
        tile.addView(label)
        return tile
    }

    private fun launchOnThisDisplay(app: LaunchApp) {
        val displayId = windowManager.defaultDisplay.displayId
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName(app.packageName, app.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val opts = ActivityOptions.makeBasic().apply { launchDisplayId = displayId }
        runCatching { startActivity(intent, opts.toBundle()) }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    private companion object {
        const val COLUMNS = 5
    }
}
