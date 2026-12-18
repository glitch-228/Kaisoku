package org.koitharu.kotatsu.stats.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.viewModels
import androidx.core.content.FileProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.DialogErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.databinding.ActivityReadingRecapBinding
import org.koitharu.kotatsu.stats.domain.ReadingRecap
import org.koitharu.kotatsu.stats.domain.milestone
import java.io.File
import java.text.DateFormatSymbols
import java.util.Calendar

@AndroidEntryPoint
class ReadingRecapActivity : BaseActivity<ActivityReadingRecapBinding>() {
    private val model by viewModels<ReadingRecapViewModel>()
    private var sharing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ActivityReadingRecapBinding.inflate(layoutInflater))
        setTitle(R.string.reading_recap)
        setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
        model.year.observe(this) { viewBinding.buttonYear.text = it.toString() }
        model.isLoading.observe(this) { viewBinding.progress.isVisible = it }
        model.onError.observeEvent(this, DialogErrorObserver(viewBinding.root, null))
        model.recap.observe(this) { value ->
            viewBinding.buttonShare.isEnabled = value != null && !sharing
            viewBinding.cards.removeAllViews()
            if (value != null) render(value)
        }
        viewBinding.buttonYear.setOnClickListener {
            val current = Calendar.getInstance().get(Calendar.YEAR)
            val years = (current downTo model.firstYear.value).toList()
            MaterialAlertDialogBuilder(this).setTitle(R.string.reading_recap)
                .setSingleChoiceItems(years.map(Int::toString).toTypedArray(), years.indexOf(model.year.value)) { dialog, index ->
                    model.selectYear(years[index])
                    dialog.dismiss()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        viewBinding.buttonShare.setOnClickListener { share() }
    }

    override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        viewBinding.root.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
        return WindowInsetsCompat.CONSUMED
    }

    private fun summary(value: ReadingRecap) = getString(R.string.recap_summary, value.titles, value.pages,
        value.duration / 3_600_000)

    private fun render(value: ReadingRecap) {
        card("${value.year} · ${getString(R.string.reading_recap)}", summary(value))
        val preferences = getSharedPreferences("private_recap", MODE_PRIVATE)
        val enabled = preferences.getBoolean("milestones", false)
        viewBinding.cards.addView(com.google.android.material.materialswitch.MaterialSwitch(this).apply {
            setText(R.string.reading_goals)
            isChecked = enabled
            setOnCheckedChangeListener { _, checked ->
                preferences.edit().putBoolean("milestones", checked).apply()
                viewBinding.cards.removeAllViews()
                render(value)
            }
        })
        if (enabled) {
            val goals = listOf(
                R.string.milestone_hours to (value.duration / 3_600_000).milestone(1),
                R.string.milestone_pages to value.pages.milestone(100),
                R.string.milestone_titles to value.titles.toLong().milestone(1),
            )
            card(getString(R.string.reading_goals), goals.joinToString("\n") { (label, goal) ->
                getString(R.string.milestone_level, getString(label), goal.reached, goal.current, goal.next)
            })
        }
        if (value.titles == 0) card(getString(R.string.recap_empty), "")
        else {
            card(getString(R.string.recap_top_titles), value.topTitles.joinToString("\n\n") {
                getString(R.string.recap_title_time, it.title, it.duration / 60_000)
            })
            val names = DateFormatSymbols.getInstance().months
            card(getString(R.string.recap_months), value.monthlyDuration.mapIndexed { index, duration ->
                getString(R.string.recap_month_time, names[index], duration / 3_600_000)
            }.joinToString("\n"))
        }
        card(getString(R.string.recap_private_note), "")
    }

    private fun card(title: String, body: String) {
        val density = resources.displayMetrics.density
        val padding = (20 * density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(TextView(context).apply {
                text = title
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
            })
            if (body.isNotEmpty()) addView(TextView(context).apply {
                text = body
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                setPadding(0, (16 * density).toInt(), 0, 0)
            })
        }
        viewBinding.cards.addView(MaterialCardView(this).apply { addView(content) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (12 * density).toInt() })
    }

    private fun share() {
        val value = model.recap.value ?: return
        if (sharing) return
        sharing = true
        viewBinding.buttonShare.isEnabled = false
        lifecycleScope.launch {
            try {
                // Render a bounded summary card; a large-font/long-title full screen is never rasterized.
                val card = LinearLayout(this@ReadingRecapActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.rgb(28, 27, 31))
                    setPadding(64, 64, 64, 64)
                    listOf("Kaisoku · ${value.year}", summary(value),
                        getString(R.string.recap_top_titles),
                        value.topTitles.take(3).joinToString("\n") { it.title.take(100) }).forEach { label ->
                        addView(TextView(context).apply {
                            text = label
                            textSize = 20f
                            setTextColor(Color.WHITE)
                            maxLines = 5
                            setPadding(0, 0, 0, 24)
                        })
                    }
                }
                val width = 900
                card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.AT_MOST))
                card.layout(0, 0, width, card.measuredHeight)
                val bitmap = Bitmap.createBitmap(width, card.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                card.draw(Canvas(bitmap))
                val file = File(cacheDir, "reading-recap.png")
                try {
                    withContext(Dispatchers.IO) {
                        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    }
                } finally { bitmap.recycle() }
                val uri = FileProvider.getUriForFile(this@ReadingRecapActivity, "${BuildConfig.APPLICATION_ID}.files", file)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), getString(R.string.share)))
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                router.showErrorDialog(error)
            } finally {
                sharing = false
                viewBinding.buttonShare.isEnabled = model.recap.value != null
            }
        }
    }
}
