/*
 * Copyright (c) 2026 Auxio Project
 * AuxioToolbar.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package com.reyisagod.rauxio.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.LinearGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.AttrRes
import androidx.annotation.MenuRes
import androidx.appcompat.R as AR
import androidx.appcompat.view.SupportMenuInflater
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.view.menu.MenuItemImpl
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.children
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import com.google.android.material.R as MR
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.ViewToolbarBinding
import com.reyisagod.rauxio.util.isRtl
import com.reyisagod.rauxio.util.unlikelyToBeNull

/**
 * Minimal MaterialToolbar replacement that implements everything with MaterialButtons compared to
 * the main androidx/MDC toolbar which is more or less unusable.
 *
 */
class AuxioToolbar
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    @AttrRes defStyleAttr: Int = AR.attr.toolbarStyle,
) : FrameLayout(context, attrs, defStyleAttr) {
    private var inflatingLayout: Boolean = true
    private val binding: ViewToolbarBinding =
        ViewToolbarBinding.inflate(LayoutInflater.from(context), this, true)
    private var menuItemClickListener: Toolbar.OnMenuItemClickListener? = null
    private var overflowClickListener: OnClickListener? = null
    private val actionButtons = mutableMapOf<Int, RippleFixMaterialButton>()
    @SuppressLint("RestrictedApi") private var menuBuilder = MenuBuilder(context)
    private var brandGradientListenerAdded = false
    private var isTitleCentered = false

    /** Whether the current theme is Gold (see Theme.Auxio.Gold). */
    private val isGoldTheme: Boolean by lazy {
        context.obtainStyledAttributes(intArrayOf(R.attr.goldTheme)).use {
            it.getBoolean(0, false)
        }
    }

    init {
        inflatingLayout = false

        clipChildren = false
        clipToPadding = false

        binding.toolbarRoot.apply {
            clipChildren = false
            clipToPadding = false
        }
        binding.toolbarContentFrame.apply {
            clipChildren = false
            clipToPadding = false
        }
        binding.toolbarActionGroup.apply {
            clipChildren = false
            clipToPadding = false
            spacing = 0
        }

        configureIconButton(binding.toolbarNavigationButton)

        val toolbarAttrs =
            context.obtainStyledAttributes(attrs, AR.styleable.Toolbar, defStyleAttr, 0)
        val materialToolbarAttrs =
            context.obtainStyledAttributes(attrs, MR.styleable.MaterialToolbar, defStyleAttr, 0)

        val titleCentered =
            materialToolbarAttrs.getBoolean(MR.styleable.MaterialToolbar_titleCentered, false)
        isTitleCentered = titleCentered
        binding.toolbarTitle.apply {
            text = toolbarAttrs.getText(AR.styleable.Toolbar_title)
            isVisible = !text.isNullOrEmpty()
            gravity =
                if (titleCentered) android.view.Gravity.CENTER_HORIZONTAL
                else android.view.Gravity.START
            textAlignment =
                if (titleCentered) {
                    TEXT_ALIGNMENT_CENTER
                } else {
                    TEXT_ALIGNMENT_VIEW_START
                }
            setTextAppearance(
                toolbarAttrs.getResourceId(
                    AR.styleable.Toolbar_titleTextAppearance,
                    MR.attr.textAppearanceDisplaySmallEmphasized,
                ),
            )
        }
        updateBrandTitleGradient()

        val subtitleCentered =
            materialToolbarAttrs.getBoolean(MR.styleable.MaterialToolbar_subtitleCentered, false)
        binding.toolbarSubtitle.apply {
            text = toolbarAttrs.getText(AR.styleable.Toolbar_subtitle)
            isVisible = !text.isNullOrEmpty()
            gravity =
                if (subtitleCentered) android.view.Gravity.CENTER_HORIZONTAL
                else android.view.Gravity.START
            textAlignment =
                if (subtitleCentered) {
                    TEXT_ALIGNMENT_CENTER
                } else {
                    TEXT_ALIGNMENT_VIEW_START
                }
            setTextAppearance(
                toolbarAttrs.getResourceId(
                    AR.styleable.Toolbar_subtitleTextAppearance,
                    MR.attr.textAppearanceTitleLarge,
                ),
            )
        }
        binding.toolbarNavigationButton.apply {
            icon = toolbarAttrs.getDrawable(AR.styleable.Toolbar_navigationIcon)
            contentDescription =
                toolbarAttrs.getText(AR.styleable.Toolbar_navigationContentDescription)
            isVisible = icon != null
            TooltipCompat.setTooltipText(this, contentDescription)
            if (isRtl) {
                rotation = 180f
            }
        }

        val menuResId = toolbarAttrs.getResourceId(AR.styleable.Toolbar_menu, 0)

        toolbarAttrs.recycle()
        materialToolbarAttrs.recycle()

        if (menuResId != 0) {
            inflateMenu(menuResId)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (isTitleCentered) balanceTitleMargins()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * The title sits between the navigation button and the actions, which rarely have the same
     * width. Pad the narrower side so that a centered title is centered on the whole toolbar.
     */
    private fun balanceTitleMargins() {
        val navigation = binding.toolbarNavigationButton
        val actions = binding.toolbarActionGroup
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        var start = 0
        if (navigation.isVisible) {
            navigation.measure(unspecified, unspecified)
            // Includes the button's negative end margin.
            start =
                navigation.measuredWidth + (navigation.layoutParams as MarginLayoutParams).marginEnd
        }
        var end = 0
        if (actions.isVisible) {
            actions.measure(unspecified, unspecified)
            end = actions.measuredWidth
        }

        val side = maxOf(start, end) + resources.getDimensionPixelSize(R.dimen.spacing_medium)
        val params = binding.toolbarContentFrame.layoutParams as MarginLayoutParams
        params.leftMargin = side - if (isRtl) end else start
        params.rightMargin = side - if (isRtl) start else end
    }

    override fun addView(child: View?, index: Int, params: ViewGroup.LayoutParams?) {
        if (inflatingLayout) {
            super.addView(child, index, params)
        } else {
            // hardcode layoutparams because injectable children logic is insane and never
            binding.toolbarTitleContainer.addView(
                child,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
            )
        }
    }

    var title: CharSequence?
        get() = binding.toolbarTitle.text
        set(value) {
            binding.toolbarTitle.apply {
                text = value
                isVisible = !text.isNullOrEmpty()
            }
            updateBrandTitleGradient()
        }

    var subtitle: CharSequence?
        get() = binding.toolbarSubtitle.text
        set(value) {
            binding.toolbarSubtitle.apply {
                text = value
                isVisible = !text.isNullOrEmpty()
            }
        }

    val menu: Menu
        get() = menuBuilder

    @SuppressLint("RestrictedApi")
    fun inflateMenu(@MenuRes resId: Int) {
        val builder = MenuBuilder(context)
        SupportMenuInflater(context).inflate(resId, builder)
        menuBuilder = builder
        rebuildActionButtons()
    }

    /** Buttons are only drawn on inflation, so call this after changing [menu] from code. */
    fun refreshMenu() = rebuildActionButtons()

    fun setOnMenuItemClickListener(listener: Toolbar.OnMenuItemClickListener?) {
        menuItemClickListener = listener
    }

    fun getMenuButton(itemId: Int): RippleFixMaterialButton? = actionButtons[itemId]

    @SuppressLint("RestrictedApi")
    fun setMenuItemEnabled(itemId: Int, enabled: Boolean) {
        menuBuilder.findItem(itemId)?.isEnabled = enabled
        getMenuButton(itemId)?.isEnabled = enabled
    }

    val titleContainer: View
        get() = binding.toolbarTitleContainer

    fun setNavigationOnClickListener(listener: OnClickListener) {
        binding.toolbarNavigationButton.setOnClickListener(listener)
    }

    /**
     * Override the overflow button's click behavior. When set, the overflow button will call
     * [block] instead of showing the default popup menu.
     */
    fun setOnOverflowMenuClick(block: OnClickListener) {
        overflowClickListener = block
    }

    private fun configureIconButton(button: RippleFixMaterialButton) {
        button.minimumWidth = resources.getDimensionPixelSize(R.dimen.size_touchable_small)
        button.minimumHeight = resources.getDimensionPixelSize(R.dimen.size_touchable_small)
        button.iconSize = resources.getDimensionPixelSize(R.dimen.size_icon_small)
    }

    @SuppressLint("RestrictedApi")
    private fun rebuildActionButtons() {
        actionButtons.clear()
        binding.toolbarActionGroup.removeAllViews()

        val actionItems = mutableListOf<MenuItemImpl>()
        val overflowItems = mutableListOf<MenuItemImpl>()
        for (i in 0 until menuBuilder.size()) {
            val item = menuBuilder.getItem(i) as MenuItemImpl
            if (!item.isVisible) continue
            if (item.requiresActionButton() || item.requestsActionButton()) {
                actionItems.add(item)
            } else {
                overflowItems.add(item)
            }
        }

        for (item in actionItems) {
            val btn = createActionButton(item)
            binding.toolbarActionGroup.addView(btn)
            actionButtons[item.itemId] = btn
        }

        if (overflowItems.isNotEmpty()) {
            binding.toolbarActionGroup.addView(createOverflowButton(overflowItems))
        }

        binding.toolbarActionGroup.isVisible = binding.toolbarActionGroup.isNotEmpty()
    }

    @SuppressLint("RestrictedApi")
    private fun createActionButton(item: MenuItemImpl) =
        RippleFixMaterialButton(
                createActionButtonContext(item.itemId),
                null,
                MR.attr.materialIconButtonStyle,
            )
            .apply {
                configureIconButton(this)
                id = item.itemId
                icon = item.icon
                contentDescription = item.title
                isEnabled = item.isEnabled
                TooltipCompat.setTooltipText(this, item.title)
                setOnClickListener { view ->
                    if (item.hasSubMenu()) {
                        val subMenu = unlikelyToBeNull(item.subMenu)
                        showPopupMenu(view, subMenu.children.toList())
                    } else {
                        dispatch(item)
                    }
                }
            }

    @SuppressLint("RestrictedApi")
    private fun createOverflowButton(overflowItems: List<MenuItemImpl>) =
        RippleFixMaterialButton(context, null, MR.attr.materialIconButtonStyle).apply {
            configureIconButton(this)
            setIconResource(R.drawable.ic_more_vert_24)
            contentDescription = context.getString(R.string.lbl_more)
            TooltipCompat.setTooltipText(this, contentDescription)
            setOnClickListener { view ->
                val customListener = overflowClickListener
                if (customListener != null) {
                    customListener.onClick(view)
                } else {
                    showPopupMenu(view, overflowItems)
                }
            }
        }

    @SuppressLint("RestrictedApi")
    private fun showPopupMenu(anchor: View, items: List<MenuItem>) {
        val popup = PopupMenu(context, anchor)
        // Items added from code may share an itemId (Menu.NONE), so the popup copies get
        // synthetic unique ids and clicks are mapped back by those, not by itemId.
        val originalItems = mutableMapOf<Int, MenuItem>()
        var syntheticId = 0
        for (item in items) {
            syntheticId++
            popup.menu.add(item.groupId, syntheticId, item.order, item.title).apply {
                icon = item.icon
                isEnabled = item.isEnabled
                isCheckable = item.isCheckable
                isChecked = item.isChecked
            }
            originalItems[syntheticId] = item
        }
        popup.setOnMenuItemClickListener { clickedItem ->
            val originalItem =
                originalItems[clickedItem.itemId] ?: return@setOnMenuItemClickListener false
            dispatch(originalItem)
        }
        popup.show()
    }

    /** An item's own listener comes first, then the toolbar's. */
    @SuppressLint("RestrictedApi")
    private fun dispatch(item: MenuItem) =
        (item as MenuItemImpl).invoke() ||
            menuItemClickListener?.onMenuItemClick(item) == true

    private fun createActionButtonContext(itemId: Int): Context {
        val themeOverlayRes =
            when (itemId) {
                R.id.action_play -> R.style.ThemeOverlay_Auxio_IconButton_Style_Small_Secondary
                R.id.action_shuffle -> R.style.ThemeOverlay_Auxio_IconButton_Style_Small_Primary
                else -> 0
            }

        return if (themeOverlayRes != 0) ContextThemeWrapper(context, themeOverlayRes) else context
    }

    /**
     * In the Gold theme, the brand title (the app name, e.g. on the home toolbar) uses the
     * TachiPi gold gradient clipped to the text (design-language.md SS2.2), like the web brand
     * wordmark. Other toolbar titles and themes keep the normal text color.
     */
    private fun updateBrandTitleGradient() {
        val titleView = binding.toolbarTitle
        val isBrandTitle =
            isGoldTheme && titleView.text.toString() == context.getString(R.string.info_app_name)
        if (!isBrandTitle) {
            titleView.paint.shader = null
            return
        }
        if (!brandGradientListenerAdded) {
            brandGradientListenerAdded = true
            titleView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val layout = titleView.layout ?: return@addOnLayoutChangeListener
                if (layout.lineCount == 0 || titleView.width == 0 || titleView.height == 0) {
                    return@addOnLayoutChangeListener
                }
                titleView.paint.shader =
                    LinearGradient(
                        layout.getLineLeft(0),
                        0f,
                        layout.getLineRight(0),
                        titleView.height.toFloat(),
                        GOLD_GRADIENT_COLORS,
                        GOLD_GRADIENT_POSITIONS,
                        Shader.TileMode.CLAMP,
                    )
            }
        }
    }

    private companion object {
        // TachiPi --gold gradient stops (design-language.md SS2.2).
        val GOLD_GRADIENT_COLORS =
            intArrayOf(
                0xFFF9E79F.toInt(),
                0xFFF1D27A.toInt(),
                0xFFD4AF37.toInt(),
                0xFFB8860B.toInt(),
                0xFFF3D67B.toInt(),
            )
        val GOLD_GRADIENT_POSITIONS = floatArrayOf(0f, 0.3f, 0.55f, 0.78f, 1f)
    }
}
