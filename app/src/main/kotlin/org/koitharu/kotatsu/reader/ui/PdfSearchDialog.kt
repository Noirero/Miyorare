package org.koitharu.kotatsu.reader.ui

import android.os.Build
import android.text.InputFilter
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.local.library.PdfBookSearch
import org.koitharu.kotatsu.local.library.PdfCursor
import org.koitharu.kotatsu.local.library.PdfMatch
import org.koitharu.kotatsu.local.library.pdfMatches
import org.koitharu.kotatsu.local.library.pdfPreviewText

internal fun pdfResultLabel(heading: String, snippet: String, term: String) = buildSpannedString {
    appendLine(heading)
    var from = 0
    for (index in pdfMatches(snippet, term, 0)) {
        append(snippet, from, index)
        from = index + term.length
        bold { append(snippet, index, from) }
    }
    append(snippet, from, snippet.length)
}

/** All query state belongs to this visible reader. Only explicit actions start a scan. */
internal class PdfSearchDialog(
    private val host: ReaderActivity,
    private val model: ReaderViewModel,
    private val navigate: (PdfMatch) -> Unit,
) {
    private var dialog: AlertDialog? = null
    private var work: Job? = null
    private var search: PdfBookSearch? = null
    private var query = ""
    private val hits = ArrayList<PdfMatch>()
    private var cursor: PdfCursor? = null
    private val prior = ArrayDeque<PdfCursor>()
    private var batchStart = PdfCursor()
    private var selected = -1
    private var hasText = false

    fun clear() {
        dialog?.dismiss()
        work?.cancel()
        search = null
        hits.clear()
        prior.clear()
        query = ""
        hasText = false
        selected = -1
        cursor = null
    }

    fun show() {
        if (Build.VERSION.SDK_INT < 35) {
            Toast.makeText(host, R.string.pdf_search_unsupported, Toast.LENGTH_LONG).show()
            return
        }
        if (dialog != null) return
        val input = EditText(host).apply {
            setSingleLine()
            hint = host.getString(R.string.pdf_search_hint)
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            filters = arrayOf(InputFilter.LengthFilter(256))
            setText(query)
            setSelection(length())
        }
        val status = android.widget.Button(host)
        val adapter = ArrayAdapter<CharSequence>(host, android.R.layout.simple_list_item_1)
        val list = ListView(host).apply { this.adapter = adapter }
        val body = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (resources.displayMetrics.density * 20).toInt()
            setPadding(inset, 0, inset, 0)
            addView(input)
            addView(status)
            addView(list, LinearLayout.LayoutParams(-1, (resources.displayMetrics.density * 260).toInt()))
        }
        val window = MaterialAlertDialogBuilder(host)
            .setTitle(R.string.pdf_search_book).setView(body)
            .setPositiveButton(R.string.search, null)
            .setNegativeButton(R.string.pdf_previous, null)
            .setNeutralButton(R.string.pdf_next, null)
            .show()
        dialog = window
        val previous = window.getButton(AlertDialog.BUTTON_NEGATIVE)
        val next = window.getButton(AlertDialog.BUTTON_NEUTRAL)
        val submit = window.getButton(AlertDialog.BUTTON_POSITIVE)

        fun render() {
            adapter.clear()
            val term = query.pdfPreviewText()
            adapter.addAll(hits.map { hit ->
                pdfResultLabel(host.getString(R.string.pdf_match, hit.title, hit.page + 1), hit.snippet, term)
            })
            previous.isEnabled = selected > 0 || prior.isNotEmpty()
            next.isEnabled = selected + 1 < hits.size || cursor != null
            status.isEnabled = cursor != null
            status.visibility = if (query.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
            status.text = when {
                query.isEmpty() -> ""
                cursor != null -> host.getString(R.string.pdf_more_results, hits.size)
                !hasText -> host.getString(R.string.pdf_no_text)
                hits.isEmpty() -> host.getString(R.string.pdf_no_results)
                else -> host.getString(R.string.pdf_match_count, hits.size)
            }
            if (selected in hits.indices) list.setSelection(selected)
        }

        fun start(block: suspend () -> Unit) {
            work?.cancel()
            work = host.lifecycleScope.launch {
                try {
                    block()
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    clear()
                    Toast.makeText(host, R.string.pdf_search_changed, Toast.LENGTH_LONG).show()
                }
            }
        }

        suspend fun open(index: Int) {
            val hit = hits.getOrNull(index) ?: return
            requireNotNull(search).validate(hit)
            if (window !== dialog) return
            selected = index
            navigate(hit)
            window.dismiss()
        }

        fun load(advance: Boolean, backwards: Boolean = false) {
            val initial = (if (backwards) prior.lastOrNull() else cursor) ?: return
            start {
                val source = search ?: model.pdfSearch().also { search = it }
                var position = initial
                while (true) {
                    status.text = host.getString(R.string.loading_)
                    status.isEnabled = false
                    val batch = source.read(query, position)
                    if (window !== dialog) return@start
                    hasText = hasText || batch.hasText
                    if (batch.matches.isEmpty() && batch.next != null) {
                        position = batch.next
                        continue
                    }
                    cursor = batch.next
                    if (batch.matches.isNotEmpty()) {
                        if (backwards) prior.removeLast()
                        else if (hits.isNotEmpty()) prior.addLast(batchStart)
                        batchStart = position
                        hits.clear()
                        hits.addAll(batch.matches)
                        selected = if (backwards) hits.lastIndex else -1
                    }
                    render()
                    if (advance && batch.matches.isNotEmpty()) open(if (backwards) hits.lastIndex else 0)
                    break
                }
            }
        }

        input.doAfterTextChanged {
            if (query.isNotEmpty() && it.toString().trim() != query) {
                work?.cancel()
                search = null
                hits.clear()
                prior.clear()
                cursor = null
                query = ""
                selected = -1
                hasText = false
                render()
            }
        }
        status.setOnClickListener { load(false) }
        submit.setOnClickListener {
            val term = input.text.toString().trim()
            if (term.isBlank()) return@setOnClickListener
            work?.cancel()
            prior.clear()
            query = term
            selected = -1
            hasText = false
            hits.clear()
            search = null
            cursor = PdfCursor()
            render()
            load(false)
        }
        input.setOnEditorActionListener { _, action, _ ->
            action == EditorInfo.IME_ACTION_SEARCH && submit.performClick()
        }
        list.setOnItemClickListener { _, _, index, _ -> start { open(index) } }
        previous.setOnClickListener {
            if (selected > 0) start { open(selected - 1) } else load(true, backwards = true)
        }
        next.setOnClickListener {
            if (selected + 1 < hits.size) start { open(selected + 1) } else load(true)
        }
        window.setOnDismissListener {
            work?.cancel()
            dialog = null
        }
        render()
    }
}
