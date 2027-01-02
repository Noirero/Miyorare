package org.koitharu.kotatsu.reader.ui.epub

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.Html
import android.text.Layout
import android.text.NoCopySpan
import android.text.Selection
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.SpannedString
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.AlignmentSpan
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.LineBackgroundSpan
import android.text.style.LineHeightSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UpdateAppearance
import android.text.style.URLSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.ContextThemeWrapper
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import androidx.core.net.toUri
import androidx.core.text.HtmlCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil3.ImageLoader
import coil3.request.ImageRequest
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.bookmarks.domain.BookmarksRepository
import org.koitharu.kotatsu.bookmarks.domain.epubHighlight
import org.koitharu.kotatsu.bookmarks.domain.epubHighlightUrl
import eu.kanade.tachiyomi.source.online.HttpSource
import org.koitharu.kotatsu.core.model.isNovelSource
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.ui.applyNormalFieldColors
import org.koitharu.kotatsu.core.ui.applyNormalInputColors
import org.koitharu.kotatsu.lnreader.model.LnMangaSource
import org.koitharu.kotatsu.mihon.model.MihonMangaSource
import org.koitharu.kotatsu.lnreader.model.absoluteUrl
import org.koitharu.kotatsu.core.fonts.AppFontHolder
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.util.ext.getDrawableOrThrow
import org.koitharu.kotatsu.core.util.ext.mangaSourceExtra
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.isNightMode
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.URI_SCHEME_ZIP
import org.koitharu.kotatsu.core.util.ext.isZipUri
import org.koitharu.kotatsu.local.data.LocalRoutingMangaRepository
import org.koitharu.kotatsu.local.data.input.EpubParser
import org.koitharu.kotatsu.local.library.LOCAL_LIBRARY_SCHEME
import org.koitharu.kotatsu.databinding.FragmentReaderEpubBinding
import org.koitharu.kotatsu.databinding.SheetEpubDictionaryBinding
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.core.model.getLocalizedTitle
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.reader.ui.epub.translation.DefaultNovelTranslationProviderResolver
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAutoTranslationPolicy
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelAutoTranslationMode
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslatedSegment
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationCoordinator
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationDialogController
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationDisplayMode
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationDisplaySegment as InlineTranslation
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationEngineKind
import org.koitharu.kotatsu.reader.ui.epub.translation.hasRequiredModel
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationOperationRequest
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationPriorityController
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationPageScope
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationScope
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationUsage
import org.koitharu.kotatsu.favourites.vault.PrivateFavouritesSecurityStore
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationProgress
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationProjection
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSecrets
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSelection
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSettings
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSheetState
import org.koitharu.kotatsu.reader.ui.epub.translation.NovelTranslationSnapshot
import org.koitharu.kotatsu.reader.ui.epub.translation.TranslationButtonState
import org.koitharu.kotatsu.reader.ui.ReaderActivity
import org.koitharu.kotatsu.reader.ui.epub.translation.translationFeedback
import org.koitharu.kotatsu.reader.ui.epub.translation.retrySeconds
import org.koitharu.kotatsu.reader.ui.tts.ReaderTts
import org.koitharu.kotatsu.reader.ui.pager.BaseReaderAdapter
import org.koitharu.kotatsu.reader.ui.pager.BaseReaderFragment
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import javax.inject.Inject
import kotlin.math.ceil
import com.google.android.material.R as materialR

/**
 * Native EPUB flow. Chapters are virtualized by RecyclerView in vertical mode and converted to a
 * flat, chapter-spanning ViewPager2 page list in paged mode. Both modes navigate with the same
 * chapter/character locator, so changing modes never reloads a chapter or loses the position.
 */
@AndroidEntryPoint
class EpubReaderFragment : BaseReaderFragment<FragmentReaderEpubBinding>() {

	@Inject
	lateinit var settings: AppSettings
	@Inject
	lateinit var bookmarksRepository: BookmarksRepository
	@Inject
	@BaseHttpClient
	lateinit var httpClient: OkHttpClient
	@Inject
	lateinit var imageLoader: ImageLoader

	@Inject
	lateinit var mangaRepositoryFactory: MangaRepository.Factory

	@Inject
	lateinit var tts: ReaderTts

	@Inject
	lateinit var epubBookSettingsStore: EpubBookSettingsStore

	@Inject lateinit var translationPrivacy: javax.inject.Provider<PrivateFavouritesSecurityStore>
	private val translationUsage by lazy {
		val security = translationPrivacy.get()
		NovelTranslationUsage(requireContext().applicationContext.noBackupFilesDir, viewModel.favouriteSpace) {
			!security.isConfigured
		}
	}

	private var chapters: List<NativeChapter> = emptyList()
    private var pdfChapterId: Long? = null
    private var warnedPage: Pair<Long, Int>? = null
	private val chapterDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val chapterDividerDecoration = object : RecyclerView.ItemDecoration() {
		override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
			chapterDividerPaint.strokeWidth = resources.displayMetrics.density
			for (index in 0 until parent.childCount) {
				val child = parent.getChildAt(index)
				if (parent.getChildAdapterPosition(child) !in 0 until chapters.lastIndex) continue
				val y = child.bottom + child.translationY
				canvas.drawLine(0f, y, parent.width.toFloat(), y, chapterDividerPaint)
			}
		}
	}
	private var chapterContent: ChapterContent? = null
	private var hasRenderedContent = false
	private val loadingChapters = HashSet<Int>()
	private val remoteChapterLoadMutex = Mutex()
	private var remoteCacheCenter = -1
	private var verticalView: RecyclerView? = null
	private var pagerView: ViewPager2? = null
	private var pages: List<NativePage> = emptyList()
	private var paginationKey: String? = null
	private var pageRange: IntRange? = null
	private var extendingPages = false
	private var lastLocator = Locator(0, 0)
	private var loading = false
	private var restoring = false
	private var progressScheduled = false
	private var progressPersistScheduled = false
	private var lastProgressPersistAt = 0L
	private val persistProgressRunnable = Runnable {
		progressPersistScheduled = false
		persistProgressNow()
	}
	private var renderGeneration = 0
	private var reflowLocator: Locator? = null
	private var colorAnimator: ValueAnimator? = null
	private var scrollTopClipPx = 0
	private var pagedTopBarClearancePx = 0
	private var highlights: List<Bookmark> = emptyList()
	private var highlightsJob: Job? = null
	private var highlightMangaId = 0L
	private var cachedCustomTypeface: Typeface? = null
	private var cachedCustomTypefaceStamp = Long.MIN_VALUE
	private var ttsHighlightHost: TextView? = null
	private var isTtsPickMode = false
	private var activeTextSelectionMode: ActionMode? = null
	private val ttsHighlightSpan = HighlightColorSpan(0)
	private val translationOriginals = ConcurrentHashMap<Long, Spanned>()
	private val inlineTranslations = ConcurrentHashMap<Long, List<InlineTranslation>>()
	private val pageTranslations = mutableMapOf<Long, List<InlineTranslation>>()
	private val rotatedTranslations by lazy { viewModel.rotatedTranslations }
	private val translationDisplayModes = ConcurrentHashMap<Long, NovelTranslationDisplayMode>()
	private var translationJob: Job? = null
	private var translationGeneration = 0
	private var translationStatusDialog: androidx.appcompat.app.AlertDialog? = null
	private var novelTranslationCoordinator: NovelTranslationCoordinator? = null
	private var translationPriorityController: NovelTranslationPriorityController? = null
	private var translationProgressiveChapterId = 0L
	private var translationProgressiveBaseItems: List<InlineTranslation>? = null
	private var translationProgressiveBaseMode: NovelTranslationDisplayMode? = null
	private var translationProgressiveRequestedMode: NovelTranslationDisplayMode? = null
	private val translationStagedSegments = LinkedHashMap<Int, InlineTranslation>()
	private var translationProgressivePublishScheduled = false
	private var translationProgressivePublishChapterId = 0L
	private var translationProgressivePublishChapterIndex = -1

	private var autoTranslationLastChapterId = 0L
	// Set only by real page selection (or first display), not by translation-triggered reflow.
	private var autoPageOpenedPending = true
	private var autoPageLastChapterId = 0L
	private val autoTranslatedChapterIds = ConcurrentHashMap.newKeySet<Long>()
	private val completedChapterTranslations = ConcurrentHashMap.newKeySet<Long>()
	private val chapterTranslationIdentities = ConcurrentHashMap<Long, String>()
	private var translationShowsProgressUi = false
	private var translationIsAutomatic = false
	private var autoTranslationInFlightChapterId = 0L
	private var bookSettings: EpubBookSettingsStore.BookSettings? = null
	private var bookSettingsJob: Job? = null
	private var bookSettingsMangaId = 0L

	private val rebuildRunnable = Runnable {
		val locator = reflowLocator
		reflowLocator = null
		if (chapters.isNotEmpty()) refreshReader(locator ?: currentLocator())
	}
	private val translationProgressivePublishRunnable = Runnable {
		translationProgressivePublishScheduled = false
		val chapterId = translationProgressivePublishChapterId
		val chapterIndex = translationProgressivePublishChapterIndex
		val mode = translationProgressiveRequestedMode
		if (chapterId > 0L && chapterId == translationProgressiveChapterId && mode != null) {
			val chapter = chapters.getOrNull(chapterIndex)
			if (chapter?.id == chapterId) {
				val anchor = currentLocator().clamped()
				if (anchor.chapter == chapterIndex) {
					publishStagedTranslationsNear(chapter, chapterIndex, mode, anchor)
				}
			}
		}
	}

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?) =
		FragmentReaderEpubBinding.inflate(inflater, container, false)

	override fun onViewBindingCreated(binding: FragmentReaderEpubBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		binding.root.post(::updateTopClearances)
		binding.readerContainer.isTouchLocked = viewModel.isTouchLocked.value
		viewModel.isTouchLocked.observe(viewLifecycleOwner) { locked ->
			binding.readerContainer.isTouchLocked = locked
			if (locked) {
				isTtsPickMode = false
				activeTextSelectionMode?.finish()
				// Cancel text gestures already in flight, without rebinding text or changing the locator.
				val recycler = verticalView ?: (pagerView?.getChildAt(0) as? RecyclerView)
				if (recycler != null) {
					for (i in 0 until recycler.childCount) {
						(recycler.textAt(i) as? EpubSelectableTextView)?.cancelTouchInteraction()
					}
				}
			}
		}
		settings.observeAsFlow(AppSettings.KEY_EPUB_THEME) { epubTheme }
			.observe(viewLifecycleOwner) {
				animateColors()
				refreshHighlightColors()
			}
		settings.observeAsFlow(AppSettings.KEY_EPUB_CUSTOM_BACKGROUND_COLOR) { epubCustomBackgroundColor }
			.observe(viewLifecycleOwner) { if (activeTheme == EPUB_THEME_CUSTOM) animateColors() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_CUSTOM_TEXT_COLOR) { epubCustomTextColor }
			.observe(viewLifecycleOwner) { if (activeTheme == EPUB_THEME_CUSTOM) animateColors() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_CUSTOM_HIGHLIGHT_COLOR) { epubCustomHighlightColor }
			.observe(viewLifecycleOwner) { if (activeTheme == EPUB_THEME_CUSTOM) refreshHighlightColors() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_FONT_SIZE) { epubFontSize }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_FONT_FAMILY) { epubFontFamily }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_FONT_WEIGHT) { epubFontWeight }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_CUSTOM_FONT_REVISION) { epubCustomFontRevision }
			.observe(viewLifecycleOwner) {
				if (bookSettings?.enabled != true) {
					cachedCustomTypeface = null
					cachedCustomTypefaceStamp = Long.MIN_VALUE
					if (activeFontFamily == EPUB_FONT_CUSTOM) scheduleReflow()
				}
			}
		settings.observeAsFlow(AppSettings.KEY_EPUB_LINE_HEIGHT) { epubLineHeight }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_PARAGRAPH_SPACING) { epubParagraphSpacing }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_HORIZONTAL_PADDING) { epubHorizontalPadding }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_VERTICAL_PADDING) { epubVerticalPadding }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_TEXT_ALIGN) { epubTextAlign }
			.observe(viewLifecycleOwner) { refreshAlignment() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_PUBLISHER_STYLE) { isEpubPublisherStyleEnabled }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_BIONIC_READING) { isEpubBionicReadingEnabled }
			.observe(viewLifecycleOwner) { scheduleReflow() }
		settings.observeAsFlow(AppSettings.KEY_EPUB_READING_MODE) { epubReadingMode }
			.observe(viewLifecycleOwner) {
				binding.root.requestApplyInsets()
				switchReadingMode()
			}
		tts.position.observe(viewLifecycleOwner) { onTtsPositionChanged(it) }
		tts.chapterFinished.observe(viewLifecycleOwner) { onTtsChapterFinished(it) }
	}

	/** Starts speaking the current chapter from wherever the reader is right now. */
	fun startTts() {
		val locator = currentLocator().clamped()
		startTtsAt(locator.chapter, locator.offset)
	}

	/** While the TTS panel is open, a tap picks the paragraph to read from. */
	fun setTtsPickMode(value: Boolean) {
		isTtsPickMode = value && !viewModel.isTouchLocked.value
	}

	private fun startTtsAt(chapter: Int, offset: Int) {
		loadChapterForTts(chapter) { text ->
			tts.setChapter(chapter, text)
			tts.play(paragraphStart(text, offset))
		}
	}

	private fun startTtsAtTap(textView: TextView, event: MotionEvent) {
		val location = textView.tag as? TextLocation ?: return
		val offset = offsetAt(textView, event) ?: return
		val chapter = chapters.getOrNull(location.chapter) ?: return
		val sourceOffset = displayToSourceOffset(chapter.id, location.baseOffset + offset)
		startTtsAt(location.chapter, sourceOffset)
	}

	private fun onTtsChapterFinished(chapter: Int) {
		val next = chapter + 1
		if (next > chapters.lastIndex) {
			return
		}
		loadChapterForTts(next) { text ->
			goTo(Locator(next, 0), smooth = true)
			tts.setChapter(next, text)
			tts.play(0)
		}
	}

	private fun loadChapterForTts(index: Int, onLoaded: (String) -> Unit) {
		if (chapters.getOrNull(index) == null) return
		viewLifecycleOwner.lifecycleScope.launch {
			val text = withContext(Dispatchers.IO) {
				if (ensureChapterLoadedForDisplay(index)) chapters.getOrNull(index)?.let { sourceText(it).toString() } else null
			}
			if (!text.isNullOrEmpty()) onLoaded(text)
		}
	}

	private fun onTtsPositionChanged(position: ReaderTts.Position?) {
		(ttsHighlightHost?.text as? Spannable)?.removeSpan(ttsHighlightSpan)
		ttsHighlightHost = null
		if (position == null) return
		if (bringTtsPositionIntoView(position)) {
			applyTtsHighlight(position)
		} else {
			viewBinding?.root?.post { applyTtsHighlight(position) }
		}
	}

	private fun bringTtsPositionIntoView(position: ReaderTts.Position): Boolean {
		val pager = pagerView ?: return true
		val target = pages.indexOfFirst {
			it.chapter == position.chapter && position.start in it.start until it.end
		}
		if (target < 0) {
			goTo(Locator(position.chapter, position.start), smooth = true)
			return false
		}
		if (target == pager.currentItem) return true
		pager.setCurrentItem(target, isAnimationEnabled())
		return false
	}

	private fun applyTtsHighlight(position: ReaderTts.Position) {
		ttsHighlightSpan.color = highlightColor
		val chapter = chapters.getOrNull(position.chapter) ?: return
		val displayStart = sourceToDisplayOffset(chapter.id, position.start, afterBoundary = true)
		val displayEnd = sourceToDisplayOffset(chapter.id, position.end)
		val host = textViewAt(position.chapter, position.start) ?: return
		val location = host.tag as? TextLocation ?: return
		val spannable = host.text as? Spannable ?: return
		val start = (displayStart - location.baseOffset).coerceIn(0, spannable.length)
		val end = (displayEnd - location.baseOffset).coerceIn(start, spannable.length)
		if (start != end) {
			spannable.setSpan(ttsHighlightSpan, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			ttsHighlightHost = host
		}
		followTtsLine(host, start)
	}

	private fun textViewAt(chapter: Int, offset: Int): TextView? {
		val recycler = verticalView ?: (pagerView?.getChildAt(0) as? RecyclerView) ?: return null
		val visiblePage = pagerView?.currentItem
		val nativeChapter = chapters.getOrNull(chapter) ?: return null
		val displayOffset = sourceToDisplayOffset(nativeChapter.id, offset, afterBoundary = true)
		for (index in 0 until recycler.childCount) {
			val textView = recycler.textAt(index) ?: continue
			if (visiblePage != null && recycler.getChildAdapterPosition(recycler.getChildAt(index)) != visiblePage) continue
			val location = textView.tag as? TextLocation ?: continue
			if (location.chapter == chapter && displayOffset - location.baseOffset in 0 until textView.text.length) return textView
		}
		return null
	}

	private fun followTtsLine(host: TextView, offsetInView: Int) {
		val layout = host.layout ?: return
		val line = layout.getLineForOffset(offsetInView)
		val top = host.top + host.paddingTop + layout.getLineTop(line)
		val bottom = host.top + host.paddingTop + layout.getLineBottom(line)
		(host.parent as? NovelPageScrollView)?.let {
			if (top < it.scrollY || bottom > it.scrollY + it.height) it.smoothScrollTo(0, top)
			return
		}
		val recycler = verticalView ?: return
		val visibleTop = recycler.paddingTop
		val visibleBottom = recycler.height - recycler.paddingBottom
		if (top >= visibleTop && bottom <= visibleBottom) return
		recycler.smoothScrollBy(0, top - visibleTop - (visibleBottom - visibleTop) / 3)
	}

	private fun paragraphStart(text: String, offset: Int): Int {
		val at = offset.coerceIn(0, text.length - 1)
		return text.lastIndexOf('\n', at).let { if (it < 0) 0 else it + 1 }
	}

	fun showTranslationDialog() {
        if (pdfChapterId != null) return
		if (chapters.isEmpty()) return
		val chapter = chapters.getOrNull(currentLocator().chapter) ?: return
		val mangaId = bookSettingsMangaId.takeIf { it > 0L } ?: viewModel.getMangaOrNull()?.id
		NovelTranslationDialogController(
			fragment = this,
			httpClient = httpClient,
			state = translationSheetState(chapter),
			chapterSource = { sourceText(chapter).toString() },
			usage = translationUsage,
			mangaId = mangaId,
			pagedReader = pagerView != null,
			onRestoreOriginal = ::restoreOriginalTranslation,
			onShowTranslation = ::showCachedTranslation,
			onAutoTranslateChanged = { enabled ->
				if (translationIsAutomatic) cancelActiveTranslation(incrementGeneration = true)
				if (enabled) {
					autoTranslationLastChapterId = 0L
					autoPageOpenedPending = true
					maybeAutoTranslateCurrentChapter(currentLocator().chapter)
				}
			},
			onDirectTapChanged = { (activity as? ReaderActivity)?.refreshTranslationLabel() },
			onTranslate = { translateCurrentChapter(it) },
		).show()
	}

	private fun translationCoordinator(): NovelTranslationCoordinator =
		novelTranslationCoordinator ?: NovelTranslationCoordinator(
			providerResolver = DefaultNovelTranslationProviderResolver(
				usage = translationUsage,
				httpClient = httpClient,
				settings = NovelTranslationSettings(requireContext().applicationContext, viewModel.favouriteSpace),
				secrets = NovelTranslationSecrets(requireContext().applicationContext),
			),
		).also { novelTranslationCoordinator = it }

	private fun buttonState(state: TranslationButtonState, message: String? = null) {
		(activity as? ReaderActivity)?.updateTranslationButton(this, state, message)
	}

	internal fun translateFromButton() {
		if (!isResumed || pdfChapterId != null || translationJob?.isActive == true) return
		if (chapters.isEmpty()) {
			buttonState(TranslationButtonState.FAILED, getString(R.string.novel_translation_page_not_ready))
			return
		}
		val settings = NovelTranslationSettings(requireContext(), viewModel.favouriteSpace)
		val selection = settings.manualSelection()
		val error = when {
			!settings.validLanguagePair() -> R.string.novel_translation_invalid_pair
			!isTranslationProviderReady(selection) -> R.string.novel_translation_ai_setup_required
			else -> null
		}
		if (error != null) {
			buttonState(TranslationButtonState.FAILED, getString(R.string.translation_button_setup, getString(error)))
			return
		}
		translateCurrentChapter(selection, direct = true)
	}

	private fun translateCurrentChapter(selection: NovelTranslationSelection, direct: Boolean = false) {
		if (!translationIsAutomatic && translationJob?.isActive == true) return
		translateChapter(currentLocator().clamped(), selection, automatic = false, direct = direct)
	}

	private fun maybeAutoTranslateCurrentChapter(chapterIndex: Int) {
        if (pdfChapterId != null) return
		val readerActive = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
		if (!isAdded || translationJob?.isActive == true) return
		val mangaId = bookSettingsMangaId.takeIf { it > 0L } ?: viewModel.getMangaOrNull()?.id ?: return
		val settings = NovelTranslationSettings(requireContext().applicationContext, viewModel.favouriteSpace)
		val chapter = chapters.getOrNull(chapterIndex) ?: return
		val selection = settings.currentSelection()
		val mode = settings.autoTranslateMode(mangaId, selection)
		val eligible = when (mode) {
			NovelAutoTranslationMode.OFF -> false
			NovelAutoTranslationMode.CHAPTER -> NovelAutoTranslationPolicy.shouldStart(
				enabled = true,
				readerActive = readerActive,
				chapterReady = chapter.content != null,
				hasTranslation = completedChapterTranslations.contains(chapter.id) &&
					chapterTranslationIdentities[chapter.id] == translationIdentity(selection),
				translationInFlight = translationJob?.isActive == true,
				chapterId = chapter.id,
				lastAttemptedChapterId = autoTranslationLastChapterId,
			)
			NovelAutoTranslationMode.PAGE -> NovelAutoTranslationPolicy.shouldStartPage(
				enabled = true,
				readerActive = readerActive,
				chapterReady = chapter.content != null,
				pagedReader = isPagedMode && pagerView != null,
				pageOpened = autoPageOpenedPending,
				translationInFlight = translationJob?.isActive == true,
			)
		}
		if (!eligible) return
		if (!isTranslationProviderReady(selection)) {
			settings.setAutoTranslateEnabled(mangaId, false)
			Toast.makeText(requireContext(), R.string.novel_translation_auto_disabled_config, Toast.LENGTH_LONG).show()
			return
		}
		val current = currentLocator().clamped()
		val locator = if (current.chapter == chapterIndex) current else Locator(chapterIndex, 0)
		if (mode == NovelAutoTranslationMode.PAGE) {
			if (pagedTranslationVisibleRange(locator) == null) return
			autoPageOpenedPending = false
			autoPageLastChapterId = chapter.id
		} else {
			autoTranslationLastChapterId = chapter.id
		}
		translateChapter(locator, selection.copy(
			scope = if (mode == NovelAutoTranslationMode.PAGE) NovelTranslationScope.PAGE else NovelTranslationScope.CHAPTER,
		), automatic = true)
	}

	private fun isTranslationProviderReady(selection: NovelTranslationSelection): Boolean {
		if (selection.engine != NovelTranslationEngineKind.AI) return true
		val config = selection.aiConfiguration ?: return false
		val secrets = NovelTranslationSecrets(requireContext().applicationContext)
		return config.hasRequiredModel() && secrets.get(config) != null
	}

	private fun translationIdentity(selection: NovelTranslationSelection): String {
		val providerIdentity = if (selection.engine == NovelTranslationEngineKind.AI) {
			selection.aiConfiguration.toString()
		} else "miyorare-online"
		return listOf(
			selection.engine.id,
			providerIdentity,
			selection.sourceLanguage,
			selection.targetLanguage,
			selection.style.id,
			selection.contextAware.toString(),
		).joinToString(separator = "\u0000")
	}

	private fun translateChapter(locator: Locator, selection: NovelTranslationSelection, automatic: Boolean, direct: Boolean = false) {
		fun unavailable() {
			if (direct) buttonState(TranslationButtonState.FAILED, getString(R.string.novel_translation_page_not_ready))
			else Toast.makeText(requireContext(), R.string.novel_translation_page_not_ready, Toast.LENGTH_SHORT).show()
		}
		val chapter = chapters.getOrNull(locator.chapter) ?: return unavailable()
		val original = SpannedString(sourceText(chapter))
		if (direct && original.isBlank()) return unavailable()
		val selectionIdentity = translationIdentity(selection)
		val sameIdentity = chapterTranslationIdentities[chapter.id] == selectionIdentity
		val visibleOnly = selection.scope == NovelTranslationScope.PAGE
		val sourceRange = if (visibleOnly) {
			val visible = pagedTranslationVisibleRange(locator) ?: scrollTranslationVisibleRange(locator)
			if (visible == null) return unavailable()
			if (pagerView != null) visible else NovelTranslationPageScope.expandToWordBoundaries(original, visible)
		} else null
		// Drop any in-flight progressive projection before deciding what is still missing.
		cancelActiveTranslation(incrementGeneration = true)
		val baseItemsBeforeStart = if (sameIdentity) inlineTranslations[chapter.id].orEmpty() else emptyList()
		val requestRanges = if (visibleOnly) {
			val range = sourceRange ?: return unavailable()
			NovelTranslationPageScope.uncovered(
				range,
				baseItemsBeforeStart.map { it.start until it.end },
			)
		} else listOf(0 until original.length)
		if (visibleOnly && requestRanges.isEmpty()) {
			// Already translated source offsets: no provider request and no reflow loop.
			if (!automatic) showCachedTranslation(selection.displayMode)
			else if (translationDisplayMode(chapter.id) != selection.displayMode && !inlineTranslations[chapter.id].isNullOrEmpty()) {
				applyTranslationProjection(chapter, selection.displayMode)
				refreshTranslation(locator.chapter, locator)
			}
			if (direct) buttonState(TranslationButtonState.DONE)
			return
		}
		// A page may start inside the translated tail of the preceding paragraph.
		// Anchor the newly requested text, not that older page-start projection.
		val translatedTextAnchor = if (visibleOnly) {
			Locator(
				locator.chapter,
				NovelTranslationPageScope.readingAnchor(original, requestRanges, sourceRange?.first ?: locator.offset),
			)
		} else locator
		translationOriginals.putIfAbsent(chapter.id, original)
		val baseItems = inlineTranslations[chapter.id]?.toList()
		val baseMode = translationDisplayModes[chapter.id]
		translationIsAutomatic = automatic
		autoTranslationInFlightChapterId = if (automatic) chapter.id else 0L
		translationProgressiveChapterId = chapter.id
		translationProgressiveBaseItems = baseItems
		translationProgressiveBaseMode = baseMode
		translationProgressiveRequestedMode = selection.displayMode
		translationStagedSegments.clear()
		val priorityController = if (visibleOnly) null else NovelTranslationPriorityController(translationVisibleRange(locator, original.length))
		translationPriorityController = priorityController
		val generation = ++translationGeneration
		val coordinator = translationCoordinator()
		if (direct) {
			buttonState(TranslationButtonState.WORKING)
		} else if (!automatic) {
			setChapterLoading(true)
			showTranslationStatusDialog(
				generation = generation,
				titleRes = R.string.epub_translate_current_chapter,
				message = getString(
					R.string.epub_translate_online_connecting,
					selection.sourceLanguage.uppercase(),
					selection.targetLanguage.uppercase(),
				),
			)
		}
		translationJob = viewLifecycleOwner.lifecycleScope.launch {
			val translated = runCatching {
				if (!visibleOnly && selection.engine == NovelTranslationEngineKind.AI) {
					selection.aiConfiguration?.let { config ->
						val low = withContext(Dispatchers.IO) { translationUsage.read(config)?.low == true }
						val warning = when {
							translationUsage.quota(config)?.low == true -> R.string.translation_provider_low
							low -> R.string.translation_estimate_low
							else -> null
						}
						if (warning != null) Toast.makeText(requireContext(), warning, Toast.LENGTH_LONG).show()
					}
				}
				withContext(Dispatchers.IO) {
					val results = ArrayList<InlineTranslation>()
					for (range in requestRanges) {
						val requestStart = range.first
						val requestEnd = range.last + 1
						val operation = coordinator.translate(
							request = NovelTranslationOperationRequest(
								text = original.subSequence(requestStart, requestEnd),
								selection = selection,
								beforeContext = if (visibleOnly && selection.contextAware) {
									original.subSequence((requestStart - 600).coerceAtLeast(0), requestStart).toString()
								} else "",
								afterContext = if (visibleOnly && selection.contextAware) {
									original.subSequence(requestEnd, (requestEnd + 600).coerceAtMost(original.length)).toString()
								} else "",
								priorityController = priorityController,
							),
							onSegmentTranslated = { segment, _, _ ->
								// For page scope, publish once at completion: progressive reflows would
								// move the page while the reader is still awaiting the same request.
								if (!visibleOnly && segment.translatedText.isNotBlank()) {
									val source = segment.source.copy(
										start = segment.source.start + requestStart,
										end = segment.source.end + requestStart,
									)
									withContext(Dispatchers.Main) {
										if (generation == translationGeneration && isAdded && chapter.id == translationProgressiveChapterId &&
											(sameIdentity || baseItems.isNullOrEmpty())
										) {
											stageProgressiveTranslationSegment(
												chapter, locator.chapter, selection.displayMode, segment.copy(source = source),
											)
										}
									}
								}
							},
							onProgress = { progress ->
								if (!automatic && !direct) {
									withContext(Dispatchers.Main) {
										if (generation == translationGeneration && isAdded) {
											val status = if (selection.engine == NovelTranslationEngineKind.AI &&
												progress is NovelTranslationProgress.WaitingToRetry && progress.failure.statusCode == 429
											) {
												getString(R.string.novel_translation_retry_wait, progress.delayMillis.retrySeconds())
											} else {
												getString(
													R.string.epub_translate_translating_progress,
													progress.completedSegments,
													progress.totalSegments,
												)
											}
											updateTranslationStatus(status)
										}
									}
								}
							},
						)
						results += operation.segments
							.filter { it.translatedText.isNotBlank() }
							.map {
								InlineTranslation(
									it.source.start + requestStart,
									it.source.end + requestStart,
									it.translatedText,
								)
							}
					}
					results
				}
			}.getOrElse { error ->
				if (generation == translationGeneration && isAdded) {
					rollbackProgressiveTranslation(chapter.id)
					if (automatic) releaseUntranslatedAutoSource(chapter.id)
					finishTranslationUi()
					if (direct) {
						buttonState(TranslationButtonState.FAILED, error.translationFeedback().text(requireContext()))
						return@launch
					}
					val detail = if (selection.engine == NovelTranslationEngineKind.AI) {
						error.translationFeedback().text(requireContext())
					} else error.localizedMessage?.takeIf { it.isNotBlank() }
					Toast.makeText(
						requireContext(),
						detail ?: getString(if (automatic) R.string.novel_translation_auto_failed else R.string.epub_translate_failed),
						Toast.LENGTH_LONG,
					).show()
					if (automatic) continueAutoTranslationFromCurrent(locator.chapter, selection.scope)
				}
				return@launch
			}
			if (!isAdded || generation != translationGeneration) return@launch
			if (direct && translated.isEmpty()) {
				rollbackProgressiveTranslation(chapter.id)
				finishTranslationUi()
				buttonState(TranslationButtonState.FAILED, getString(R.string.translation_button_failed_retry))
				return@launch
			}
			finishTranslationUi()
			val items = if (visibleOnly && sameIdentity) {
				baseItems.orEmpty().plus(translated).sortedBy { it.start }
			} else translated
			// Capture the live location while the old display mapping is still valid.
			val current = currentLocator().clamped()
			inlineTranslations[chapter.id] = items
			chapterTranslationIdentities[chapter.id] = selectionIdentity
			if (!visibleOnly) completedChapterTranslations += chapter.id
			else if (!sameIdentity) completedChapterTranslations.remove(chapter.id)
			if (automatic) autoTranslatedChapterIds += chapter.id
			// A result can arrive after a page turn or a chapter jump.
			val stillOnRequestedPage = visibleOnly && sourceRange != null &&
				NovelTranslationPageScope.isSameReadingViewport(
					locator.chapter, current.chapter, sourceRange.first, current.offset,
				)
			val restoreAt = if (stillOnRequestedPage) {
				translatedTextAnchor
			} else current
			applyTranslationProjection(chapter, selection.displayMode)
			refreshTranslation(locator.chapter, restoreAt)
			if (automatic) continueAutoTranslationFromCurrent(locator.chapter, selection.scope)
			else if (direct) buttonState(TranslationButtonState.DONE)
			else Toast.makeText(requireContext(), R.string.epub_translate_inline_done, Toast.LENGTH_SHORT).show()
		}
	}

	private fun stageProgressiveTranslationSegment(
		chapter: NativeChapter,
		chapterIndex: Int,
		mode: NovelTranslationDisplayMode,
		segment: NovelTranslatedSegment,
	) {
		translationStagedSegments[segment.source.start] = InlineTranslation(
			start = segment.source.start,
			end = segment.source.end,
			translatedText = segment.translatedText,
		)
		val anchor = currentLocator().clamped()
		if (anchor.chapter == chapterIndex) scheduleProgressiveTranslationPublish(chapter, chapterIndex, mode)
	}

	private fun scheduleProgressiveTranslationPublish(
		chapter: NativeChapter,
		chapterIndex: Int,
		mode: NovelTranslationDisplayMode,
	) {
		val root = viewBinding?.root ?: return
		translationProgressiveRequestedMode = mode
		translationProgressivePublishChapterId = chapter.id
		translationProgressivePublishChapterIndex = chapterIndex
		if (translationProgressivePublishScheduled) return
		translationProgressivePublishScheduled = true
		root.postDelayed(translationProgressivePublishRunnable, TRANSLATION_PROGRESSIVE_REFRESH_MS)
	}

	private fun publishStagedTranslationsNear(
		chapter: NativeChapter,
		chapterIndex: Int,
		mode: NovelTranslationDisplayMode,
		anchor: Locator,
	) {
		if (anchor.chapter != chapterIndex || translationStagedSegments.isEmpty()) return
		val visible = translationVisibleRange(anchor, sourceTextLength(chapter))
		val publish = translationStagedSegments.values.filter { it.start <= visible.last && it.end > visible.first }
		if (publish.isEmpty()) return
		val starts = publish.mapTo(HashSet()) { it.start }
		val updated = inlineTranslations[chapter.id].orEmpty()
			.filterNot { existing -> publish.any { it.start < existing.end && it.end > existing.start } }
			.plus(publish)
			.sortedBy { it.start }
		inlineTranslations[chapter.id] = updated
		starts.forEach(translationStagedSegments::remove)
		applyTranslationProjection(chapter, mode)
		refreshTranslation(chapterIndex, anchor)
		dismissTranslationProgressUi()
	}

	private fun translationVisibleRange(locator: Locator, sourceLength: Int): IntRange {
		if (sourceLength <= 0) return 0..0
		val exact = pagedTranslationVisibleRange(locator) ?: scrollTranslationVisibleRange(locator)
		if (exact != null) return expandTranslationVisibleRange(exact.first, exact.last, sourceLength)
		return expandTranslationVisibleRange(locator.offset, locator.offset, sourceLength)
	}

	private fun pagedTranslationVisibleRange(locator: Locator): IntRange? {
		val pager = pagerView ?: return null
		val page = pages.getOrNull(pager.currentItem) ?: return null
		if (page.chapter != locator.chapter) return null
		return (page.start until page.end).takeUnless { it.isEmpty() }
	}

	private fun scrollTranslationVisibleRange(locator: Locator): IntRange? {
		val recycler = verticalView ?: return null
		val manager = recycler.layoutManager as? LinearLayoutManager ?: return null
		val child = manager.findViewByPosition(locator.chapter) as? TextView ?: return null
		val layout = child.layout ?: return null
		if (layout.height <= 0 || child.height <= 0) return null
		val topY = (recycler.paddingTop - child.top).coerceIn(0, layout.height - 1)
		val bottomY = (recycler.height - recycler.paddingBottom - child.top - 1).coerceIn(topY, layout.height - 1)
		val displayStart = layout.getLineStart(layout.getLineForVertical(topY))
		val displayEnd = layout.getLineEnd(layout.getLineForVertical(bottomY))
		val chapter = chapters.getOrNull(locator.chapter) ?: return null
		val sourceStart = displayToSourceOffset(chapter.id, displayStart)
		val sourceEndExclusive = displayToSourceOffset(chapter.id, displayEnd).coerceAtLeast(sourceStart + 1)
		return sourceStart..(sourceEndExclusive - 1)
	}

	private fun expandTranslationVisibleRange(start: Int, endInclusive: Int, sourceLength: Int): IntRange {
		val safeStart = start.coerceIn(0, sourceLength - 1)
		val safeEnd = endInclusive.coerceIn(safeStart, sourceLength - 1)
		return (safeStart - TRANSLATION_VISIBLE_BEHIND_CHARS).coerceAtLeast(0)..
			(safeEnd + TRANSLATION_VISIBLE_AHEAD_CHARS).coerceAtMost(sourceLength - 1)
	}

	private fun rollbackProgressiveTranslation(chapterId: Long) {
		if (chapterId <= 0L || chapterId != translationProgressiveChapterId) return
		val chapterIndex = chapters.indexOfFirst { it.id == chapterId }
		val anchor = currentLocator().clamped()
		val baseItems = translationProgressiveBaseItems
		if (baseItems.isNullOrEmpty()) inlineTranslations.remove(chapterId) else inlineTranslations[chapterId] = baseItems
		val baseMode = translationProgressiveBaseMode
		if (baseMode == null) translationDisplayModes.remove(chapterId) else translationDisplayModes[chapterId] = baseMode
		chapters.getOrNull(chapterIndex)?.let { chapter ->
			applyTranslationProjection(
				chapter,
				baseMode ?: if (baseItems.isNullOrEmpty()) NovelTranslationDisplayMode.ORIGINAL else NovelTranslationDisplayMode.BILINGUAL,
			)
		}
		clearProgressiveTranslationState()
		if (chapterIndex >= 0) refreshTranslation(chapterIndex, anchor)
	}

	private fun clearProgressiveTranslationState() {
		viewBinding?.root?.removeCallbacks(translationProgressivePublishRunnable)
		translationPriorityController = null
		translationProgressiveChapterId = 0L
		translationProgressiveBaseItems = null
		translationProgressiveBaseMode = null
		translationProgressiveRequestedMode = null
		translationStagedSegments.clear()
		translationProgressivePublishScheduled = false
		translationProgressivePublishChapterId = 0L
		translationProgressivePublishChapterIndex = -1
	}

	private fun continueAutoTranslationFromCurrent(completedChapter: Int, scope: NovelTranslationScope) {
		if (!isAdded || chapters.isEmpty()) return
		val current = currentLocator().clamped()
		// The next user-opened page may have been queued while the previous page was in flight.
		if (current.chapter != completedChapter || (scope == NovelTranslationScope.PAGE && autoPageOpenedPending)) {
			maybeAutoTranslateCurrentChapter(current.chapter)
		}
	}

	private fun showInlineTranslationDialog(selection: SelectedText, paragraph: Boolean) {
		if (!selection.sourceMapped) return
		val chapter = chapters.getOrNull(selection.chapter) ?: return
		NovelTranslationDialogController(
			fragment = this,
			httpClient = httpClient,
			state = translationSheetState(chapter),
			onRestoreOriginal = ::restoreOriginalTranslation,
			usage = translationUsage,
			onShowTranslation = ::showCachedTranslation,
			onTranslate = { translateInlineRange(selection, paragraph, it) },
		).show()
	}

	private fun translateInlineRange(
		selection: SelectedText,
		paragraph: Boolean,
		translationSelection: NovelTranslationSelection,
	) {
		val chapter = chapters.getOrNull(selection.chapter) ?: return
		val original = sourceText(chapter)
		val selectionIdentity = translationIdentity(translationSelection)
		val bounds = if (paragraph) {
			paragraphBounds(original, selection.start, selection.end)
		} else {
			selection.start.coerceIn(0, original.length) to selection.end.coerceIn(0, original.length)
		}
		val start = bounds.first
		val end = bounds.second.coerceAtLeast(start)
		if (start >= end) return
		val requestText = original.subSequence(start, end).toString().trim()
		if (requestText.isBlank()) return
		translationOriginals.putIfAbsent(chapter.id, SpannedString(original))
		cancelActiveTranslation(incrementGeneration = false)
		val generation = ++translationGeneration
		val coordinator = translationCoordinator()
		val titleRes = if (paragraph) R.string.epub_translate_paragraph else R.string.epub_translate_selection
		val progressRes = if (paragraph) R.string.epub_translate_translating_paragraph else R.string.epub_translate_translating_selection
		setChapterLoading(true)
		showTranslationStatusDialog(generation, titleRes, getString(progressRes))
		translationJob = viewLifecycleOwner.lifecycleScope.launch {
			val translated = runCatching {
				withContext(Dispatchers.IO) {
					coordinator.translate(
						NovelTranslationOperationRequest(
							text = requestText,
							selection = translationSelection,
							beforeContext = if (translationSelection.contextAware) {
								original.subSequence((start - 600).coerceAtLeast(0), start).toString()
							} else "",
							afterContext = if (translationSelection.contextAware) {
								original.subSequence(end, (end + 600).coerceAtMost(original.length)).toString()
							} else "",
						),
					).translatedText
				}
			}.getOrElse { error ->
				if (generation == translationGeneration && isAdded) {
					finishTranslationUi()
					val detail = if (translationSelection.engine == NovelTranslationEngineKind.AI) {
						error.translationFeedback().text(requireContext())
					} else error.localizedMessage?.takeIf { it.isNotBlank() }
					Toast.makeText(requireContext(), detail ?: getString(R.string.epub_translate_failed), Toast.LENGTH_LONG).show()
				}
				return@launch
			}
			if (!isAdded || generation != translationGeneration) return@launch
			finishTranslationUi()
			val prior = if (chapterTranslationIdentities[chapter.id] == selectionIdentity) {
				inlineTranslations[chapter.id].orEmpty()
			} else emptyList()
			val items = prior.filterNot { it.start < end && it.end > start }
				.plus(InlineTranslation(start, end, translated))
				.sortedBy { it.start }
			val anchor = currentLocator()
			inlineTranslations[chapter.id] = items
			chapterTranslationIdentities[chapter.id] = selectionIdentity
			// Replacing an overlapping chapter segment can invalidate complete-chapter coverage.
			completedChapterTranslations.remove(chapter.id)
			applyTranslationProjection(chapter, translationSelection.displayMode)
			refreshTranslation(selection.chapter, anchor)
			Toast.makeText(requireContext(), R.string.epub_translate_inline_done, Toast.LENGTH_SHORT).show()
		}
	}

	private fun showTranslationStatusDialog(generation: Int, titleRes: Int, message: String) {
		translationShowsProgressUi = true
		translationStatusDialog?.dismiss()
		translationStatusDialog = MaterialAlertDialogBuilder(requireContext())
			.setTitle(titleRes)
			.setMessage(message)
			.setNegativeButton(android.R.string.cancel) { _, _ -> if (generation == translationGeneration) cancelActiveTranslation(true) }
			.setCancelable(false)
			.show()
	}

	private fun updateTranslationStatus(message: String) { translationStatusDialog?.setMessage(message) }

	private fun dismissTranslationProgressUi() {
		if (translationShowsProgressUi) setChapterLoading(false)
		translationShowsProgressUi = false
		translationStatusDialog?.dismiss()
		translationStatusDialog = null
	}

	private fun finishTranslationUi() {
		dismissTranslationProgressUi()
		translationIsAutomatic = false
		autoTranslationInFlightChapterId = 0L
		translationJob = null
		clearProgressiveTranslationState()
	}

	private fun cancelActiveTranslation(incrementGeneration: Boolean) {
		if (translationJob != null) buttonState(TranslationButtonState.IDLE)
		val abandonedAutoChapterId = if (translationIsAutomatic) autoTranslationInFlightChapterId else 0L
		val progressiveChapterId = translationProgressiveChapterId
		if (incrementGeneration) translationGeneration++
		translationJob?.cancel()
		translationJob = null
		rollbackProgressiveTranslation(progressiveChapterId)
		finishTranslationUi()
		releaseUntranslatedAutoSource(abandonedAutoChapterId)
	}

	private fun releaseUntranslatedAutoSource(chapterId: Long) {
		if (chapterId <= 0L || !inlineTranslations[chapterId].isNullOrEmpty()) return
		translationOriginals.remove(chapterId)
		autoTranslatedChapterIds.remove(chapterId)
	}

	private fun restoreOriginalTranslation() {
		val locator = currentLocator()
		val chapter = chapters.getOrNull(locator.chapter) ?: return
		if (translationOriginals[chapter.id] == null || translationDisplayMode(chapter.id) == NovelTranslationDisplayMode.ORIGINAL) {
			Toast.makeText(requireContext(), R.string.epub_translate_already_original, Toast.LENGTH_SHORT).show()
			return
		}
		cancelActiveTranslation(incrementGeneration = true)
		applyTranslationProjection(chapter, NovelTranslationDisplayMode.ORIGINAL)
		refreshTranslation(locator.chapter, locator)
	}

	private fun showCachedTranslation(mode: NovelTranslationDisplayMode) {
		val locator = currentLocator()
		val chapter = chapters.getOrNull(locator.chapter) ?: return
		if (translationOriginals[chapter.id] == null || inlineTranslations[chapter.id].isNullOrEmpty()) return
		cancelActiveTranslation(incrementGeneration = true)
		applyTranslationProjection(chapter, mode)
		refreshTranslation(locator.chapter, locator)
	}

	private fun translationSheetState(chapter: NativeChapter): NovelTranslationSheetState {
		val hasStableCachedTranslation = if (chapter.id == translationProgressiveChapterId) {
			!translationProgressiveBaseItems.isNullOrEmpty()
		} else {
			!inlineTranslations[chapter.id].isNullOrEmpty()
		}
		return NovelTranslationSheetState(
			displayMode = translationDisplayMode(chapter.id),
			hasCachedTranslation = hasStableCachedTranslation,
		)
	}

	private fun translationDisplayMode(chapterId: Long): NovelTranslationDisplayMode =
		if (inlineTranslations[chapterId].isNullOrEmpty()) NovelTranslationDisplayMode.ORIGINAL
		else translationDisplayModes[chapterId] ?: NovelTranslationDisplayMode.BILINGUAL

	private fun refreshTranslation(chapterIndex: Int, anchor: Locator) {
		if (pagerView != null) {
			// Rebind only. Rebuilding the pager would select a page and report a reading event.
			val pager = pagerView ?: return
			pager.post { if (pagerView === pager) notifyPagedChapterChanged(chapterIndex) }
		} else if (verticalView != null) {
			verticalView?.adapter?.notifyItemChanged(chapterIndex)
			if (anchor.chapter == chapterIndex) positionVertical(anchor, reportProgress = false)
		}
	}

	private fun applyTranslationProjection(chapter: NativeChapter, mode: NovelTranslationDisplayMode) {
		val original = sourceText(chapter)
		val cached = inlineTranslations[chapter.id].orEmpty()
		pageTranslations.remove(chapter.id)
		val items = if (isPagedMode && cached.isNotEmpty()) {
			val ends = pages.filter { chapters.getOrNull(it.chapter) === chapter }.map { it.end }
			NovelTranslationProjection.forPages(cached, ends).also { pageTranslations[chapter.id] = it }
		} else cached
		val effectiveMode = if (items.isEmpty()) NovelTranslationDisplayMode.ORIGINAL else mode
		translationDisplayModes[chapter.id] = effectiveMode
		chapter.content = when (effectiveMode) {
			NovelTranslationDisplayMode.ORIGINAL -> SpannedString(original)
			NovelTranslationDisplayMode.BILINGUAL -> buildInlineTranslatedSpanned(original, items)
			NovelTranslationDisplayMode.TRANSLATED_ONLY -> buildTranslatedOnlySpanned(original, items)
		}
	}

	private fun projectLoadedChapters(range: IntRange) {
		for (index in range) {
			val chapter = chapters[index]
			if (inlineTranslations.containsKey(chapter.id)) {
				applyTranslationProjection(chapter, translationDisplayMode(chapter.id))
			}
		}
	}

	private fun paragraphBounds(text: CharSequence, selectionStart: Int, selectionEnd: Int): Pair<Int, Int> {
		val plain = text.toString()
		if (plain.isEmpty()) return 0 to 0
		val anchorStart = selectionStart.coerceIn(0, plain.length)
		val anchorEnd = selectionEnd.coerceIn(anchorStart, plain.length)
		val previousDouble = plain.lastIndexOf("\n\n", (anchorStart - 1).coerceAtLeast(0))
		var start = if (previousDouble >= 0) previousDouble + 2 else {
			plain.lastIndexOf('\n', (anchorStart - 1).coerceAtLeast(0)).let { if (it >= 0) it + 1 else 0 }
		}
		val nextDouble = plain.indexOf("\n\n", anchorEnd)
		var end = if (nextDouble >= 0) nextDouble else {
			plain.indexOf('\n', anchorEnd).takeIf { it >= 0 } ?: plain.length
		}
		while (start < end && plain[start].isWhitespace()) start++
		while (end > start && plain[end - 1].isWhitespace()) end--
		return start to end
	}

	private fun buildInlineTranslatedSpanned(original: Spanned, translations: List<InlineTranslation>): Spanned {
		if (translations.isEmpty()) return SpannedString(original)
		val output = SpannableStringBuilder(original)
		translations.sortedBy { it.start }.asReversed().forEach { item ->
			val insertAt = item.end.coerceIn(0, original.length)
			val block = inlineTranslationBlock(item)
			output.insert(insertAt, block)
			val end = insertAt + block.length
			// Bilingual styling is applied at render-time, using the active Reader palette.
		}
		return SpannedString(output)
	}

	private fun buildTranslatedOnlySpanned(original: Spanned, translations: List<InlineTranslation>): Spanned {
		if (translations.isEmpty()) return SpannedString(original)
		val output = SpannableStringBuilder(original)
		translations.sortedBy { it.start }.asReversed().forEach { item ->
			val start = item.start.coerceIn(0, original.length)
			val end = item.end.coerceIn(start, original.length)
			output.replace(start, end, item.translatedText)
		}
		return SpannedString(output)
	}

	private fun inlineTranslationBlock(item: InlineTranslation): String =
		"\n${item.translatedText.trim()}\n"

	private fun translationDisplaySegments(chapterId: Long): List<InlineTranslation> =
		pageTranslations[chapterId] ?: inlineTranslations[chapterId].orEmpty()

	private fun sourceText(chapter: NativeChapter): Spanned =
		translationOriginals[chapter.id] ?: chapter.text

	private fun sourceTextLength(chapter: NativeChapter): Int =
		sourceText(chapter).length

	private fun sourceToDisplayOffset(chapterId: Long, sourceOffset: Int, afterBoundary: Boolean = false): Int {
		val sourceLength = translationOriginals[chapterId]?.length ?: return sourceOffset.coerceAtLeast(0)
		return NovelTranslationProjection.sourceToDisplayOffset(
			sourceLength = sourceLength,
			segments = translationDisplaySegments(chapterId),
			mode = translationDisplayMode(chapterId),
			sourceOffset = sourceOffset,
			afterBoundary = afterBoundary,
		)
	}

	private fun sourceRangeToDisplaySegments(chapterId: Long, sourceStart: Int, sourceEnd: Int): List<Pair<Int, Int>> {
		val sourceLength = translationOriginals[chapterId]?.length
		if (sourceLength == null) return if (sourceStart < sourceEnd) listOf(sourceStart.coerceAtLeast(0) to sourceEnd.coerceAtLeast(sourceStart)) else emptyList()
		return NovelTranslationProjection.sourceRangeToDisplaySegments(
			sourceLength = sourceLength,
			segments = translationDisplaySegments(chapterId),
			mode = translationDisplayMode(chapterId),
			sourceStart = sourceStart,
			sourceEnd = sourceEnd,
		)
	}

	private fun displayToSourceOffset(chapterId: Long, displayOffset: Int): Int {
		val sourceLength = translationOriginals[chapterId]?.length ?: return displayOffset.coerceAtLeast(0)
		return NovelTranslationProjection.displayToSourceOffset(
			sourceLength = sourceLength,
			segments = translationDisplaySegments(chapterId),
			mode = translationDisplayMode(chapterId),
			displayOffset = displayOffset,
		)
	}

	private fun displayRangeTouchesInlineTranslation(chapterId: Long, displayStart: Int, displayEnd: Int): Boolean {
		val sourceLength = translationOriginals[chapterId]?.length ?: return false
		return NovelTranslationProjection.displayRangeTouchesUnmappedTranslation(
			sourceLength = sourceLength,
			segments = translationDisplaySegments(chapterId),
			mode = translationDisplayMode(chapterId),
			displayStart = displayStart,
			displayEnd = displayEnd,
		)
	}

	override fun onResume() {
		super.onResume()
		// The initial page may have rendered while STARTED, before auto-translation was eligible.
		viewBinding?.root?.post {
			if (isAdded && chapters.isNotEmpty()) maybeAutoTranslateCurrentChapter(currentLocator().clamped().chapter)
		}
	}

	override fun onDestroyView() {
		if (activity?.isChangingConfigurations == true && pdfChapterId == null) {
			for ((id, original) in translationOriginals) {
				val pending = id == translationProgressiveChapterId
				val items = if (pending) translationProgressiveBaseItems else inlineTranslations[id]
				if (items.isNullOrEmpty()) continue
				val mode = if (pending) translationProgressiveBaseMode else translationDisplayMode(id)
				rotatedTranslations[bookSettingsMangaId to id] = NovelTranslationSnapshot(
					source = original.toString(),
					items = items,
					mode = mode ?: NovelTranslationDisplayMode.BILINGUAL,
					identity = chapterTranslationIdentities[id] ?: continue,
					complete = id in completedChapterTranslations,
					automatic = id in autoTranslatedChapterIds,
				)
			}
		}
		activeTextSelectionMode?.finish()
		activeTextSelectionMode = null
		activity?.window?.let { window ->
			val attributes = window.attributes
			attributes.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
			window.attributes = attributes
		}
		ttsHighlightHost = null
		viewBinding?.root?.removeCallbacks(rebuildRunnable)
		viewBinding?.root?.removeCallbacks(persistProgressRunnable)
		progressPersistScheduled = false
		highlightsJob?.cancel()
		highlightsJob = null
		highlights = emptyList()
		highlightMangaId = 0L
		colorAnimator?.cancel()
		colorAnimator = null
		translationGeneration++
		buttonState(TranslationButtonState.IDLE)
		translationJob?.cancel()
		translationJob = null
		translationStatusDialog?.dismiss()
		translationStatusDialog = null
		novelTranslationCoordinator = null
		clearProgressiveTranslationState()
		autoTranslationLastChapterId = 0L
		autoPageOpenedPending = true
		autoPageLastChapterId = 0L
		autoTranslatedChapterIds.clear()
		completedChapterTranslations.clear()
		chapterTranslationIdentities.clear()
		translationShowsProgressUi = false
		translationIsAutomatic = false
		autoTranslationInFlightChapterId = 0L
		translationOriginals.clear()
		pageTranslations.clear()
		inlineTranslations.clear()
		translationDisplayModes.clear()
		bookSettingsJob?.cancel()
		bookSettingsJob = null
		bookSettings = null
		bookSettingsMangaId = 0L
		cachedCustomTypeface = null
		cachedCustomTypefaceStamp = Long.MIN_VALUE
		verticalView = null
		pagerView = null
		pages = emptyList()
		paginationKey = null
		pageRange = null
		reflowLocator = null
		loadingChapters.clear()
		remoteCacheCenter = -1
		runCatching { chapterContent?.close() }
		chapterContent = null
        pdfChapterId = null
        warnedPage = null
		hasRenderedContent = false
		chapters = emptyList()
		super.onDestroyView()
	}

	override fun onCreateAdapter(): BaseReaderAdapter<*>? = null

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val density = resources.displayMetrics.density
		val scrollClearance = activity?.findViewById<View>(R.id.infoBar)?.height?.takeIf { it > 0 }
			?: (SCROLL_INFO_BAR_HEIGHT_DP * density).toInt()
		updateScrollTopClearance(scrollClearance)
		v.updatePadding(0, 0, 0, 0)
		v.post(::updateTopClearances)
		return insets
	}

	private fun updateTopClearances() {
		val density = resources.displayMetrics.density
		activity?.findViewById<View>(R.id.infoBar)?.height?.takeIf { it > 0 }?.let(::updateScrollTopClearance)
		val topBarBottom = activity?.findViewById<View>(R.id.appbar_top)?.bottom ?: 0
		val clearance = topBarBottom.takeIf { it > 0 } ?: (PAGED_TOP_BAR_FALLBACK_DP * density).toInt()
		if (clearance != pagedTopBarClearancePx) {
			pagedTopBarClearancePx = clearance
			if (isPagedMode && pagerView != null) scheduleReflow()
		}
	}

	private fun updateScrollTopClearance(height: Int) {
		if (height == scrollTopClipPx) return
		val recycler = verticalView
		val manager = recycler?.layoutManager as? LinearLayoutManager
		val first = manager?.findFirstVisibleItemPosition()?.takeIf { it >= 0 }
		val childTop = first?.let(manager::findViewByPosition)?.top
		scrollTopClipPx = height
		recycler?.setPadding(0, height, 0, 0)
		if (first != null && childTop != null) manager.scrollToPositionWithOffset(first, childTop - height)
	}

	override suspend fun onPagesChanged(pages: List<ReaderPage>, pendingState: ReaderState?) {
		val manga = viewModel.getMangaOrNull() ?: return
		attachBookSettings(manga.id)
		val state = pendingState ?: viewModel.getCurrentState() ?: return
		val pdf = viewModel.pdfRoute.value
        if (pdf != null) {
            if (!pdf.text || pdf.chapterId != state.chapterId || pages.none { it.chapterId == state.chapterId }) return
            if (pdfChapterId != state.chapterId) {
                hasRenderedContent = false
                pdfChapterId = state.chapterId
                paginationKey = null
                warnedPage = null
                remoteCacheCenter = -1
                renderGeneration++
                chapterContent?.close()
                chapterContent = PdfContent(pdf.url)
                chapters = pages.filter { it.chapterId == state.chapterId }.map { page ->
                    NativeChapter(state.chapterId, (page.index + 1).toString(), page.index.toString())
                }
            }
        } else {
            observeHighlights(manga)
        }
		val mangaChapters = manga.chapters.orEmpty()
		if (mangaChapters.isEmpty()) return
		setChapterLoading(true)
		try {
			if (chapters.isEmpty() && !loading) {
				loading = true
				try {
					val prepared = withContext(Dispatchers.IO) { prepareBook(manga, mangaChapters) }
					hasRenderedContent = false
					chapters = prepared.chapters
					chapterContent = prepared.content
				} finally {
					loading = false
				}
			}
			if (chapters.isEmpty()) return
			val chapter = if (pdf != null) state.page.coerceIn(chapters.indices)
            else chapters.indexOfFirst { it.id == state.chapterId }.takeIf { it >= 0 } ?: return
			withContext(Dispatchers.IO) {
				if (isRemoteContent) {
					ensureChapterLoadedForDisplay(chapter)
				} else {
					ensureChaptersLoadedBackground(chapter.preloadRange())
				}
			}
			if (chapters[chapter].content == null) {
				android.widget.Toast.makeText(requireContext(), R.string.error_corrupted_file, android.widget.Toast.LENGTH_LONG).show()
				return
			}
			if (pagerView == null && isPagedMode && !inlineTranslations[state.chapterId].isNullOrEmpty()) {
				autoPageLastChapterId = state.chapterId
				autoPageOpenedPending = false
			}
			val offset = ReaderState.decodeEpubOffset(state.scroll)
				?: (sourceTextLength(chapters[chapter]).toLong() * state.scroll.coerceIn(0, 1000) / 1000).toInt()
			renderMode(Locator(chapter, offset), state.page.takeIf { isPagedMode && pdf == null && state.scroll >= 0 })
			hasRenderedContent = true
		} finally {
			setChapterLoading(false)
		}
	}

	private fun setChapterLoading(value: Boolean) { viewBinding?.loadingIndicator?.isVisible = value }

	private fun attachBookSettings(mangaId: Long) {
		if (bookSettingsMangaId == mangaId && bookSettings != null) return
		bookSettingsMangaId = mangaId
		// Resolve the activity-scoped map on the main thread, before chapter loading starts.
		rotatedTranslations.keys.removeAll { it.first != mangaId }
		bookSettings = epubBookSettingsStore.forBook(mangaId)
		tts.attachBook(mangaId)
		bookSettingsJob?.cancel()
		bookSettingsJob = viewLifecycleOwner.lifecycleScope.launch {
			epubBookSettingsStore.observeReader(mangaId).collect {
				if (bookSettingsMangaId != mangaId) return@collect
				cachedCustomTypeface = null
				cachedCustomTypefaceStamp = Long.MIN_VALUE
				viewBinding?.root?.requestApplyInsets()
				applyScreenBrightness()
				animateColors()
				refreshHighlightColors()
				switchReadingMode()
			}
		}
	}

	private fun applyScreenBrightness() {
		val brightness = bookSettings?.screenBrightness ?: settings.epubScreenBrightness
		activity?.window?.let { window ->
			val attributes = window.attributes
			attributes.screenBrightness = if (brightness <= 0) {
				WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
			} else {
				(brightness / 100f).coerceIn(0.05f, 1f)
			}
			window.attributes = attributes
		}
	}

	private fun observeHighlights(manga: Manga) {
		if (highlightMangaId == manga.id) return
		highlightMangaId = manga.id
		highlightsJob?.cancel()
		highlightsJob = viewLifecycleOwner.lifecycleScope.launch {
			bookmarksRepository.observeBookmarks(manga, viewModel.bookmarkAccess).collect { bookmarks ->
				highlights = bookmarks.filter { it.epubHighlight != null }
				verticalView?.adapter?.notifyDataSetChanged()
				pagerView?.adapter?.notifyDataSetChanged()
			}
		}
	}

	private fun prepareBook(manga: Manga, source: List<MangaChapter>): PreparedBook {
		val items = source.map { chapter -> NativeChapter(chapter.id, chapter.getLocalizedTitle(resources), chapter.url) }
		val archives = HashMap<File, ZipFile>()
		try {
			items.mapNotNull { it.url.toUri().takeIf { u -> u.isZipUri() }?.let { u -> File(u.schemeSpecificPart) } }
				.distinct().forEach { archives[it] = ZipFile(it) }
		} catch (error: Throwable) {
			archives.values.forEach(ZipFile::close)
			throw error
		}
		val repository = if (manga.source.isNovelSource || manga.url.toUri().scheme == LOCAL_LIBRARY_SCHEME) {
			mangaRepositoryFactory.create(manga.source)
		} else null
		return PreparedBook(items, HybridContentSource(archives, repository, source))
	}

	private val isRemoteContent: Boolean get() = pdfChapterId != null || (chapterContent as? HybridContentSource)?.hasRemote == true

    private inner class PdfContent(private val chapterUrl: String) : ChapterContent {
        override fun loadHtml(url: String): String = runBlocking {
            viewModel.pdfText(chapterUrl, url.toInt()).orEmpty()
        }
        override fun imageData(chapterUrl: String, source: String): Any? = null
        override fun resolveExternalLink(chapterUrl: String, href: String): String? = null
        override fun close() = Unit
    }

	private suspend fun ensureChaptersLoadedBackground(range: IntRange) {
		for (index in range) {
			currentCoroutineContext().ensureActive()
			ensureChapterLoadedBackground(index)
		}
	}

	private suspend fun ensureChapterLoadedBackground(index: Int): Boolean = if (isRemoteContent) {
		remoteChapterLoadMutex.withLock { ensureChapterLoaded(index) }
	} else {
		ensureChapterLoaded(index)
	}

	private suspend fun ensureChapterLoadedForDisplay(index: Int): Boolean {
		if (ensureChapterLoadedBackground(index)) return true
		if (!isRemoteContent) return false
		delay(REMOTE_RETRY_DELAY_MS)
		return ensureChapterLoadedBackground(index)
	}

	private fun ensureChapterLoaded(index: Int): Boolean {
		val chapter = chapters.getOrNull(index) ?: return false
		if (chapter.content != null) return true
		synchronized(chapter) {
			if (chapter.content != null) return true
			val raw = runCatching { chapterContent?.loadHtml(chapter.url) }.getOrNull()
			if (pdfChapterId != null) {
                chapter.needsOriginal = raw.isNullOrBlank()
                chapter.content = SpannedString(raw?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.pdf_unsafe_page))
                return true
            }
            if (raw.isNullOrBlank()) return false
			val parsed = runCatching { parseChapter(chapter, raw) }.getOrNull() ?: return false
			chapter.readingUnits = estimateReadingUnits(parsed)
			val snapshot = rotatedTranslations.remove(bookSettingsMangaId to chapter.id)
			if (snapshot != null && snapshot.source.contentEquals(parsed)) {
				translationOriginals[chapter.id] = parsed
				inlineTranslations[chapter.id] = snapshot.items
				translationDisplayModes[chapter.id] = snapshot.mode
				chapterTranslationIdentities[chapter.id] = snapshot.identity
				if (snapshot.complete) completedChapterTranslations += chapter.id
				if (snapshot.automatic) autoTranslatedChapterIds += chapter.id
				// Paged layout will project again using the new source page ends.
				chapter.content = when (snapshot.mode) {
					NovelTranslationDisplayMode.ORIGINAL -> parsed
					NovelTranslationDisplayMode.BILINGUAL -> buildInlineTranslatedSpanned(parsed, snapshot.items)
					NovelTranslationDisplayMode.TRANSLATED_ONLY -> buildTranslatedOnlySpanned(parsed, snapshot.items)
				}
			} else chapter.content = parsed
			return true
		}
	}

	fun showContents() {
		if (chapters.isEmpty()) return
		val locator = currentLocator().clamped()
		val entries = buildList {
			chapters.forEachIndexed { index, chapter ->
				if (chapter.sections.isEmpty()) add(ContentsEntry(chapter.title, index, 0))
				else chapter.sections.forEach { section -> add(ContentsEntry(section.first, index, section.second)) }
			}
		}
		val selected = entries.indexOfLast { it.chapter == locator.chapter && it.offset <= locator.offset }
		com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.smart_local_contents)
			.setSingleChoiceItems(entries.map { it.title }.toTypedArray(), selected) { dialog, which ->
				dialog.dismiss()
				val target = entries[which]
				viewLifecycleOwner.lifecycleScope.launch {
					setChapterLoading(true)
					try {
						val ready = withContext(Dispatchers.IO) { ensureChapterLoadedForDisplay(target.chapter) }
						if (ready) {
							val destination = Locator(target.chapter, target.offset)
							if (hasRenderedContent) goTo(destination) else renderMode(destination)
							hasRenderedContent = true
						}
						else android.widget.Toast.makeText(requireContext(), R.string.error, android.widget.Toast.LENGTH_LONG).show()
					} finally { setChapterLoading(false) }
				}
			}
			.setNeutralButton(R.string.bookmarks) { _, _ -> router.showChapterPagesSheet(org.koitharu.kotatsu.details.ui.pager.ChaptersPagesSheet.TAB_BOOKMARKS) }
			.setPositiveButton(R.string.chapters) { _, _ -> router.showChapterPagesSheet(org.koitharu.kotatsu.details.ui.pager.ChaptersPagesSheet.TAB_CHAPTERS) }
			.setNegativeButton(R.string.close, null).show()
	}

	private data class ContentsEntry(val title: String, val chapter: Int, val offset: Int)

	private fun parseChapter(chapter: NativeChapter, raw: String): Spanned {
		val document = Jsoup.parse(raw)
		document.select("script,style,noscript").remove()
		document.select("svg").forEach { svg ->
			val image = svg.selectFirst("image") ?: return@forEach
			val source = image.attr("href").ifBlank { image.attr("xlink:href") }
			if (source.isNotBlank()) svg.replaceWith(image.clone().tagName("img").attr("src", source))
		}
		val titles = mutableMapOf<String, String>()
		document.select("miyorare-section").forEachIndexed { index, marker ->
			val tag = "miyorare-section-$index"
			titles[tag] = marker.attr("data-title")
			marker.tagName(tag)
		}
		val offsets = mutableListOf<Pair<String, Int>>()
		val html = HtmlCompat.fromHtml(
			document.body().html(), HtmlCompat.FROM_HTML_MODE_LEGACY,
			Html.ImageGetter { source -> loadEpubImage(chapter, source) },
			Html.TagHandler { opening, tag, output, _ ->
				if (opening) titles[tag]?.let { title -> offsets += title to output.length }
			},
		)
		val trimmedStart = html.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
		val parsed = SpannableString(html.trimmed())
		chapter.sections = mapEpubContentsOffsets(offsets, trimmedStart, parsed.length)

		if (chapter.url.toUri().scheme == LOCAL_LIBRARY_SCHEME) {
			if (parsed.isBlank()) throw org.koitharu.kotatsu.core.exceptions.NoDataReceivedException(chapter.url)
		}
		return SpannedString(parsed).takeIf { it.isNotEmpty() } ?: EMPTY_CHAPTER_TEXT
	}

	private fun loadEpubImage(chapter: NativeChapter, source: String): Drawable? = runCatching {
		val data = chapterContent?.imageData(chapter.url, source) ?: return null
		val metrics = resources.displayMetrics
		val maxWidth = (metrics.widthPixels - 2 * effectiveHorizontalPadding * metrics.density).toInt().coerceAtLeast(1)
		val maxHeight = (metrics.heightPixels * MAX_IMAGE_HEIGHT_FRACTION).toInt().coerceAtLeast(1)
		val drawable = (data as? ByteArray)?.let { decodeEmbeddedImage(it, maxWidth, maxHeight) } ?: runBlocking {
			imageLoader.execute(
				ImageRequest.Builder(requireContext())
					.data(data)
					.mangaSourceExtra(viewModel.getMangaOrNull()?.source)
					.build(),
			).getDrawableOrThrow()
		}
		val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: return null
		val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: return null
		val scale = minOf(1f, maxWidth / width.toFloat(), maxHeight / height.toFloat())
		drawable.setBounds(0, 0, (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
		drawable
	}.getOrNull()

	private fun decodeEmbeddedImage(data: ByteArray, targetWidth: Int, targetHeight: Int): Drawable? {
		val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
		BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
		val width = bounds.outWidth
		val height = bounds.outHeight
		if (width <= 0 || height <= 0) return null
		var sample = 1
		while (width / sample > targetWidth * 2 || height / sample > targetHeight * 2) sample *= 2
		val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
		return BitmapDrawable(resources, bitmap)
	}

	private fun Spanned.trimmed(): CharSequence {
		var start = 0
		var end = length
		while (start < end && this[start].isWhitespace()) start++
		while (end > start && this[end - 1].isWhitespace()) end--
		return subSequence(start, end)
	}

	private fun Int.preloadRange(): IntRange =
		(this - PRELOAD_RADIUS).coerceAtLeast(0)..(this + PRELOAD_RADIUS).coerceAtMost(chapters.lastIndex)

	private fun preloadAround(center: Int) {
		val targets = if (isRemoteContent) center..center else center.preloadRange()
		targets.forEach { index ->
			if (chapters[index].content != null || !loadingChapters.add(index)) return@forEach
			viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
				var loaded = false
				try {
					loaded = ensureChapterLoadedForDisplay(index)
				} finally {
					withContext(NonCancellable + Dispatchers.Main) {
						loadingChapters.remove(index)
						if (loaded) verticalView?.adapter?.notifyItemChanged(index)
					}
				}
			}
		}
	}

	private fun loadPagedChapter(index: Int) {
		if (chapters.getOrNull(index)?.content != null || !loadingChapters.add(index)) return
		viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
			var loaded = false
			try {
				loaded = ensureChapterLoadedForDisplay(index)
			} finally {
				withContext(NonCancellable + Dispatchers.Main) {
					loadingChapters.remove(index)
					if (loaded) notifyPagedChapterChanged(index)
				}
			}
		}
	}

	private fun notifyPagedChapterChanged(chapterIndex: Int) {
		val first = pages.indexOfFirst { it.chapter == chapterIndex }
		if (first < 0) return
		val count = pages.count { it.chapter == chapterIndex }
		if (count > 0) pagerView?.adapter?.notifyItemRangeChanged(first, count)
	}

	private fun trimAutoTranslationState(center: Int) {
		if (autoTranslatedChapterIds.isEmpty()) return
		val idsToRelease = autoTranslatedChapterIds.filter { chapterId ->
			val index = chapters.indexOfFirst { it.id == chapterId }
			index < 0 || !NovelAutoTranslationPolicy.shouldRetainProjection(
				chapterIndex = index,
				currentIndex = center,
				radius = AUTO_TRANSLATION_MEMORY_RADIUS,
			)
		}
		idsToRelease.forEach { chapterId ->
			val chapter = chapters.firstOrNull { it.id == chapterId }
			val original = translationOriginals.remove(chapterId)
			inlineTranslations.remove(chapterId)
			pageTranslations.remove(chapterId)
			translationDisplayModes.remove(chapterId)
			autoTranslatedChapterIds.remove(chapterId)
			completedChapterTranslations.remove(chapterId)
			chapterTranslationIdentities.remove(chapterId)
			if (chapter != null && original != null) chapter.content = original
		}
	}

	private fun trimRemoteChapterCache(center: Int) {
		if (!isRemoteContent || center == remoteCacheCenter || chapters.isEmpty()) return
		remoteCacheCenter = center
		val keep = (center - REMOTE_CONTENT_CACHE_RADIUS).coerceAtLeast(0)..
			(center + REMOTE_CONTENT_CACHE_RADIUS).coerceAtMost(chapters.lastIndex)
		chapters.forEachIndexed { index, chapter ->
			if (index !in keep && !translationOriginals.containsKey(chapter.id)) chapter.content = null
		}
	}

	private fun scheduleReflow() {
		if (chapters.isEmpty()) return
		val root = viewBinding?.root ?: return
		if (reflowLocator == null) reflowLocator = currentLocator()
		root.removeCallbacks(rebuildRunnable)
		refreshVisibleStyles()
		root.postDelayed(rebuildRunnable, REPAGINATE_DELAY_MS)
	}

	private fun refreshVisibleStyles() {
		viewBinding?.readerContainer?.setBackgroundColor(backgroundColor)
		verticalView?.apply { setBackgroundColor(backgroundColor); adapter?.notifyDataSetChanged() }
		pagerView?.adapter?.notifyDataSetChanged()
	}

	private fun animateColors() {
		val container = viewBinding?.readerContainer ?: return
		val targetBackground = backgroundColor
		val targetForeground = foregroundColor
		val startBackground = (container.background as? ColorDrawable)?.color ?: targetBackground
		val startForeground = firstVisibleTextView()?.currentTextColor ?: targetForeground
		colorAnimator?.cancel()
		colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
			duration = COLOR_ANIMATION_MS
			addUpdateListener { animator ->
				val fraction = animator.animatedFraction
				applyVisibleColors(
					ColorUtils.blendARGB(startBackground, targetBackground, fraction),
					ColorUtils.blendARGB(startForeground, targetForeground, fraction),
				)
			}
			start()
		}
	}

	private fun applyVisibleColors(background: Int, foreground: Int) {
		chapterDividerPaint.color = foreground
		viewBinding?.root?.setBackgroundColor(background)
		viewBinding?.readerContainer?.setBackgroundColor(background)
		fun recolor(recycler: RecyclerView?) {
			recycler?.setBackgroundColor(background)
			if (recycler != null) for (index in 0 until recycler.childCount) {
				recycler.textAt(index)?.apply {
					setBackgroundColor(background)
					setTextColor(foreground)
					(parent as? NovelPageScrollView)?.applyColors(foreground, background)
				}
			}
		}
		recolor(verticalView)
		verticalView?.invalidateItemDecorations()
		recolor(pagerView?.getChildAt(0) as? RecyclerView)
	}

	private fun RecyclerView.textAt(index: Int): TextView? =
		(getChildAt(index)?.let { getChildViewHolder(it) } as? TextHolder)?.text

	private fun firstVisibleTextView(): TextView? =
		verticalView?.textAt(0) ?: (pagerView?.getChildAt(0) as? RecyclerView)?.textAt(0)

	private fun refreshHighlightColors() {
		fun recolor(recycler: RecyclerView?) {
			if (recycler != null) for (index in 0 until recycler.childCount) {
				val textView = recycler.textAt(index) ?: continue
				val text = textView.text as? Spanned ?: continue
				text.getSpans(0, text.length, HighlightColorSpan::class.java).forEach { it.color = highlightColor }
				textView.invalidate()
			}
		}
		recolor(verticalView)
		recolor(pagerView?.getChildAt(0) as? RecyclerView)
	}

	private fun refreshAlignment() {
		fun update(recycler: RecyclerView?) {
			if (recycler != null) for (index in 0 until recycler.childCount) {
				recycler.textAt(index)?.let(::applyTextAlignment)
			}
		}
		update(verticalView)
		update(pagerView?.getChildAt(0) as? RecyclerView)
	}

	private fun switchReadingMode() {
		if (chapters.isEmpty()) return
		val locator = currentLocator()
		// Switching from Scroll to LTR/RTL presents a new actual page.
		if (verticalView != null && isPagedMode) autoPageOpenedPending = true
		if (!isPagedMode && pageTranslations.isNotEmpty()) projectLoadedChapters(chapters.indices)
		viewBinding?.root?.removeCallbacks(rebuildRunnable)
		reflowLocator = null
		paginationKey = null
		refreshReader(locator)
	}

	private fun refreshReader(locator: Locator) {
		if (isPagedMode) {
			paginationKey = null
			renderPaged(viewBinding?.readerContainer ?: return, locator)
		} else if (verticalView != null) {
			verticalView?.setBackgroundColor(backgroundColor)
			verticalView?.adapter?.notifyDataSetChanged()
			goTo(locator)
		} else renderMode(locator)
	}

	private fun renderMode(locator: Locator, pageInChapter: Int? = null) {
		val container = viewBinding?.readerContainer ?: return
		if (container.width == 0 || container.height == 0) {
			container.post { renderMode(locator, pageInChapter) }
			return
		}
		val alreadyThere = currentLocator() == locator.clamped()
		lastLocator = locator.clamped()
		if (!isPagedMode && verticalView != null) {
			if (!alreadyThere) goTo(lastLocator)
			return
		}
		if (isPagedMode && pagerView != null && pages.any {
				it.chapter == lastLocator.chapter && lastLocator.offset in it.start until it.end
			}) {
			goTo(lastLocator)
			return
		}
		restoring = true
		renderGeneration++
		if (isPagedMode) renderPaged(container, lastLocator, pageInChapter) else {
			container.removeAllViews()
			verticalView = null
			pagerView = null
			renderVertical(container, lastLocator)
		}
	}

	private fun renderVertical(container: FrameLayout, locator: Locator) {
		viewBinding?.readerContainer?.isVerticalReadingMode = true
		chapterDividerPaint.color = foregroundColor
		val recycler = RecyclerView(requireContext()).apply {
			layoutParams = FrameLayout.LayoutParams(-1, -1)
			layoutManager = object : LinearLayoutManager(context) {
				override fun onRequestChildFocus(parent: RecyclerView, state: RecyclerView.State, child: View, focused: View?): Boolean = true
			}
			adapter = ChapterAdapter()
			itemAnimator = null
			overScrollMode = View.OVER_SCROLL_NEVER
			isClickable = false
			isFocusable = false
			descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
			setBackgroundColor(backgroundColor)
			clipToPadding = true
			setPadding(0, scrollTopClipPx, 0, 0)
			addItemDecoration(chapterDividerDecoration)
			addOnScrollListener(object : RecyclerView.OnScrollListener() {
				override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = scheduleProgress()
			})
		}
		verticalView = recycler
		container.addView(recycler)
		positionVertical(locator)
	}

	private fun renderPaged(container: FrameLayout, locator: Locator, pageInChapter: Int? = null) {
		val generation = ++renderGeneration
		val key = "${container.width}:${container.height}:$effectiveFontSize:$activeFontWeight:${readerTypeface.hashCode()}:" +
			"${bookSettings?.customFontRevision ?: settings.epubCustomFontRevision}:" +
			"$effectiveLineHeight:$effectiveParagraphSpacing:$effectiveHorizontalPadding:$effectiveVerticalPadding:" +
			"$effectiveTextAlign:$activeReadingMode:$activePublisherStyle:$activeBionicReading"
		container.setBackgroundColor(backgroundColor)
		if (pages.isNotEmpty() && paginationKey == key && pageRange?.contains(locator.chapter) == true) {
			renderPagedReady(container, locator, pageInChapter)
			return
		}
		val range = if (isRemoteContent && pdfChapterId == null) locator.chapter..locator.chapter else
			(locator.chapter - PAGE_LOOKAHEAD).coerceAtLeast(0)..(locator.chapter + PAGE_LOOKAHEAD).coerceAtMost(chapters.lastIndex)
		viewLifecycleOwner.lifecycleScope.launch {
			withContext(Dispatchers.IO) {
				if (isRemoteContent && pdfChapterId == null) ensureChapterLoadedForDisplay(locator.chapter) else ensureChaptersLoadedBackground(range)
			}
			val newPages = withContext(Dispatchers.Default) { paginate(container.width, container.height, range) }
			if (generation != renderGeneration || !isPagedMode || viewBinding?.readerContainer !== container) return@launch
			pages = newPages
			projectLoadedChapters(range)
			paginationKey = key
			pageRange = range
			renderPagedReady(container, locator, pageInChapter)
		}
	}

	private fun renderPagedReady(container: FrameLayout, locator: Locator, pageInChapter: Int? = null) {
		viewBinding?.readerContainer?.isVerticalReadingMode = false
		restoring = true
		container.removeAllViews()
		verticalView = null
		pagerView = null
		var observedPagePosition = -1
		val pager = ViewPager2(requireContext()).apply {
			layoutParams = FrameLayout.LayoutParams(-1, -1)
			orientation = ViewPager2.ORIENTATION_HORIZONTAL
			layoutDirection = if (isRtlPagedMode) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
			adapter = PageAdapter()
			overScrollMode = View.OVER_SCROLL_NEVER
			isClickable = false
			isFocusable = false
			registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
				override fun onPageSelected(position: Int) {
					if (!restoring && position != observedPagePosition) {
						// Ignore a delayed initial callback or the same page after a reflow.
						if (observedPagePosition >= 0 && position != observedPagePosition) autoPageOpenedPending = true
						notifyProgress()
						extendPageWindow(position)
					}
					observedPagePosition = position
				}
			})
		}
		(pager.getChildAt(0) as? RecyclerView)?.apply {
			isClickable = false
			isFocusable = false
			descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
		}
		pagerView = pager
		container.addView(pager)
		val sourceChapter = chapters[locator.chapter]
		lastLocator = locator.clamped()
		val locatorTarget = pages.indexOfFirst {
			it.chapter == locator.chapter && locator.offset in it.start until it.end
		}.takeIf { it >= 0 } ?: pages.indexOfLast { it.chapter <= locator.chapter }.coerceAtLeast(0)
		val firstChapterPage = pages.indexOfFirst { it.chapter == locator.chapter }
		val chapterPageCount = pages.count { it.chapter == locator.chapter }
		val savedTarget = pageInChapter?.takeIf { firstChapterPage >= 0 && it in 0 until chapterPageCount }
			?.let { firstChapterPage + it }?.takeIf { index ->
				val savedPage = pages[index]
				val tolerance = sourceTextLength(sourceChapter) / 1000 + 1
				locator.offset in savedPage.start until savedPage.end || kotlin.math.abs(locator.offset - savedPage.start) <= tolerance
			}
		pager.setCurrentItem(savedTarget ?: locatorTarget, false)

		pager.post {
			if (pagerView !== pager) return@post
			restoring = false
			observedPagePosition = pager.currentItem
			// Rendering/reflow must not count as a new page visit in the same chapter.
			val openedChapter = pages.getOrNull(pager.currentItem)?.chapter?.let(chapters::getOrNull)?.id
			if (openedChapter != null && openedChapter != autoPageLastChapterId) autoPageOpenedPending = true
			notifyProgress()
			extendPageWindow(pager.currentItem)
		}
	}

	private fun extendPageWindow(position: Int) {
		if (extendingPages) return
		val range = pageRange ?: return
		val chapter = pages.getOrNull(position)?.chapter ?: return
		val prepend = chapter == range.first && range.first > 0
		val append = chapter == range.last && range.last < chapters.lastIndex
		if (!prepend && !append) return
		val loadPrevious = prepend && !append
		val target = if (loadPrevious) range.first - 1 else range.last + 1
		val pager = pagerView ?: return
		val generation = renderGeneration
		extendingPages = true
		viewLifecycleOwner.lifecycleScope.launch {
			try {
				val loaded = withContext(Dispatchers.IO) { ensureChapterLoadedForDisplay(target) }
				if (!loaded) return@launch
				val added = withContext(Dispatchers.Default) { paginate(pager.width, pager.height, target..target) }
				if (generation == renderGeneration && pagerView === pager) {
					val adapter = pager.adapter ?: return@launch
					if (loadPrevious) {
						val livePosition = pager.currentItem
						restoring = true
						pages = added + pages
						projectLoadedChapters(target..target)
						pageRange = target..range.last
						adapter.notifyItemRangeInserted(0, added.size)
						pager.setCurrentItem((livePosition + added.size).coerceAtMost(pages.lastIndex), false)
						pager.post { restoring = false; notifyProgress() }
					} else {
						val start = pages.size
						pages = pages + added
						projectLoadedChapters(target..target)
						pageRange = range.first..target
						adapter.notifyItemRangeInserted(start, added.size)
					}
				}
			} finally {
				extendingPages = false
			}
		}
	}

	private fun paginate(viewWidth: Int, viewHeight: Int, range: IntRange): List<NativePage> {
		val density = resources.displayMetrics.density
		val horizontal = (effectiveHorizontalPadding * density).toInt().coerceAtLeast(1)
		val verticalTop = verticalTopPaddingPx
		val verticalBottom = verticalBottomPaddingPx
		val width = (viewWidth - horizontal * 2).coerceAtLeast(1)
		val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
			color = foregroundColor
			textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics) * effectiveFontSize / 100f
			typeface = readerTypeface
		}
		val bottomSafety = ceil(paint.fontSpacing * effectiveLineHeight / 100f).toInt()
		val height = (viewHeight - verticalTop - verticalBottom - bottomSafety).coerceAtLeast(1)
		val result = ArrayList<NativePage>()
		range.forEach { chapterIndex ->
			val source = sourceText(chapters[chapterIndex])
			val chapterText = styledTextRange(chapterIndex, 0, source.length, measuringSource = true)
			val layout = StaticLayout.Builder.obtain(chapterText, 0, chapterText.length, paint, width)
				.setAlignment(textAlignment)
				.setTextDirection(if (isRtlPagedMode) TextDirectionHeuristics.RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR)
				.setIncludePad(true)
				.setLineSpacing(0f, effectiveLineHeight / 100f)
				.apply { if (effectiveTextAlign == "justify") enableInterWordJustificationCompat() }
				.build()
			var start = 0
			while (start < chapterText.length) {
				val firstLine = layout.getLineForOffset(start)
				val bottom = (layout.getLineTop(firstLine) + height).coerceAtMost(layout.height)
				val lastLine = layout.getLineForVertical((bottom - 1).coerceAtLeast(0))
				val end = layout.getLineEnd(lastLine).coerceAtLeast(start + 1).coerceAtMost(chapterText.length)
				result += NativePage(chapterIndex, start, end)
				start = end
			}
		}
		return result.ifEmpty {
			val chapter = range.first.coerceIn(chapters.indices)
			listOf(NativePage(chapter, 0, sourceTextLength(chapters[chapter])))
		}
	}

	@SuppressLint("WrongConstant")
	private fun StaticLayout.Builder.enableInterWordJustificationCompat() {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setJustificationMode(1)
	}

	private fun createTextView(parent: ViewGroup, paged: Boolean): TextView = EpubSelectableTextView(parent.context, { viewModel.isTouchLocked.value }).apply {
		layoutParams = if (paged) ViewGroup.LayoutParams(-1, -1) else ViewGroup.LayoutParams(-1, -2)
		applyTextStyle(this, paged)
		setTextIsSelectable(true)
		setTag(R.id.tag_epub_selectable_text, true)
		customSelectionActionModeCallback = TextSelectionCallback(this)
		installHighlightTapHandler(this)
	}

	private fun styledChapterText(chapterIndex: Int): Spanned =
		styledTextRange(chapterIndex, 0, chapters[chapterIndex].text.length)

	/**
	 * Paginated pages must style only their own display slice on the UI thread.
	 * Pagination itself styles the full chapter off-main on Dispatchers.Default.
	 */
	private fun styledTextRange(chapterIndex: Int, requestedStart: Int, requestedEnd: Int, measuringSource: Boolean = false): Spanned {
		val chapter = chapters[chapterIndex]
		val source = if (measuringSource) sourceText(chapter) else chapter.text
		val from = requestedStart.coerceIn(0, source.length)
		val to = requestedEnd.coerceIn(from, source.length)
		val text = SpannableString(source.subSequence(from, to))
		text.getSpans(0, text.length, ForegroundColorSpan::class.java).forEach(text::removeSpan)
		text.getSpans(0, text.length, BackgroundColorSpan::class.java).forEach(text::removeSpan)
		if (!activePublisherStyle) {
			text.getSpans(0, text.length, AlignmentSpan::class.java).forEach(text::removeSpan)
			text.getSpans(0, text.length, AbsoluteSizeSpan::class.java).forEach(text::removeSpan)
			text.getSpans(0, text.length, RelativeSizeSpan::class.java).forEach(text::removeSpan)
			text.getSpans(0, text.length, TypefaceSpan::class.java).forEach(text::removeSpan)
		}
		if (!measuringSource) applyBilingualReaderStyling(text, chapter, from)
		applyParagraphSpacing(text, source, from)
		if (activeBionicReading) {
			EpubBionicText.prefixRanges(source, from, to).forEach { range ->
				text.setSpan(StyleSpan(Typeface.BOLD), range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			}
		}
		if (measuringSource) return text
		highlights.forEach { bookmark ->
			if (bookmark.chapterId != chapter.id) return@forEach
			val highlight = bookmark.epubHighlight ?: return@forEach
			val sourceLength = sourceTextLength(chapter)
			val sourceStart = highlight.start.coerceIn(0, sourceLength)
			val sourceEnd = highlight.end.coerceIn(sourceStart, sourceLength)
			sourceRangeToDisplaySegments(chapter.id, sourceStart, sourceEnd).forEach { (mappedStart, mappedEnd) ->
				val start = (mappedStart - from).coerceIn(0, text.length)
				val end = (mappedEnd - from).coerceIn(start, text.length)
				if (start != end) {
					text.setSpan(HighlightColorSpan(highlightColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
					text.setSpan(HighlightMarker(bookmark.pageId), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
				}
			}
		}
		return text
	}


	/**
	 * Keep canonical source/display offsets exactly as before: all distinctions are visual spans.
	 * Apply colors after EPUB foreground resets so custom Reader themes remain respected.
	 */
	private fun applyBilingualReaderStyling(text: SpannableString, chapter: NativeChapter, displayStart: Int) {
		if (translationDisplayMode(chapter.id) != NovelTranslationDisplayMode.BILINGUAL) return
		val pairs = NovelTranslationProjection.bilingualPairRanges(
			sourceTextLength(chapter), translationDisplaySegments(chapter.id),
		)
		if (pairs.isEmpty()) return
		text.styleBilingualPairs(requireContext(), pairs, displayStart, foregroundColor, backgroundColor)
	}

	private fun applyParagraphSpacing(text: Spannable, source: CharSequence, displayStart: Int) {
		val extra = (effectiveParagraphSpacing * resources.displayMetrics.density).toInt()
		if (extra == 0) return
		val displayEnd = displayStart + text.length
		var index = source.indexOf('\n', (displayStart - 1).coerceAtLeast(0))
		while (index >= 0 && index < displayEnd) {
			var end = index + 1
			while (end < source.length && source[end] == '\n') end++
			if (end - index > 1 && end - 1 in displayStart until displayEnd) {
				text.setSpan(
					ParagraphSpacingSpan(extra),
					end - 1 - displayStart, end - displayStart, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
				)
			}
			index = source.indexOf('\n', end)
		}
	}

	private fun applyTextStyle(textView: TextView, paged: Boolean) = with(textView) {
		setTextColor(foregroundColor)
		setBackgroundColor(backgroundColor)
		textSize = 16f * effectiveFontSize / 100f
		typeface = readerTypeface
		setLineSpacing(0f, effectiveLineHeight / 100f)
		includeFontPadding = true
		applyTextAlignment(this)
		val density = resources.displayMetrics.density
		val h = (effectiveHorizontalPadding * density).toInt()
		val top = if (paged) verticalTopPaddingPx else (20 * density).toInt()
		val bottom = if (paged) verticalBottomPaddingPx else (36 * density).toInt()
		setPadding(h, top, h, bottom)
	}

	private fun applyTextAlignment(textView: TextView) = with(textView) {
		layoutDirection = View.LAYOUT_DIRECTION_LTR
		textDirection = if (isRtlPagedMode) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_FIRST_STRONG
		gravity = Gravity.TOP or when (effectiveTextAlign) {
			"center" -> Gravity.CENTER_HORIZONTAL
			"right", "end" -> Gravity.END
			"justify" -> if (isRtlPagedMode) Gravity.END else Gravity.START
			else -> Gravity.START
		}
		textAlignment = when (effectiveTextAlign) {
			"center" -> View.TEXT_ALIGNMENT_CENTER
			"right", "end" -> View.TEXT_ALIGNMENT_GRAVITY
			"justify" -> if (isRtlPagedMode) View.TEXT_ALIGNMENT_TEXT_START else View.TEXT_ALIGNMENT_VIEW_START
			else -> View.TEXT_ALIGNMENT_VIEW_START
		}
		if (Build.VERSION.SDK_INT >= 26) {
			justificationMode = if (effectiveTextAlign == "justify") Layout.JUSTIFICATION_MODE_INTER_WORD else Layout.JUSTIFICATION_MODE_NONE
		}
	}

	private inner class TextSelectionCallback(private val textView: TextView) : ActionMode.Callback {
		override fun onCreateActionMode(mode: ActionMode?, menu: Menu): Boolean {
			if (viewModel.isTouchLocked.value) return false
			activeTextSelectionMode = mode
			textView.parent?.requestDisallowInterceptTouchEvent(true)
			pagerView?.isUserInputEnabled = false
			menu.add(Menu.NONE, ACTION_DICTIONARY, Menu.NONE, R.string.dictionary).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
			menu.add(Menu.NONE, ACTION_TRANSLATE_SELECTION, Menu.NONE, R.string.epub_translate_selection).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
			menu.add(Menu.NONE, ACTION_TRANSLATE_PARAGRAPH, Menu.NONE, R.string.epub_translate_paragraph).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
			menu.add(Menu.NONE, ACTION_HIGHLIGHT, Menu.NONE, R.string.highlight).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
			menu.add(Menu.NONE, ACTION_REMOVE_HIGHLIGHT, Menu.NONE, R.string.remove_highlight_action).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
			menu.add(Menu.NONE, ACTION_MAPPING_HELP, Menu.NONE, R.string.epub_original_required).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
			return updateSelectionActions(menu)
		}
		override fun onPrepareActionMode(mode: ActionMode?, menu: Menu): Boolean =
			!viewModel.isTouchLocked.value && updateSelectionActions(menu)
		override fun onActionItemClicked(mode: ActionMode?, item: MenuItem): Boolean {
			if (viewModel.isTouchLocked.value) return false
			val selection = selectedText(textView) ?: return false
			return when (item.itemId) {
				ACTION_MAPPING_HELP -> {
					Toast.makeText(requireContext(), R.string.epub_select_original_hint, Toast.LENGTH_LONG).show()
					true
				}
				ACTION_DICTIONARY -> { showDictionary(selection.text); mode?.finish(); true }
				ACTION_TRANSLATE_SELECTION -> { showInlineTranslationDialog(selection, paragraph = false); mode?.finish(); true }
				ACTION_TRANSLATE_PARAGRAPH -> { showInlineTranslationDialog(selection, paragraph = true); mode?.finish(); true }
				ACTION_HIGHLIGHT -> { addHighlight(selection); mode?.finish(); true }
				ACTION_REMOVE_HIGHLIGHT -> { selectedHighlight(selection)?.let { removeHighlight(it.pageId) } ?: return false; mode?.finish(); true }
				else -> false
			}
		}
		override fun onDestroyActionMode(mode: ActionMode?) {
			if (activeTextSelectionMode === mode) activeTextSelectionMode = null
			textView.parent?.requestDisallowInterceptTouchEvent(false)
			pagerView?.isUserInputEnabled = true
		}
		private fun updateSelectionActions(menu: Menu): Boolean {
			val selection = selectedText(textView)
			val highlight = selection?.let(::selectedHighlight)
			menu.findItem(ACTION_DICTIONARY)?.isVisible = selection?.text?.matches(WORD_PATTERN) == true
			menu.findItem(ACTION_TRANSLATE_SELECTION)?.isVisible = selection?.sourceMapped == true
			menu.findItem(ACTION_TRANSLATE_PARAGRAPH)?.isVisible = selection?.sourceMapped == true
			menu.findItem(ACTION_HIGHLIGHT)?.isVisible = selection?.sourceMapped == true && highlight == null
			menu.findItem(ACTION_REMOVE_HIGHLIGHT)?.isVisible = highlight != null
			menu.findItem(ACTION_MAPPING_HELP)?.isVisible = selection?.sourceMapped == false
			return true
		}
	}

	private fun selectedText(textView: TextView): SelectedText? {
		val location = textView.tag as? TextLocation ?: return null
		val chapter = chapters.getOrNull(location.chapter) ?: return null
		val value = textView.text
		var start = minOf(textView.selectionStart, textView.selectionEnd).coerceAtLeast(0)
		var end = maxOf(textView.selectionStart, textView.selectionEnd).coerceAtMost(value.length)
		while (start < end && value[start].isWhitespace()) start++
		while (end > start && value[end - 1].isWhitespace()) end--
		if (start == end) return null
		val displayStart = location.baseOffset + start
		val displayEnd = location.baseOffset + end
		val sourceStart = displayToSourceOffset(chapter.id, displayStart)
		val sourceEnd = displayToSourceOffset(chapter.id, displayEnd)
		val sourceMapped = sourceEnd > sourceStart && !displayRangeTouchesInlineTranslation(chapter.id, displayStart, displayEnd)
		return SelectedText(
			chapter = location.chapter,
			start = sourceStart,
			end = sourceEnd,
			text = value.subSequence(start, end).toString(),
			sourceMapped = sourceMapped,
		)
	}

	private fun addHighlight(selection: SelectedText) {
		if (!selection.sourceMapped) return
		val manga = viewModel.getMangaOrNull() ?: return
		val chapter = chapters.getOrNull(selection.chapter) ?: return
		if (highlights.any { it.chapterId == chapter.id && it.epubHighlight?.let { h -> h.start == selection.start && h.end == selection.end } == true }) return
		val source = sourceText(chapter)
		val sourceStart = selection.start.coerceIn(0, source.length)
		val sourceEnd = selection.end.coerceIn(sourceStart, source.length)
		val bookmark = Bookmark(
			access = viewModel.bookmarkAccess,
			manga = manga,
			pageId = UUID.randomUUID().leastSignificantBits and Long.MAX_VALUE,
			chapterId = chapter.id,
			page = selection.start,
			scroll = (selection.start.toLong() * 1000 / sourceTextLength(chapter).coerceAtLeast(1)).toInt(),
			imageUrl = epubHighlightUrl(selection.end, source.subSequence(sourceStart, sourceEnd).toString()),
			createdAt = Instant.now(),
			percent = selection.start / sourceTextLength(chapter).coerceAtLeast(1).toFloat(),
		)
		viewLifecycleOwner.lifecycleScope.launch {
			withContext(Dispatchers.IO) { bookmarksRepository.addBookmark(bookmark) }
			Toast.makeText(requireContext(), R.string.highlight_added, Toast.LENGTH_SHORT).show()
		}
	}

	private fun selectedHighlight(selection: SelectedText): Bookmark? {
		if (!selection.sourceMapped) return null
		val chapterId = chapters.getOrNull(selection.chapter)?.id ?: return null
		return highlights.firstOrNull { bookmark ->
			bookmark.chapterId == chapterId && bookmark.epubHighlight?.let { h -> selection.start < h.end && selection.end > h.start } == true
		}
	}

	private fun removeHighlight(bookmarkId: Long) {
		val mark = highlights.singleOrNull { it.pageId == bookmarkId } ?: return
		viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) { bookmarksRepository.removeBookmarks(listOf(mark)) }
	}

	private fun installHighlightTapHandler(textView: TextView) {
		var pressedLink: URLSpan? = null
		val detector = GestureDetector(textView.context, object : GestureDetector.SimpleOnGestureListener() {
			override fun onDown(e: MotionEvent): Boolean = true
			override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
				if (viewModel.isTouchLocked.value || !textView.isAttachedToWindow) return false
				val marker = findHighlightAt(textView, e) ?: return false
				showHighlightDetails(marker.bookmarkId)
				return true
			}
		})
		textView.setOnTouchListener { _, event ->
			// A cancellation must clear both link ownership and the pending highlight tap.
			if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
				pressedLink = null
				textView.parent?.requestDisallowInterceptTouchEvent(false)
				detector.onTouchEvent(event)
				return@setOnTouchListener isTtsPickMode
			}
			if (viewModel.isTouchLocked.value) return@setOnTouchListener false
			if (isTtsPickMode) {
				if (event.actionMasked == MotionEvent.ACTION_UP) startTtsAtTap(textView, event)
				return@setOnTouchListener true
			}
			when (event.actionMasked) {
				MotionEvent.ACTION_DOWN -> {
					pressedLink = findSpanAt(textView, event, URLSpan::class.java)
					if (pressedLink != null) { textView.parent?.requestDisallowInterceptTouchEvent(true); return@setOnTouchListener true }
				}
				MotionEvent.ACTION_UP -> pressedLink?.let { link ->
					pressedLink = null
					textView.parent?.requestDisallowInterceptTouchEvent(false)
					openLink(textView, link.url)
					return@setOnTouchListener true
				}
			}
			detector.onTouchEvent(event)
			pressedLink != null
		}
	}

	private fun openLink(textView: TextView, href: String) {
		val location = textView.tag as? TextLocation ?: return
		val current = chapters.getOrNull(location.chapter) ?: return
		val target = resolveChapterLink(current.url, href, chapters.map { it.url })
		if (target != null) goTo(Locator(target, 0), smooth = true)
		else chapterContent?.resolveExternalLink(current.url, href)?.let(router::openExternalBrowser)
	}

	private fun findHighlightAt(textView: TextView, event: MotionEvent): HighlightMarker? = findSpanAt(textView, event, HighlightMarker::class.java)
	private fun <T> findSpanAt(textView: TextView, event: MotionEvent, type: Class<T>): T? {
		val text = textView.text as? Spanned ?: return null
		val offset = offsetAt(textView, event) ?: return null
		return text.getSpans(offset, offset + 1, type).firstOrNull()
	}

	private fun offsetAt(textView: TextView, event: MotionEvent): Int? {
		val text = textView.text
		if (text.isNullOrEmpty()) return null
		val layout = textView.layout ?: return null
		val x = (event.x - textView.totalPaddingLeft + textView.scrollX).toInt()
		val y = (event.y - textView.totalPaddingTop + textView.scrollY).toInt()
		if (x !in 0..layout.width || y !in 0..layout.height) return null
		val line = layout.getLineForVertical(y)
		return layout.getOffsetForHorizontal(line, x.toFloat()).coerceIn(0, text.length - 1)
	}

	private fun showHighlightDetails(bookmarkId: Long) {
		val bookmark = highlights.firstOrNull { it.pageId == bookmarkId } ?: return
		if (!bookmark.access.valid()) return
		val input = TextInputEditText(requireContext()).apply {
			applyNormalInputColors()
			setText(bookmark.note.orEmpty())
			minLines = 2
			maxLines = 6
		}
		val field = TextInputLayout(requireContext()).apply {
			applyNormalFieldColors()
			hint = getString(R.string.highlight_note)
			val padding = (16 * resources.displayMetrics.density).toInt()
			setPadding(padding, 0, padding, 0)
			addView(input)
		}
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.highlight)
			.setMessage(bookmark.epubHighlight?.text)
			.setView(field)
			.setNegativeButton(android.R.string.cancel, null)
			.setNeutralButton(R.string.remove) { _, _ -> removeHighlight(bookmarkId) }
			.setPositiveButton(R.string.save) { _, _ -> updateHighlightNote(bookmark, input.text?.toString()) }
			.show()
	}

	private fun updateHighlightNote(bookmark: Bookmark, note: String?) {
		viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) { bookmarksRepository.updateBookmarkNote(bookmark, note) }
	}

	private fun showDictionary(word: String) {
		val binding = SheetEpubDictionaryBinding.inflate(layoutInflater)
		val dialog = BottomSheetDialog(requireContext())
		binding.textViewWord.text = word
		binding.buttonClose.setOnClickListener { dialog.dismiss() }
		dialog.setContentView(binding.root)
		dialog.show()
		viewLifecycleOwner.lifecycleScope.launch {
			val result = runCatching { withContext(Dispatchers.IO) { loadDictionary(word) } }
			if (!dialog.isShowing) return@launch
			binding.progressBar.isVisible = false
			binding.scrollViewContent.isVisible = true
			val entry = result.getOrNull()
			binding.textViewContent.text = when {
				result.isFailure -> getString(R.string.dictionary_error)
				entry == null -> getString(R.string.dictionary_not_found)
				else -> formatDictionaryEntry(entry)
			}
			binding.textViewPhonetic.text = entry?.phonetic.orEmpty()
			binding.textViewPhonetic.isVisible = !entry?.phonetic.isNullOrBlank()
			binding.textViewSource.isVisible = entry != null
		}
	}

	private fun loadDictionary(word: String): DictionaryEntry? {
		val url = DICTIONARY_URL.toHttpUrl().newBuilder().addPathSegment(word).build()
		val body = httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
			if (response.code == 404) return null
			check(response.isSuccessful) { "Dictionary request failed: ${response.code}" }
			response.body.string()
		}
		return parseDictionaryEntry(body)
	}

	private fun parseDictionaryEntry(body: String): DictionaryEntry? {
		val entry = Json.parseToJsonElement(body).jsonArray.firstOrNull()?.jsonObject ?: return null
		val meanings = entry["meanings"]?.jsonArray.orEmpty().mapNotNull { meaningElement ->
			val meaning = meaningElement.jsonObject
			val definitions = meaning["definitions"]?.jsonArray.orEmpty().mapNotNull { definitionElement ->
				val definition = definitionElement.jsonObject
				val text = definition["definition"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
				DictionaryDefinition(text, definition["example"]?.jsonPrimitive?.contentOrNull)
			}.take(MAX_DEFINITIONS_PER_MEANING)
			if (definitions.isEmpty()) return@mapNotNull null
			DictionaryMeaning(
				partOfSpeech = meaning["partOfSpeech"]?.jsonPrimitive?.contentOrNull.orEmpty(),
				definitions = definitions,
				synonyms = meaning["synonyms"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.take(MAX_SYNONYMS),
			)
		}.take(MAX_MEANINGS)
		if (meanings.isEmpty()) return null
		return DictionaryEntry(entry["phonetic"]?.jsonPrimitive?.contentOrNull.orEmpty(), meanings)
	}

	private fun formatDictionaryEntry(entry: DictionaryEntry): CharSequence {
		val text = SpannableStringBuilder()
		entry.meanings.forEachIndexed { meaningIndex, meaning ->
			if (meaningIndex > 0) text.append("\n\n")
			val headingStart = text.length
			text.append(meaning.partOfSpeech.ifBlank { getString(R.string.dictionary) })
			text.setSpan(StyleSpan(Typeface.BOLD), headingStart, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			meaning.definitions.forEachIndexed { index, definition ->
				text.append("\n${index + 1}. ${definition.text}")
				definition.example?.takeIf(String::isNotBlank)?.let { text.append("\n   ${getString(R.string.dictionary_example)}: “$it”") }
			}
			if (meaning.synonyms.isNotEmpty()) text.append("\n${getString(R.string.dictionary_synonyms)}: ${meaning.synonyms.joinToString()}")
		}
		return text
	}

	private fun currentLocator(): Locator {
		if (restoring) return lastLocator.clamped()
		pagerView?.let { pager ->
			return pages.getOrNull(pager.currentItem)?.let { page ->
				lastLocator.takeIf { it.chapter == page.chapter && it.offset in page.start until page.end }
					?: Locator(page.chapter, page.start)
			} ?: lastLocator
		}
		verticalView?.let { recycler ->
			val manager = recycler.layoutManager as? LinearLayoutManager ?: return lastLocator
			val index = manager.findFirstVisibleItemPosition().takeIf { it >= 0 } ?: return lastLocator
			val child = manager.findViewByPosition(index) ?: return Locator(index, 0)
			val layout = (child as? TextView)?.layout ?: return lastLocator
			val visibleOffset = (recycler.paddingTop - child.top).coerceIn(0, layout.height)
			val displayOffset = layout.getLineStart(layout.getLineForVertical(visibleOffset))
			val chapter = chapters.getOrNull(index) ?: return lastLocator
			return Locator(index, displayToSourceOffset(chapter.id, displayOffset)).clamped()
		}
		return lastLocator.clamped()
	}

	private fun scheduleProgress() {
		if (restoring || progressScheduled) return
		progressScheduled = true
		viewBinding?.root?.postDelayed({ progressScheduled = false; notifyProgress() }, PROGRESS_INTERVAL_MS)
	}

	private fun notifyProgress() {
		if (chapters.isEmpty()) return
		val locator = currentLocator().clamped()
		lastLocator = locator
		trimAutoTranslationState(locator.chapter)
		trimRemoteChapterCache(locator.chapter)
		val chapter = chapters[locator.chapter]
		if (translationProgressiveChapterId == chapter.id) {
			translationPriorityController?.update(translationVisibleRange(locator, sourceTextLength(chapter)))
			val mode = translationProgressiveRequestedMode
				?: translationDisplayModes[chapter.id]
				?: NovelTranslationDisplayMode.BILINGUAL
			scheduleProgressiveTranslationPublish(chapter, locator.chapter, mode)
		}
		maybeAutoTranslateCurrentChapter(locator.chapter)
		val chapterPm = (locator.offset.toLong() * 1000 / sourceTextLength(chapter).coerceAtLeast(1)).toInt()
		val globalPage = pagerView?.currentItem ?: 0
		val firstChapterPage = if (pagerView != null) pages.indexOfFirst { it.chapter == locator.chapter }.coerceAtLeast(0) else 0
		val page = globalPage - firstChapterPage
		val pageCount = if (pagerView != null) pages.count { it.chapter == locator.chapter } else 0
		if (pdfChapterId != null) {
            val location = chapter.id to locator.chapter
            if (chapter.needsOriginal && location != warnedPage && isResumed) {
                warnedPage = location
                com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.pdf_unsafe_page)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.pdf_original) { _, _ ->
                        viewModel.showOriginalPdfPage(chapter.id, locator.chapter)
                    }.show()
            }
            viewModel.recordPdfPosition(ReaderState(chapter.id, locator.chapter, ReaderState.encodeEpubOffset(locator.offset)))
        } else {
            viewModel.onEpubProgressChanged(chapter.id, locator.offset, chapterPm, chapter.readingUnits, page, pageCount)
        }
		schedulePersistentProgress()
	}

	private fun schedulePersistentProgress() {
		val root = viewBinding?.root ?: return
		val now = SystemClock.uptimeMillis()
		if (now - lastProgressPersistAt >= PROGRESS_PERSIST_MAX_INTERVAL_MS) {
			persistProgressNow()
			return
		}
		root.removeCallbacks(persistProgressRunnable)
		progressPersistScheduled = true
		root.postDelayed(persistProgressRunnable, PROGRESS_PERSIST_DEBOUNCE_MS)
	}

	private fun persistProgressNow() {
		if (!progressPersistScheduled && SystemClock.uptimeMillis() - lastProgressPersistAt < PROGRESS_PERSIST_DEBOUNCE_MS) return
		progressPersistScheduled = false
		viewBinding?.root?.removeCallbacks(persistProgressRunnable)
		val state = getCurrentState() ?: return
		lastProgressPersistAt = SystemClock.uptimeMillis()
		viewModel.saveCurrentState(state)
	}

	override fun getCurrentState(): ReaderState? {
		if (!hasRenderedContent || chapters.isEmpty()) return null
        if (pdfChapterId != null && viewModel.pdfRoute.value?.text != true) return null
		val locator = currentLocator().clamped()
		val chapter = chapters[locator.chapter]
		val firstChapterPage = pagerView?.let { pages.indexOfFirst { page -> page.chapter == locator.chapter } } ?: 0
		val page = pagerView?.currentItem?.minus(firstChapterPage)?.coerceAtLeast(0) ?: 0
		return ReaderState(chapter.id, if (pdfChapterId != null) locator.chapter else page, ReaderState.encodeEpubOffset(locator.offset))
	}

	override fun switchPageBy(delta: Int) {
        if (pdfChapterId != null && chapters.isNotEmpty()) {
            val pager = pagerView
            if (pager != null && pager.currentItem + delta !in pages.indices) {
                val destination = currentLocator().chapter + delta
                if (destination in chapters.indices) goTo(Locator(destination, 0))
                else viewModel.switchChapterBy(delta)
                return
            }
        }
		pagerView?.let { it.setCurrentItem((it.currentItem + delta).coerceIn(0, pages.lastIndex), isAnimationEnabled()); return }
		verticalView?.smoothScrollBy(0, (verticalView?.height ?: 0) * 9 / 10 * delta)
	}

	override fun switchPageTo(position: Int, smooth: Boolean) {
        if (pdfChapterId != null && chapters.isNotEmpty()) {
            goTo(Locator(position.coerceIn(chapters.indices), 0), smooth)
            return
        }
		pagerView?.let {
			val chapter = pages.getOrNull(it.currentItem)?.chapter ?: return
			val first = pages.indexOfFirst { page -> page.chapter == chapter }.coerceAtLeast(0)
			val count = pages.count { page -> page.chapter == chapter }
			it.setCurrentItem(first + position.coerceIn(0, count - 1), smooth && isAnimationEnabled())
			return
		}
		val chapter = currentLocator().chapter
		val offset = (sourceTextLength(chapters[chapter]).toLong() * position.coerceIn(0, 1000) / 1000).toInt()
		goTo(Locator(chapter, offset), smooth)
	}

	override fun scrollBy(delta: Int, smooth: Boolean): Boolean {
		val recycler = verticalView ?: return false
		if (!recycler.canScrollVertically(delta)) return false
		if (smooth) recycler.smoothScrollBy(0, delta) else recycler.scrollBy(0, delta)
		return true
	}

	private fun goTo(locator: Locator, smooth: Boolean = false) {
		if (isPagedMode && currentLocator().clamped() != locator.clamped()) autoPageOpenedPending = true
		lastLocator = locator.clamped()
		if (pagerView != null) {
			val page = pages.indexOfFirst { it.chapter == lastLocator.chapter && lastLocator.offset in it.start until it.end }
			if (page < 0) renderMode(lastLocator) else {
				pagerView?.setCurrentItem(page, smooth && isAnimationEnabled())
				revealPageOffset(page, lastLocator)
			}
		} else positionVertical(lastLocator)
	}

	private fun positionVertical(locator: Locator, reportProgress: Boolean = true) {
		val target = locator.clamped()
		val recycler = verticalView ?: return
		val manager = recycler.layoutManager as LinearLayoutManager
		lastLocator = target
		restoring = true
		recycler.doOnNextLayout {
			val textView = manager.findViewByPosition(target.chapter) as? TextView
			val layout = textView?.layout
			if (layout != null) {
				val chapter = chapters.getOrNull(target.chapter)
				val displayOffset = chapter?.let { sourceToDisplayOffset(it.id, target.offset, afterBoundary = true) } ?: target.offset
				val offset = displayOffset.coerceIn(0, textView.text.length)
				recycler.scrollBy(0, layout.getLineTop(layout.getLineForOffset(offset)))
			}
			restoring = false
			if (reportProgress) notifyProgress()
		}
		manager.scrollToPositionWithOffset(target.chapter, 0)
	}

	override fun onZoomIn() { viewBinding?.readerContainer?.zoomIn() }
	override fun onZoomOut() { viewBinding?.readerContainer?.zoomOut() }

	fun openPdfMatch(page: Int, offset: Int) {
        val owner = pdfChapterId ?: return
        if (page !in chapters.indices) return
        viewLifecycleOwner.lifecycleScope.launch {
            val ready = withContext(Dispatchers.IO) { ensureChapterLoadedForDisplay(page) }
            if (ready && owner == pdfChapterId) goTo(Locator(page, offset).clamped())
        }
    }

    fun showBookSearch() {
		val input = TextInputEditText(requireContext()).apply {
			applyNormalInputColors()
			setSingleLine()
		}
		val field = TextInputLayout(requireContext()).apply {
			applyNormalFieldColors()
			hint = getString(R.string.epub_search_hint)
			boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
			setStartIconDrawable(R.drawable.ic_search)
			addView(input)
		}
		val container = FrameLayout(requireContext()).apply {
			val margin = (24 * resources.displayMetrics.density).toInt()
			setPadding(margin, 8, margin, 0)
			addView(field, FrameLayout.LayoutParams(-1, -2))
		}
		MaterialAlertDialogBuilder(requireContext())
			.setTitle(R.string.epub_search_book).setView(container)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.search) { _, _ -> searchBook(input.text.toString().trim()) }.show()
	}

	private fun searchBook(query: String) {
		if (query.isEmpty() || chapters.isEmpty()) return
		val isRemote = isRemoteContent
		Toast.makeText(requireContext(), R.string.loading_, Toast.LENGTH_SHORT).show()
		viewLifecycleOwner.lifecycleScope.launch {
			val results = withContext(Dispatchers.IO) {
				val found = ArrayList<SearchResult>()
				for ((index, chapter) in chapters.withIndex()) {
					currentCoroutineContext().ensureActive()
					val searchable = if (chapter.content != null) sourceText(chapter).toString() else if (isRemote) null else loadSearchText(chapter)
					if (searchable.isNullOrEmpty()) continue
					val match = searchable.indexOf(query, ignoreCase = true).takeIf { it >= 0 } ?: continue
					val start = (match - 45).coerceAtLeast(0)
					val end = (match + query.length + 70).coerceAtMost(searchable.length)
					found += SearchResult(index, chapter.title, searchable.substring(start, end).replace(Regex("\\s+"), " ").trim(), match)
					if (found.size >= MAX_SEARCH_RESULTS) break
				}
				found
			}
			if (results.isEmpty()) {
				Toast.makeText(requireContext(), R.string.epub_no_search_results, Toast.LENGTH_SHORT).show()
				return@launch
			}
			val adapter = object : ArrayAdapter<SearchResult>(requireContext(), android.R.layout.simple_list_item_2, android.R.id.text1, results) {
				override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
					val row = super.getView(position, convertView, parent)
					val result = getItem(position) ?: return row
					row.findViewById<TextView>(android.R.id.text1).text = result.title.ifEmpty { getString(R.string.epub_untitled_chapter) }
					row.findViewById<TextView>(android.R.id.text2).apply { text = result.snippet; maxLines = 2 }
					return row
				}
			}
			val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.search_results)
				.setAdapter(adapter) { _, index -> openSearchResult(results[index], query) }
				.setNegativeButton(android.R.string.cancel, null).show()
			dialog.listView.apply {
				divider = ColorDrawable(requireContext().getThemeColor(materialR.attr.colorOutlineVariant, Color.GRAY))
				dividerHeight = resources.displayMetrics.density.toInt().coerceAtLeast(1)
			}
		}
	}

	private fun loadSearchText(chapter: NativeChapter): String? {
		val raw = runCatching { chapterContent?.loadHtml(chapter.url) }.getOrNull()
		if (raw.isNullOrBlank()) return null
		return runCatching {
			Jsoup.parse(raw).also { it.select("script,style,noscript").remove() }.body().text().takeIf(String::isNotBlank)
		}.getOrNull()
	}

	private fun openSearchResult(result: SearchResult, query: String) {
		viewLifecycleOwner.lifecycleScope.launch {
			setChapterLoading(true)
			try {
				val offset = withContext(Dispatchers.IO) {
					if (!ensureChapterLoadedForDisplay(result.chapter)) return@withContext -1
					chapters[result.chapter].let { sourceText(it).toString().indexOf(query, ignoreCase = true) }
				}
				if (offset >= 0) goTo(Locator(result.chapter, offset))
				else Toast.makeText(requireContext(), R.string.epub_no_search_results, Toast.LENGTH_SHORT).show()
			} finally {
				setChapterLoading(false)
			}
		}
	}

	private val activeReadingMode get() = bookSettings?.readingMode ?: settings.epubReadingMode
	private val activePublisherStyle get() = bookSettings?.publisherStyle ?: settings.isEpubPublisherStyleEnabled
	private val activeBionicReading get() = bookSettings?.bionicReading ?: settings.isEpubBionicReadingEnabled
	private val activeTextAlign get() = bookSettings?.textAlign ?: settings.epubTextAlign
	private val activeFontSize get() = bookSettings?.fontSize ?: settings.epubFontSize
	private val activeFontFamily get() = bookSettings?.fontFamily ?: settings.epubFontFamily
	private val activeFontWeight get() = bookSettings?.fontWeight ?: settings.epubFontWeight
	private val activeLineHeight get() = bookSettings?.lineHeight ?: settings.epubLineHeight
	private val activeParagraphSpacing get() = bookSettings?.paragraphSpacing ?: settings.epubParagraphSpacing
	private val activeHorizontalPadding get() = bookSettings?.horizontalPadding ?: settings.epubHorizontalPadding
	private val activeVerticalPadding get() = bookSettings?.verticalPadding ?: settings.epubVerticalPadding
	private val activeTheme get() = bookSettings?.theme ?: settings.epubTheme
	private val activeCustomBackgroundColor get() = bookSettings?.customBackgroundColor ?: settings.epubCustomBackgroundColor
	private val activeCustomTextColor get() = bookSettings?.customTextColor ?: settings.epubCustomTextColor
	private val activeCustomHighlightColor get() = bookSettings?.customHighlightColor ?: settings.epubCustomHighlightColor

	private val isPagedMode get() = activeReadingMode != EPUB_MODE_SCROLL
	private val isRtlPagedMode get() = activeReadingMode == EPUB_MODE_PAGED_RTL
	private val effectiveTextAlign get() = when {
		activePublisherStyle -> if (isRtlPagedMode) "right" else "left"
		isRtlPagedMode && activeTextAlign == "left" -> "right"
		else -> activeTextAlign
	}
	private val effectiveFontSize get() = if (activePublisherStyle) 100 else activeFontSize
	private val effectiveLineHeight get() = if (activePublisherStyle) 120 else activeLineHeight
	private val effectiveParagraphSpacing get() = if (activePublisherStyle) 0 else activeParagraphSpacing
	private val effectiveHorizontalPadding get() = if (activePublisherStyle) PUBLISHER_HORIZONTAL_PADDING_DP else activeHorizontalPadding
	private val effectiveVerticalPadding get() = if (activePublisherStyle) VERTICAL_MARGIN_MAX else activeVerticalPadding
	private val verticalMarginFraction get() = (effectiveVerticalPadding / VERTICAL_MARGIN_MAX.toFloat()).coerceIn(0f, 1f)
	private val verticalTopPaddingPx get(): Int {
		val maximum = pagedTopBarClearancePx + (PAGED_TOP_EXTRA_MARGIN_DP * resources.displayMetrics.density).toInt()
		return scrollTopClipPx + ((maximum - scrollTopClipPx) * verticalMarginFraction).toInt()
	}
	private val verticalBottomPaddingPx get() = (MAX_BOTTOM_MARGIN_DP * verticalMarginFraction * resources.displayMetrics.density).toInt()
	private val backgroundColor: Int get() {
		if (activeTheme == EPUB_THEME_CUSTOM) return ColorUtils.setAlphaComponent(activeCustomBackgroundColor, 255)
		if (activeTheme == EPUB_THEME_SEPIA) return 0xFFF4ECD8.toInt()
		val dark = when (activeTheme) {
			"white", "light" -> false
			"gray", "dark" -> true
			"black" -> return Color.BLACK
			else -> resources.isNightMode
		}
		return ContextThemeWrapper(requireContext(), if (dark) materialR.style.ThemeOverlay_Material3_Dark else materialR.style.ThemeOverlay_Material3_Light)
			.getThemeColor(android.R.attr.colorBackground, if (dark) Color.BLACK else Color.WHITE)
	}
	private val foregroundColor get() = when {
		activeTheme == EPUB_THEME_CUSTOM -> ColorUtils.setAlphaComponent(activeCustomTextColor, 255)
		activeTheme == EPUB_THEME_SEPIA -> 0xFF4B3A2A.toInt()
		ColorUtils.calculateLuminance(backgroundColor) > .5 -> 0xFF1B1B1F.toInt()
		else -> 0xFFE4E4E8.toInt()
	}
	private val highlightColor get() = if (activeTheme == EPUB_THEME_CUSTOM) ColorUtils.setAlphaComponent(activeCustomHighlightColor, HIGHLIGHT_ALPHA) else DEFAULT_HIGHLIGHT_COLOR
	private val readerTypeface: Typeface get() {
		val base = when {
			activePublisherStyle -> Typeface.SERIF
			activeFontFamily == EPUB_FONT_CUSTOM -> customReaderTypeface()
			// "App font" is an explicit font choice: the book follows whichever
			// Font Pack is active app-wide, and falls back to serif when none is.
			activeFontFamily == EPUB_FONT_APP -> AppFontHolder.baseTypeface ?: Typeface.SERIF
			else -> Typeface.create(activeFontFamily.substringBefore(',').trim().trim('\'', '"'), Typeface.NORMAL)
		}
		if (activePublisherStyle) return base
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			Typeface.create(base, activeFontWeight, false)
		} else {
			Typeface.create(base, if (activeFontWeight >= 600) Typeface.BOLD else Typeface.NORMAL)
		}
	}

	private fun customReaderTypeface(): Typeface {
		val file = bookSettings?.customFontFile ?: File(requireContext().filesDir, AppSettings.EPUB_CUSTOM_FONT_FILE)
		val stamp = if (file.isFile) file.lastModified() xor file.length() else Long.MIN_VALUE
		if (stamp != cachedCustomTypefaceStamp) {
			cachedCustomTypefaceStamp = stamp
			cachedCustomTypeface = file.takeIf(File::isFile)?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
		}
		return cachedCustomTypeface ?: Typeface.SERIF
	}
	private val textAlignment get() = when (effectiveTextAlign) {
		"center" -> Layout.Alignment.ALIGN_CENTER
		"right", "end" -> if (isRtlPagedMode) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
		else -> Layout.Alignment.ALIGN_NORMAL
	}

	private inner class ChapterAdapter : RecyclerView.Adapter<TextHolder>() {
		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = TextHolder(createTextView(parent, false))
		override fun getItemCount() = chapters.size
		override fun onBindViewHolder(holder: TextHolder, position: Int) {
			applyTextStyle(holder.text, false)
			holder.text.tag = TextLocation(position, 0)
			holder.text.text = styledChapterText(position)
			preloadAround(position)
		}
	}

	private inner class PageAdapter : RecyclerView.Adapter<TextHolder>() {
		override fun getItemViewType(position: Int): Int {
			val chapter = chapters[pages[position].chapter]
			return if (translationDisplayMode(chapter.id) == NovelTranslationDisplayMode.ORIGINAL) 0 else 1
		}

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TextHolder {
			val text = createTextView(parent, true)
			if (viewType == 0) return TextHolder(text)
			val scroll = NovelPageScrollView(parent.context).apply {
				layoutParams = RecyclerView.LayoutParams(-1, -1)
				addView(text, FrameLayout.LayoutParams(-1, -2))
			}
			return TextHolder(text, scroll)
		}

		override fun getItemCount() = pages.size
		override fun onBindViewHolder(holder: TextHolder, position: Int) {
			val page = pages[position]
			applyTextStyle(holder.text, true)
			val scroll = holder.itemView as? NovelPageScrollView
			val savedY = scroll?.scrollY?.takeIf { holder.page == page }
			holder.page = page
			if (scroll != null) {
				scroll.onReaderScroll = null
				scroll.restoreScroll(0)
				scroll.applyColors(foregroundColor, backgroundColor)
				scroll.setPadding(0, holder.text.paddingTop, 0, holder.text.paddingBottom)
				holder.text.updatePadding(top = 0, bottom = 0)
			}
			if (chapters.getOrNull(page.chapter)?.content == null) {
				holder.text.tag = TextLocation(page.chapter, 0)
				holder.text.text = EMPTY_CHAPTER_TEXT
				loadPagedChapter(page.chapter)
				return
			}
			val chapter = chapters[page.chapter]
			val chapterText = chapter.text
			val safeStart = sourceToDisplayOffset(chapter.id, page.start, afterBoundary = true).coerceIn(0, chapterText.length)
			val safeEnd = sourceToDisplayOffset(chapter.id, page.end, afterBoundary = true).coerceIn(safeStart, chapterText.length)
			val visibleStart = (safeStart until safeEnd).firstOrNull { !chapterText[it].isWhitespace() } ?: safeStart
			holder.text.tag = TextLocation(page.chapter, visibleStart)
			val display = styledTextRange(page.chapter, visibleStart, safeEnd)
			val restoreY = savedY?.takeIf { holder.text.text.toString() == display.toString() }
			holder.text.text = display
			if (scroll == null) return
			scroll.doOnNextLayout {
				if (holder.page != page) return@doOnNextLayout
				if (restoreY != null) scroll.restoreScroll(restoreY)
				else if (page.chapter == lastLocator.chapter && lastLocator.offset in page.start until page.end) {
					holder.showOffset(lastLocator.offset)
				}
			}
			scroll.onReaderScroll = {
				val layout = holder.text.layout
				if (!restoring && layout != null && holder.bindingAdapterPosition == pagerView?.currentItem) {
					val line = layout.getLineForVertical(scroll.scrollY)
					val source = if (line == 0) page.start else
						displayToSourceOffset(chapter.id, visibleStart + layout.getLineStart(line))
					lastLocator = Locator(page.chapter, source.coerceIn(page.start, maxOf(page.start, page.end - 1)))
					scheduleProgress()
				}
			}
		}
	}

	private fun revealPageOffset(position: Int, locator: Locator) {
		val recycler = pagerView?.getChildAt(0) as? RecyclerView ?: return
		val holder = recycler.findViewHolderForAdapterPosition(position) as? TextHolder ?: return
		holder.showOffset(locator.offset)
	}

	private fun TextHolder.showOffset(offset: Int) {
		val scroll = itemView as? NovelPageScrollView ?: return
		val location = text.tag as? TextLocation ?: return
		val layout = text.layout ?: return
		val display = sourceToDisplayOffset(chapters[location.chapter].id, offset, afterBoundary = true)
		val line = layout.getLineForOffset((display - location.baseOffset).coerceIn(0, text.length()))
		scroll.restoreScroll(layout.getLineTop(line))
	}

	private class TextHolder(val text: TextView, root: View = text) : RecyclerView.ViewHolder(root) {
		var page: NativePage? = null
	}
	private class HighlightColorSpan(var color: Int) : CharacterStyle(), UpdateAppearance {
		override fun updateDrawState(tp: TextPaint) { tp.bgColor = color }
	}

	internal class EpubSelectableTextView(
		context: Context,
		private val isTouchLocked: () -> Boolean,
	) : AppCompatTextView(
		ContextThemeWrapper(context, R.style.ThemeOverlay_Kotatsu_EpubSelectableText),
	) {
		private val selectionBackgroundColor = highlightColor
		private var selectionBackgroundSpan: SelectionBackgroundSpan? = null
		private var suppressDoubleTap = false
		private val doubleTapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
			override fun onDown(e: MotionEvent): Boolean = true
			override fun onDoubleTap(e: MotionEvent): Boolean { suppressDoubleTap = true; return true }
		})
		init { setHighlightColor(Color.TRANSPARENT) }
		override fun onAttachedToWindow() {
			super.onAttachedToWindow()
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
				setTextSelectHandleLeft(createSelectionHandle()); setTextSelectHandleRight(createSelectionHandle()); setTextSelectHandle(createSelectionHandle())
			}
		}
		// The recycler/pager must own the stream while locked, not the selectable text or its
		// link/highlight/TTS listener. Keep text selectability, layout and spans unchanged.
		override fun dispatchTouchEvent(event: MotionEvent): Boolean {
			if (isTouchLocked() && event.actionMasked != MotionEvent.ACTION_CANCEL) return false
			return super.dispatchTouchEvent(event)
		}

		fun cancelTouchInteraction() {
			cancelPendingInputEvents()
			val now = SystemClock.uptimeMillis()
			val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
			try {
				super.dispatchTouchEvent(cancel)
				doubleTapDetector.onTouchEvent(cancel)
			} finally {
				cancel.recycle()
			}
			suppressDoubleTap = false
			(text as? Spannable)?.let(Selection::removeSelection)
		}

		override fun onTouchEvent(event: MotionEvent): Boolean {
			doubleTapDetector.onTouchEvent(event)
			if (suppressDoubleTap) {
				if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) suppressDoubleTap = false
				return true
			}
			return super.onTouchEvent(event)
		}
		private fun createSelectionHandle(): Drawable {
			val size = (14 * resources.displayMetrics.density).toInt()
			return GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ColorUtils.setAlphaComponent(selectionBackgroundColor, 255)); setSize(size, size) }
		}
		override fun onSelectionChanged(selStart: Int, selEnd: Int) {
			super.onSelectionChanged(selStart, selEnd)
			val spannable = text as? Spannable ?: return
			selectionBackgroundSpan?.let(spannable::removeSpan)
			selectionBackgroundSpan = null
			if (selStart < 0 || selEnd < 0 || selStart == selEnd) return
			val span = SelectionBackgroundSpan(this, selectionBackgroundColor, selStart, selEnd)
			selectionBackgroundSpan = span
			spannable.setSpan(span, minOf(selStart, selEnd), maxOf(selStart, selEnd), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		}
		fun correctedHorizontal(offset: Int, line: Int): Float {
			val textLayout = layout ?: return 0f
			val horizontal = textLayout.getPrimaryHorizontal(offset)
			if (Build.VERSION.SDK_INT < 26 || justificationMode != Layout.JUSTIFICATION_MODE_INTER_WORD) return horizontal
			val lineStart = textLayout.getLineStart(line)
			val lineEnd = textLayout.getLineEnd(line)
			if (lineEnd >= text.length || text[lineEnd - 1] == '\n') return horizontal
			var visibleEnd = lineEnd
			while (visibleEnd > lineStart && text[visibleEnd - 1].isWhitespace()) visibleEnd--
			val spaces = (lineStart until visibleEnd).count { text[it] == ' ' }
			if (spaces == 0) return horizontal
			val margin = (text as? Spanned)?.getSpans(lineStart, visibleEnd, TranslationMarker::class.java)
				?.firstOrNull()?.getLeadingMargin(false) ?: 0
			val extraPerSpace = (textLayout.width - margin - paint.measureText(text, lineStart, visibleEnd)) / spaces
			val spacesBefore = (lineStart until offset.coerceAtMost(visibleEnd)).count { text[it] == ' ' }
			return horizontal + textLayout.getParagraphDirection(line) * extraPerSpace * spacesBefore
		}
		fun selectionEndHorizontal(offset: Int, line: Int): Float {
			val textLayout = layout ?: return 0f
			if (offset < textLayout.getLineEnd(line)) return correctedHorizontal(offset, line)
			return if (textLayout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT) textLayout.getLineLeft(line) else textLayout.getLineRight(line)
		}
	}

	private class SelectionBackgroundSpan(
		private val textView: EpubSelectableTextView,
		color: Int,
		start: Int,
		end: Int,
	) : LineBackgroundSpan, NoCopySpan {
		private val selectionStart = minOf(start, end)
		private val selectionEnd = maxOf(start, end)
		private val backgroundPaint = Paint().apply { this.color = color }
		override fun drawBackground(
			canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int,
			text: CharSequence, start: Int, end: Int, lineNumber: Int,
		) {
			val rangeStart = maxOf(start, selectionStart)
			val rangeEnd = minOf(end, selectionEnd)
			if (rangeStart >= rangeEnd) return
			val x1 = textView.correctedHorizontal(rangeStart, lineNumber)
			val x2 = textView.selectionEndHorizontal(rangeEnd, lineNumber)
			val metrics = paint.fontMetrics
			canvas.drawRect(minOf(x1, x2), baseline + metrics.ascent, maxOf(x1, x2), baseline + metrics.descent, backgroundPaint)
		}
	}

	private class HighlightMarker(val bookmarkId: Long) : CharacterStyle() { override fun updateDrawState(tp: TextPaint) = Unit }
	private class ParagraphSpacingSpan(private val extra: Int) : LineHeightSpan {
		override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt) {
			fm.descent += extra
			fm.bottom += extra
		}
	}
	private class NativeChapter(val id: Long, val title: String, val url: String) {
		@Volatile var needsOriginal = false
        @Volatile var content: Spanned? = null
		@Volatile var sections: List<Pair<String, Int>> = emptyList()
		@Volatile var readingUnits: Int = 0
		val text: Spanned get() = content ?: EMPTY_CHAPTER_TEXT
	}

	/**
	 * Word-equivalent length used only to balance Novel XP. The character fallback keeps CJK prose
	 * fair without requiring a language-specific tokenizer or another heavyweight dependency.
	 */
	private fun estimateReadingUnits(text: CharSequence): Int {
		var words = 0
		var inWord = false
		var visibleChars = 0
		for (char in text) {
			if (!char.isWhitespace()) visibleChars++
			val wordChar = char.isLetterOrDigit()
			if (wordChar && !inWord) words++
			inWord = wordChar
		}
		return maxOf(words, (visibleChars + 4) / 5)
	}

	private interface ChapterContent : Closeable {
		fun loadHtml(url: String): String
		fun imageData(chapterUrl: String, source: String): Any?
		fun resolveExternalLink(chapterUrl: String, href: String): String?
	}

	private class HybridContentSource(
		private val archives: Map<File, ZipFile>,
		private val repository: MangaRepository?,
		chapters: List<MangaChapter>,
	) : ChapterContent {
		val hasRemote: Boolean get() = repository != null
		private val lock = Any()
		private val byUrl = chapters.associateBy { it.url }
		override fun loadHtml(url: String): String {
			val uri = url.toUri()
			if (uri.isZipUri()) {
				val entryName = uri.fragment.orEmpty()
				return synchronized(lock) {
					val zip = checkNotNull(archives[File(uri.schemeSpecificPart)]) { "Archive not open: $url" }
					val entry = zip.getEntry(entryName) ?: zip.getEntry(entryName.removePrefix("/"))
					checkNotNull(entry) { "Missing entry $entryName in ${uri.schemeSpecificPart}" }
					zip.getInputStream(entry).bufferedReader().use { reader -> reader.readText() }
				}
			}
			if (repository == null) return ""
			return runBlocking {
				val chapter = byUrl[url] ?: return@runBlocking ""
				repository.getChapterHtml(chapter).orEmpty()
			}
		}
		override fun imageData(chapterUrl: String, source: String): Any? {
			if (source.startsWith("http://", true) || source.startsWith("https://", true)) return source
			val uri = chapterUrl.toUri()
			if (uri.isZipUri()) {
				val entryName = resolveEpubEntry(uri.fragment.orEmpty(), source)
				return synchronized(lock) {
					val archive = archives[File(uri.schemeSpecificPart)] ?: return null
					val entry = archive.getEntry(entryName) ?: archive.getEntry(entryName.removePrefix("/")) ?: return null
					archive.getInputStream(entry).use { it.readBytes() }
				}
			}
			if (uri.scheme == LOCAL_LIBRARY_SCHEME) {
				val chapter = byUrl[chapterUrl] ?: return null
				return runBlocking { (repository as? LocalRoutingMangaRepository)?.getChapterImage(chapter, source) }
			}
			if (repository == null) return null
			return when (val novelSource = repository.source.unwrap()) {
				is LnMangaSource -> novelSource.absoluteUrl(source)
				is MihonMangaSource -> (novelSource.catalogueSource as? HttpSource)?.let { resolveAgainst(it.baseUrl, source) }
				else -> null
			}
		}
		override fun resolveExternalLink(chapterUrl: String, href: String): String? {
			val uri = chapterUrl.toUri()
			if (uri.isZipUri()) return href.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
			if (repository == null) return null
			return when (val novelSource = repository.source.unwrap()) {
				is LnMangaSource -> novelSource.absoluteUrl(href)
				is MihonMangaSource -> (novelSource.catalogueSource as? HttpSource)?.let { resolveAgainst(it.baseUrl, href) }
				else -> null
			}
		}
		override fun close() { synchronized(lock) { archives.values.forEach(ZipFile::close) } }
		private fun resolveAgainst(baseUrl: String, value: String): String = when {
			value.startsWith("http://") || value.startsWith("https://") -> value
			value.startsWith("//") -> "https:$value"
			else -> baseUrl.trimEnd('/') + "/" + value.trimStart('/')
		}
		private fun resolveEpubEntry(chapterEntry: String, source: String): String {
			val cleanSource = source.substringBefore('#').substringBefore('?').replace(" ", "%20")
			return URI("/${chapterEntry.replace('\\', '/')}").resolve(cleanSource).normalize().path.removePrefix("/")
		}
	}

	private data class PreparedBook(val chapters: List<NativeChapter>, val content: ChapterContent)
	private data class NativePage(val chapter: Int, val start: Int, val end: Int)
	private data class SearchResult(val chapter: Int, val title: String, val snippet: String, val offset: Int)
	private data class Locator(val chapter: Int, val offset: Int)
	private data class TextLocation(val chapter: Int, val baseOffset: Int)
	private data class SelectedText(val chapter: Int, val start: Int, val end: Int, val text: String, val sourceMapped: Boolean)
	private data class DictionaryEntry(val phonetic: String, val meanings: List<DictionaryMeaning>)
	private data class DictionaryMeaning(val partOfSpeech: String, val definitions: List<DictionaryDefinition>, val synonyms: List<String>)
	private data class DictionaryDefinition(val text: String, val example: String?)
	private fun Locator.clamped(): Locator {
		if (chapters.isEmpty()) return Locator(0, 0)
		val c = chapter.coerceIn(chapters.indices)
		return Locator(c, offset.coerceIn(0, sourceTextLength(chapters[c]).coerceAtLeast(1) - 1))
	}

	companion object {
		private const val EPUB_MODE_SCROLL = "scroll"
		private const val EPUB_MODE_PAGED_RTL = "paged_rtl"
		private const val EPUB_THEME_CUSTOM = "custom"
		private const val EPUB_THEME_SEPIA = "sepia"
		private const val EPUB_FONT_CUSTOM = "custom"
		private const val EPUB_FONT_APP = "app"
		private const val MAX_SEARCH_RESULTS = 100
		private const val PROGRESS_INTERVAL_MS = 50L
		private const val PROGRESS_PERSIST_DEBOUNCE_MS = 450L
		private const val PROGRESS_PERSIST_MAX_INTERVAL_MS = 1_500L
		private const val PAGE_LOOKAHEAD = 1
		private const val PRELOAD_RADIUS = 2
		private const val REMOTE_CONTENT_CACHE_RADIUS = 2
		private const val AUTO_TRANSLATION_MEMORY_RADIUS = 2
		private const val TRANSLATION_VISIBLE_BEHIND_CHARS = 800
		private const val TRANSLATION_VISIBLE_AHEAD_CHARS = 2_400
		private const val TRANSLATION_PROGRESSIVE_REFRESH_MS = 90L
		private const val REMOTE_RETRY_DELAY_MS = 800L
		private const val SCROLL_INFO_BAR_HEIGHT_DP = 24
		private const val PAGED_TOP_BAR_FALLBACK_DP = 80
		private const val PAGED_TOP_EXTRA_MARGIN_DP = 16
		private const val REPAGINATE_DELAY_MS = 180L
		private const val COLOR_ANIMATION_MS = 180L
		private const val VERTICAL_MARGIN_MAX = 112
		private const val PUBLISHER_HORIZONTAL_PADDING_DP = 20
		private const val MAX_BOTTOM_MARGIN_DP = 96
		private const val MAX_IMAGE_HEIGHT_FRACTION = 0.75f
		private const val ACTION_DICTIONARY = 0x455001
		private const val ACTION_HIGHLIGHT = 0x455002
		private const val ACTION_REMOVE_HIGHLIGHT = 0x455003
		private const val ACTION_TRANSLATE_SELECTION = 0x455004
		private const val ACTION_TRANSLATE_PARAGRAPH = 0x455005
		private const val ACTION_MAPPING_HELP = 0x455006
		private const val HIGHLIGHT_ALPHA = 0x66
		private const val DEFAULT_HIGHLIGHT_COLOR = 0x66FFD54F
		private const val DICTIONARY_URL = "https://api.dictionaryapi.dev/api/v2/entries/en"
		private const val MAX_MEANINGS = 4
		private const val MAX_DEFINITIONS_PER_MEANING = 3
		private const val MAX_SYNONYMS = 8
		private val WORD_PATTERN = Regex("[\\p{L}\\p{M}]+(?:['’\\-][\\p{L}\\p{M}]+)*")
		private val EMPTY_CHAPTER_TEXT = SpannedString("\u2014")
	}
}

internal fun bionicPrefixLength(wordLength: Int): Int {
	val bounds = intArrayOf(0, 4, 12, 17, 24, 29, 35, 42, 48)
	val boundary = bounds.indexOfFirst { wordLength <= it }
	val prefix = if (boundary < 0) wordLength - bounds.size else wordLength - boundary
	return prefix.coerceIn(0, wordLength)
}

internal fun resolveChapterLink(currentUrl: String, href: String, chapterUrls: List<String>): Int? {
	if (href.isBlank()) return null
	if (href.startsWith("#")) return chapterUrls.indexOf(currentUrl).takeIf { it >= 0 }
	val scheme = currentUrl.substringBefore(':').lowercase()
	if (scheme == URI_SCHEME_ZIP || scheme == "file") {
		val archive = currentUrl.substringBeforeLast('#')
		val currentEntry = normalizeEpubEntry(currentUrl.substringAfterLast('#', ""))
		val rawTarget = href.substringBefore('#').substringBefore('?')
		val targetEntries = setOf(
			EpubParser.resolveHref(currentEntry.substringBeforeLast('/', ""), rawTarget),
			EpubParser.resolveHref("", rawTarget),
		)
		return chapterUrls.indexOfFirst {
			it.substringBeforeLast('#') == archive && normalizeEpubEntry(it.substringAfterLast('#', "")) in targetEntries
		}.takeIf { it >= 0 }
	}
	val target = runCatching { URI(currentUrl).resolve(href).normalize().toString().substringBefore('#') }.getOrNull() ?: return null
	return chapterUrls.indexOfFirst { url ->
		runCatching { URI(url).normalize().toString().substringBefore('#') == target }.getOrDefault(false)
	}.takeIf { it >= 0 }
}

private fun normalizeEpubEntry(value: String): String =
	java.net.URLDecoder.decode(value.trimStart('/'), Charsets.UTF_8).replace('\\', '/')
