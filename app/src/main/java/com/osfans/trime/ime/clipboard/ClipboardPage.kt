/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import androidx.lifecycle.lifecycleScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.map
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.osfans.trime.R
import com.osfans.trime.data.clip.ClipboardHelper
import com.osfans.trime.data.clip.FavoriteHelper
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.ime.core.InputTabLayout
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.page.InputBarSpec
import com.osfans.trime.ime.page.InputNavigator
import com.osfans.trime.ime.page.InputPage
import com.osfans.trime.ime.page.InputRoute
import com.osfans.trime.ui.main.ClipEditActivity
import com.osfans.trime.util.AppUtils
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.instance

class ClipboardPage(di: DI, private val initialTab: Int = 0) : InputPage(di) {

    override val route: InputRoute
        get() = InputRoute.Clipboard(initialTab)

    private val service: TrimeInputMethodService by instance()
    private val navigator: InputNavigator by instance()
    private val scope: ThemeScope by instance()
    private val theme: Theme get() = scope.theme

    private lateinit var clipboardLayout: ClipboardLayout
    private lateinit var clipboardPagesAdapter: ClipboardPagesAdapter
    private var everShown = false

    private val prefs = AppPrefs.defaultInstance().clipboard
    private val clipboardReturnAfterPaste by prefs.clipboardReturnAfterPaste
    private val clipboardMaskSensitive by prefs.clipboardMaskSensitive

    // Per-tab search filter; empty means unfiltered. Each tab keeps its own.
    private val clipboardQuery = MutableStateFlow("")
    private val favoriteQuery = MutableStateFlow("")

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun clipboardPagerFlow() = clipboardQuery.flatMapLatest { query ->
        Pager(PagingConfig(pageSize = 16)) {
            if (query.isEmpty()) {
                ClipboardHelper.allEntities()
            } else {
                ClipboardHelper.searchEntities(query)
            }
        }.flow
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun favoritePagerFlow() = favoriteQuery.flatMapLatest { query ->
        Pager(PagingConfig(pageSize = 16)) {
            if (query.isEmpty()) {
                FavoriteHelper.allEntities()
            } else {
                FavoriteHelper.searchEntities(query)
            }
        }.flow
    }
    private var clipboardEntitiesSubmitJob: Job? = null
    private var favoriteEntitiesSubmitJob: Job? = null

    private val clipboardEntitiesAdapter by lazy {
        object : ClipboardAdapter(scope, clipboardMaskSensitive) {
            override fun onPaste(item: ClipboardItem) {
                pasteItem(item)
            }

            override fun onPin(id: Int) {
                service.lifecycleScope.launch { ClipboardHelper.pin(id) }
            }

            override fun onUnpin(id: Int) {
                service.lifecycleScope.launch { ClipboardHelper.unpin(id) }
            }

            override fun onEdit(id: Int) {
                AppUtils.launchClipEdit(context, id, ClipEditActivity.FROM_CLIPBOARD)
            }

            override fun onShare(item: ClipboardItem) {
                shareItem(item)
            }

            override fun onSegment(item: ClipboardItem) {
                navigator.open(InputRoute.Segments(item.text, item.mask))
            }

            override fun onFavorite(item: ClipboardItem) {
                FavoriteHelper.addNewEntity(item.text, item.type) { ok ->
                    service.lifecycleScope.launch {
                        android.widget.Toast.makeText(
                            context,
                            if (ok) {
                                R.string.star_success
                            } else {
                                R.string.clipboard_image_collect_failed
                            },
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }

            override fun onDelete(id: Int) {
                service.lifecycleScope.launch { ClipboardHelper.delete(id) }
            }

            override val enableClipActions: Boolean = true
        }
    }

    private val favoriteEntitiesAdapter by lazy {
        object : ClipboardAdapter(scope, false) {
            override fun onPaste(item: ClipboardItem) {
                pasteItem(item)
            }

            override fun onEdit(id: Int) {
                AppUtils.launchClipEdit(context, id, ClipEditActivity.FROM_COLLECTION)
            }

            override fun onShare(item: ClipboardItem) {
                shareItem(item)
            }

            override fun onSegment(item: ClipboardItem) {
                navigator.open(InputRoute.Segments(item.text, item.mask))
            }

            override fun onDelete(id: Int) {
                service.lifecycleScope.launch { FavoriteHelper.delete(id) }
            }

            override val enableClipActions: Boolean = false
        }
    }

    private val clipboardPage by lazy {
        ClipboardPageUi(context).apply {
            recyclerView.apply {
                layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
                adapter = clipboardEntitiesAdapter
            }
        }
    }

    private val favoritePage by lazy {
        ClipboardPageUi(context).apply {
            recyclerView.apply {
                layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
                adapter = favoriteEntitiesAdapter
            }
        }
    }

    override fun contentView() = ClipboardLayout(context, scope).apply {
        clipboardLayout = this
        clipboardPagesAdapter = object : ClipboardPagesAdapter() {
            override fun getItemCount(): Int = 2
            override fun onCreatePage(position: Int): ClipboardPageUi = when (position) {
                0 -> clipboardPage
                else -> favoritePage
            }
        }
        viewPager.apply {
            adapter = clipboardPagesAdapter
        }
        titleUi.apply {
            tabLayout.onConfigureTab(viewPager) { tabUi, position ->
                configureTab(tabUi, position)
            }
            deleteAllButton.setOnClickListener {
                // Each tab deletes only its own table; the other is untouched.
                when (viewPager.currentItem) {
                    0 -> promptDeleteAll { ClipboardHelper.deleteAll() }
                    else -> promptDeleteAll { FavoriteHelper.deleteAll() }
                }
            }
            searchButton.setOnClickListener {
                ClipboardSearchSession.start(viewPager.currentItem)
                navigator.open(InputRoute.Keyboard)
            }
            filterLabel.setOnClickListener {
                if (viewPager.currentItem == 0) {
                    clipboardQuery.value = ""
                } else {
                    favoriteQuery.value = ""
                }
                syncFilterTitle()
            }
            selectButton.setOnClickListener { currentAdapter().setSelecting(true) }
            cancelSelectButton.setOnClickListener { currentAdapter().setSelecting(false) }
            selectAllButton.setOnClickListener {
                val adapter = currentAdapter()
                service.lifecycleScope.launch {
                    val ids = if (viewPager.currentItem == 0) {
                        ClipboardHelper.allIds()
                    } else {
                        FavoriteHelper.allIds()
                    }
                    adapter.selectAll(ids)
                }
            }
            deleteSelectedButton.setOnClickListener {
                val adapter = currentAdapter()
                val ids = adapter.selectedIds.toList()
                if (ids.isEmpty()) return@setOnClickListener
                promptDeleteSelected(ids.size) {
                    if (viewPager.currentItem == 0) {
                        ClipboardHelper.delete(ids)
                    } else {
                        FavoriteHelper.delete(ids)
                    }
                    adapter.setSelecting(false)
                }
            }
        }
        viewPager.registerOnPageChangeCallback(
            object : androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    // Selection belongs to one tab; switching leaves it behind.
                    clipboardEntitiesAdapter.setSelecting(false)
                    favoriteEntitiesAdapter.setSelecting(false)
                    syncSelectionTitle()
                    syncFilterTitle()
                }
            },
        )
        clipboardEntitiesAdapter.onSelectionChanged = { syncSelectionTitle() }
        favoriteEntitiesAdapter.onSelectionChanged = { syncSelectionTitle() }
        ClipboardSearchSession.onFinish = { tab, query ->
            if (tab == 0) clipboardQuery.value = query else favoriteQuery.value = query
            navigator.open(InputRoute.Clipboard(tab))
        }
        ClipboardSearchSession.onCancel = { tab ->
            navigator.open(InputRoute.Clipboard(tab))
        }
        ClipboardSearchSession.onApplyFilter = { tab, query ->
            if (tab == 0) clipboardQuery.value = query else favoriteQuery.value = query
        }
    }

    private fun pasteItem(item: ClipboardItem) {
        if (item.isImage) {
            val ok = service.commitImage(
                android.net.Uri.parse(item.text),
                item.type.substringBefore(';'),
            )
            if (!ok) {
                android.widget.Toast.makeText(
                    context,
                    R.string.clipboard_image_not_accepted,
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
                return
            }
        } else {
            service.commitText(item.text)
        }
        if (clipboardReturnAfterPaste) {
            navigator.resetTo(InputRoute.Keyboard)
        }
    }

    private fun shareItem(item: ClipboardItem) {
        if (item.isImage) {
            launchImageSharing(item)
        } else {
            launchTextSharing(item.text)
        }
    }

    private fun launchTextSharing(text: String) {
        val target = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(target, null).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        service.startActivity(chooser)
    }

    private fun launchImageSharing(item: ClipboardItem) {
        val uri = android.net.Uri.parse(item.text)
        val target = Intent(Intent.ACTION_SEND).apply {
            type = item.type.substringBefore(';')
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = android.content.ClipData.newUri(context.contentResolver, "image", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(target, null).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        service.startActivity(chooser)
    }

    private fun currentAdapter(): ClipboardAdapter = if (clipboardLayout.viewPager.currentItem == 0) {
        clipboardEntitiesAdapter
    } else {
        favoriteEntitiesAdapter
    }

    private fun syncFilterTitle() {
        val query = if (clipboardLayout.viewPager.currentItem == 0) {
            clipboardQuery.value
        } else {
            favoriteQuery.value
        }
        clipboardLayout.titleUi.setFilter(query)
    }

    private fun syncSelectionTitle() {
        val adapter = currentAdapter()
        clipboardLayout.titleUi.setSelecting(adapter.selecting, adapter.selectedIds.size)
    }

    private fun promptDeleteSelected(count: Int, action: suspend () -> Unit) {
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.delete)
            .setMessage(context.getString(R.string.ask_to_delete_selected, count))
            .setPositiveButton(R.string.ok) { _, _ ->
                service.lifecycleScope.launch { action() }
            }.setNegativeButton(R.string.cancel, null)
            .create()
        service.showDialog(dialog)
    }

    private fun promptDeleteAll(action: suspend () -> Unit) {
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.delete_all)
            .setMessage(R.string.ask_to_delete_all)
            .setPositiveButton(R.string.ok) { _, _ ->
                service.lifecycleScope.launch {
                    action()
                }
            }.setNegativeButton(R.string.cancel, null)
            .create()
        service.showDialog(dialog)
    }

    private fun configureTab(
        tabUi: InputTabLayout.TabUi,
        position: Int,
    ) {
        val label =
            when (position) {
                0 -> R.string.clipboard
                else -> R.string.collection
            }
        tabUi.label.apply {
            setText(label)
            textSize = theme.style.candidateTextSize
            setTypeface(theme.fonts.candidate, Typeface.BOLD)
            setTextColor(scope.colors.keyTextColor)
        }
    }

    override fun onShown() {
        // The initial tab applies once: coming back from another page keeps the
        // tab the user switched to, since the page instance is still cached.
        if (!everShown) {
            everShown = true
            clipboardLayout.viewPager.setCurrentItem(initialTab, false)
        }
        syncFilterTitle()
        clipboardEntitiesSubmitJob = service.lifecycleScope.launch {
            clipboardPagerFlow()
                .map { pagingData -> pagingData.map { it.toClipboardItem() } }
                .collect {
                    clipboardEntitiesAdapter.submitData(it)
                }
        }
        favoriteEntitiesSubmitJob = service.lifecycleScope.launch {
            favoritePagerFlow()
                .map { pagingData -> pagingData.map { it.toClipboardItem() } }
                .collect {
                    favoriteEntitiesAdapter.submitData(it)
                }
        }
    }

    override fun onHidden() {
        clipboardEntitiesAdapter.setSelecting(false)
        favoriteEntitiesAdapter.setSelecting(false)
        clipboardEntitiesAdapter.dismissPopupMenu()
        favoriteEntitiesAdapter.dismissPopupMenu()
        clipboardEntitiesSubmitJob?.cancel()
        favoriteEntitiesSubmitJob?.cancel()
    }

    override fun refreshColors() {
        if (!everShown) return
        clipboardLayout.titleUi.refreshColors()
        clipboardLayout.titleUi.tabLayout.reconfigureTabs { tabUi, position ->
            configureTab(tabUi, position)
        }
        clipboardEntitiesAdapter.refreshColors()
        favoriteEntitiesAdapter.refreshColors()
    }

    override fun barSpec(): InputBarSpec = InputBarSpec(external = clipboardLayout.titleUi.root)
}
